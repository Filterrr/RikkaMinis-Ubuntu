package com.rikkaminis.desktop

import com.openminis.core.ToolProtocol
import com.openminis.core.WorkspaceToolPolicy
import kotlinx.serialization.json.*
import java.util.concurrent.*

/** Run-scoped, once-only human decisions. No session-wide grants and no executable backup state. */
class DesktopTools(private val store: Store) {
    private val workspace = ControlledWorkspace(store)
    private class Pending(val sessionId: String, val runId: String, val messageId: String,
        val binding: ControlledWorkspace.Binding, val check: () -> Unit) {
        val answer = CompletableFuture<Boolean>()
    }
    private val pending = mutableMapOf<String, Pending>() // Store owns the lifecycle lock.
    fun bind(projectId: String) = workspace.bind(projectId)

    private fun update(sessionId: String, messageId: String, approvalId: String, change: (JsonObject) -> JsonObject) {
        val session = store.find("sessions", sessionId)
        store.put("sessions", session.patch(obj("messages" to JsonArray(session.a("messages").map { element ->
            val message = element.jsonObject
            if (message.s("id") != messageId) message else message.patch(obj("toolInvocations" to JsonArray(message.a("toolInvocations").map { value ->
                val record = value.jsonObject
                if (record.s("id") == approvalId) change(record) else record
            })))
        }))))
    }
    private fun transition(record: JsonObject, state: WorkspaceToolPolicy.State, extra: JsonObject = obj()): JsonObject {
        val previous = WorkspaceToolPolicy.State.valueOf(record.s("status").uppercase())
        WorkspaceToolPolicy.transition(previous, state)
        return record.patch(obj("status" to str(state.name.lowercase()), "updatedAt" to num(now()))).patch(extra)
    }
    fun decide(sessionId: String, approvalId: String, body: JsonObject): JsonObject = synchronized(store) {
        requireApi(body.keys == setOf("decision", "runId") && body["decision"] is JsonPrimitive && body["decision"]!!.jsonPrimitive.isString &&
            body["runId"] is JsonPrimitive && body["runId"]!!.jsonPrimitive.isString, "Expected an explicit decision and run identity")
        requireApi(body.s("decision") in setOf("approve", "deny"), "Invalid tool approval decision")
        val p = pending[approvalId] ?: throw ApiError(409, "Approval is no longer pending; it cannot be replayed")
        requireApi(p.sessionId == sessionId && p.runId == body.s("runId"), "Approval belongs to another session or run", 409)
        try { p.check() } catch (_: InterruptedException) { throw ApiError(409, "Run stopped; approval cannot be used") }
        val message = store.find("sessions", sessionId).a("messages").map { it.jsonObject }.find { it.s("id") == p.messageId }
            ?: throw ApiError(409, "Approval message is unavailable")
        val record = message.a("toolInvocations").map { it.jsonObject }.find { it.s("id") == approvalId }
            ?: throw ApiError(409, "Approval is unavailable")
        requireApi(record.s("status") == "pending" && !p.answer.isDone, "Approval was already decided", 409)
        val deadline = record["expiresAt"]!!.jsonPrimitive.long
        requireApi(now() < deadline, "Approval has expired", 409)
        val allowed = body.s("decision") == "approve"
        if (allowed) workspace.verify(p.binding)
        store.transaction { update(sessionId, p.messageId, approvalId) {
            transition(it, if (allowed) WorkspaceToolPolicy.State.APPROVED else WorkspaceToolPolicy.State.DENIED)
        } }
        p.answer.complete(allowed)
        ok()
    }

    fun perform(sessionId: String, runId: String, messageId: String, binding: ControlledWorkspace.Binding,
        call: ToolProtocol.Call, check: () -> Unit, waiting: (Boolean) -> Unit): JsonObject {
        WorkspaceToolPolicy.path(call.name, call.arguments)
        val approvalId = id()
        val p = Pending(sessionId, runId, messageId, binding, check)
        synchronized(store) {
            check()
            workspace.verify(binding)
            val record = obj("id" to str(approvalId), "runId" to str(runId), "callId" to str(call.id), "name" to str(call.name),
                "arguments" to call.arguments, "directory" to str(binding.directory), "projectId" to str(binding.projectId),
                "status" to str("pending"), "createdAt" to num(now()), "expiresAt" to num(now() + WorkspaceToolPolicy.APPROVAL_SECONDS * 1000L))
            store.transaction {
                val session = store.find("sessions", sessionId)
                store.put("sessions", session.patch(obj("messages" to JsonArray(session.a("messages").map { value ->
                    val m = value.jsonObject
                    if (m.s("id") == messageId) m.patch(obj("toolInvocations" to JsonArray(m.a("toolInvocations") + record))) else m
                }))))
            }
            pending[approvalId] = p
            waiting(true)
        }
        var finished = false
        try {
            val approved = try { p.answer.get(WorkspaceToolPolicy.APPROVAL_SECONDS.toLong(), TimeUnit.SECONDS) }
                catch (_: TimeoutException) {
                    synchronized(store) {
                        // A decision committed at the deadline wins only if its future is complete.
                        if (p.answer.isDone) p.answer.getNow(false) else {
                            store.transaction { update(sessionId, messageId, approvalId) { transition(it, WorkspaceToolPolicy.State.EXPIRED) } }
                            false
                        }
                    }
                }
            synchronized(store) { check(); waiting(false) }
            if (!approved) {
                finished = true
                return obj("error" to str("User did not approve this tool call; no file was accessed"))
            }
            synchronized(store) {
                check()
                workspace.verify(binding)
                store.transaction { update(sessionId, messageId, approvalId) { transition(it, WorkspaceToolPolicy.State.RUNNING) } }
            }
            val result = try { synchronized(store) { check(); workspace.execute(binding, call.name, call.arguments) } }
                catch (_: Exception) {
                    synchronized(store) {
                        check()
                        store.transaction { update(sessionId, messageId, approvalId) { transition(it, WorkspaceToolPolicy.State.ERROR,
                            obj("error" to str("Workspace tool failed; path, directory, type or read limit changed"))) } }
                    }
                    finished = true
                    return obj("error" to str("Workspace tool failed; path, directory, type or read limit changed"))
                }
            synchronized(store) {
                check()
                store.transaction { update(sessionId, messageId, approvalId) { transition(it, WorkspaceToolPolicy.State.COMPLETE, obj("result" to result)) } }
            }
            finished = true
            return result
        } finally {
            synchronized(store) {
                pending.remove(approvalId)
                waiting(false)
                if (!finished) {
                    // Best effort recovery marking; the run's final save persists this too.
                    update(sessionId, messageId, approvalId) { record ->
                        if (record.s("status") in setOf("pending", "approved", "running")) transition(record, WorkspaceToolPolicy.State.CANCELLED) else record
                    }
                    store.save()
                }
            }
        }
    }
}

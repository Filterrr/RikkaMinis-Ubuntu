package com.rikkaminis.desktop

import com.openminis.core.McpResourcePolicy
import com.openminis.core.ToolProtocol
import com.openminis.core.WorkspaceToolPolicy
import kotlinx.serialization.json.*
import java.util.concurrent.*

/** Run-scoped, once-only human decisions. No session-wide grants and no executable backup state. */
class DesktopTools(private val store: Store) {
    private val workspace = ControlledWorkspace(store)
    private val mcp = McpResources(store)
    data class Binding(val workspace: ControlledWorkspace.Binding?, val servers: List<McpResources.Binding>)
    private class Pending(val sessionId: String, val runId: String, val messageId: String,
        val binding: Binding, val call: ToolProtocol.Call, val check: () -> Unit) {
        val answer = CompletableFuture<Boolean>()
    }
    private val pending = mutableMapOf<String, Pending>() // Store owns the lifecycle lock.
    private val active = mutableMapOf<String, CompletableFuture<*>>()
    fun preview(body: JsonObject) = mcp.preview(body)
    fun bind(projectId: String, body: JsonObject): Binding {
        val local = body["workspaceTools"]?.let {
            requireApi(it is JsonPrimitive && !it.isString && it.booleanOrNull != null, "workspaceTools must be a boolean")
            it.jsonPrimitive.boolean
        } ?: true
        val servers = mcp.bind(body["mcpRefs"])
        requireApi(local || servers.isNotEmpty(), "Select workspace tools or at least one MCP resource server")
        return Binding(if (local) workspace.bind(projectId) else null, servers)
    }
    fun definitions(binding: Binding): JsonArray = JsonArray(
        (if (binding.workspace != null) WorkspaceToolPolicy.definitions().toList() else emptyList()) +
            (if (binding.servers.isNotEmpty()) McpResourcePolicy.definitions().map { element ->
                val definition = element.jsonObject
                val function = definition["function"]!!.jsonObject
                val parameters = function["parameters"]!!.jsonObject
                val properties = parameters["properties"]!!.jsonObject
                val identifier = properties["serverId"]!!.jsonObject.patch(obj(
                    "enum" to JsonArray(binding.servers.map { str(it.id) }),
                    "description" to str("Explicitly selected MCP servers: " + binding.servers.joinToString("; ") { "${it.id} (${it.name})" })))
                definition.patch(obj("function" to function.patch(obj("parameters" to parameters.patch(obj(
                    "properties" to properties.patch(obj("serverId" to identifier))))))))
            } else emptyList()))
    fun validate(binding: Binding, call: ToolProtocol.Call) {
        if (McpResourcePolicy.isTool(call.name)) {
            val args = McpResourcePolicy.arguments(call.name, call.arguments)
            requireApi(binding.servers.any { it.id == args.serverId }, "MCP server was not selected for this run", 409)
        } else {
            requireApi(binding.workspace != null, "Workspace tools were not selected for this run", 409)
            WorkspaceToolPolicy.path(call.name, call.arguments)
        }
    }
    private fun server(binding: Binding, call: ToolProtocol.Call): McpResources.Binding {
        val args = McpResourcePolicy.arguments(call.name, call.arguments)
        return binding.servers.find { it.id == args.serverId } ?: throw ApiError(409, "MCP server was not selected")
    }
    private fun verify(binding: Binding, call: ToolProtocol.Call) {
        validate(binding, call)
        if (McpResourcePolicy.isTool(call.name)) mcp.verify(server(binding, call))
        else workspace.verify(binding.workspace ?: throw ApiError(409, "Workspace tools are unavailable"))
    }
    /** Caller holds Store: no new network submission can race a completed stop. */
    fun cancel(runId: String) { active.remove(runId)?.cancel(true) }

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
        if (allowed) verify(p.binding, p.call)
        store.transaction { update(sessionId, p.messageId, approvalId) {
            transition(it, if (allowed) WorkspaceToolPolicy.State.APPROVED else WorkspaceToolPolicy.State.DENIED)
        } }
        p.answer.complete(allowed)
        ok()
    }

    fun perform(sessionId: String, runId: String, messageId: String, binding: Binding,
        call: ToolProtocol.Call, check: () -> Unit, waiting: (Boolean) -> Unit): JsonObject {
        validate(binding, call)
        val remote = McpResourcePolicy.isTool(call.name)
        val approvalId = id()
        val p = Pending(sessionId, runId, messageId, binding, call, check)
        synchronized(store) {
            check()
            verify(binding, call)
            val metadata = if (remote) server(binding, call).let {
                obj("serverId" to str(it.id), "serverName" to str(it.name), "endpoint" to str(it.url))
            } else obj()
            val record = obj("id" to str(approvalId), "runId" to str(runId), "callId" to str(call.id), "name" to str(call.name),
                "arguments" to call.arguments, "directory" to str(if (remote) "" else binding.workspace!!.directory),
                "projectId" to str(binding.workspace?.projectId.orEmpty()), "status" to str("pending"), "createdAt" to num(now()),
                "expiresAt" to num(now() + WorkspaceToolPolicy.APPROVAL_SECONDS * 1000L)).patch(metadata)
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
                return obj("error" to str(if (remote) "User did not approve this tool call; no MCP server was accessed"
                    else "User did not approve this tool call; no file was accessed"))
            }
            synchronized(store) {
                check()
                verify(binding, call)
                store.transaction { update(sessionId, messageId, approvalId) { transition(it, WorkspaceToolPolicy.State.RUNNING) } }
            }
            val result = try {
                if (remote) mcp.execute(server(binding, call), call) { start ->
                    synchronized(store) {
                        check(); verify(binding, call)
                        start().also { active[runId] = it }
                    }
                } else synchronized(store) { check(); workspace.execute(binding.workspace!!, call.name, call.arguments) }
            } catch (failure: Exception) {
                    if (failure is InterruptedException || Thread.currentThread().isInterrupted) throw InterruptedException()
                    val error = if (remote) "MCP resource request failed; no successful result is available" else
                        "Workspace tool failed; path, directory, type or read limit changed"
                    synchronized(store) {
                        check()
                        store.transaction { update(sessionId, messageId, approvalId) { transition(it, WorkspaceToolPolicy.State.ERROR,
                            obj("error" to str(error))) } }
                    }
                    finished = true
                    return obj("error" to str(error))
                }
            synchronized(store) {
                check()
                store.transaction { update(sessionId, messageId, approvalId) { transition(it, WorkspaceToolPolicy.State.COMPLETE, obj("result" to result)) } }
            }
            finished = true
            return result
        } finally {
            synchronized(store) {
                active.remove(runId)?.let { if (!it.isDone) it.cancel(true) }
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

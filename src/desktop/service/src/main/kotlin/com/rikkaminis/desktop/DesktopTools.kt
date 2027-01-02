package com.rikkaminis.desktop

import com.openminis.app.tools.SubagentAllowedTools
import com.openminis.core.ExplicitSubagentToolPolicy
import com.openminis.core.HostToolPolicy
import com.openminis.core.McpResourcePolicy
import com.openminis.core.ToolProtocol
import com.openminis.core.WorkspaceToolPolicy
import kotlinx.serialization.json.*
import java.util.concurrent.*

/** Run-scoped, once-only human decisions. No session-wide grants and no executable backup state. */
class DesktopTools(private val store: Store) {
    private val workspace = ControlledWorkspace(store)
    private val mcp = McpResources(store)
    private val commands = ApprovedCommandExecutor()
    data class Binding(val workspace: ControlledWorkspace.Binding?, val servers: List<McpResources.Binding>,
        val workspaceTools: Boolean = true, val writeTools: Boolean = false, val commandTools: Boolean = false,
        val allowedNames: Set<String>? = null, val parentSessionId: String? = null, val projectId: String? = null)
    private class Pending(val sessionId: String, val runId: String, val messageId: String,
        val binding: Binding, val call: ToolProtocol.Call, val check: () -> Unit) {
        val answer = CompletableFuture<Boolean>()
    }
    private val pending = mutableMapOf<String, Pending>() // Store owns the lifecycle lock.
    private val active = mutableMapOf<String, CompletableFuture<*>>()
    private val processes = mutableMapOf<String, Process>()
    fun preview(body: JsonObject) = mcp.preview(body)
    fun bind(projectId: String, body: JsonObject): Binding {
        fun flag(name: String, default: Boolean): Boolean = body[name]?.let {
            requireApi(it is JsonPrimitive && !it.isString && it.booleanOrNull != null, "$name must be a boolean")
            it.jsonPrimitive.boolean
        } ?: default
        val local = flag("workspaceTools", true)
        val write = flag("writeTools", false)
        val command = flag("commandTools", false)
        val approved = body.s("toolMode") == "approved"
        requireApi(approved || body.keys.none { it in setOf("writeTools", "commandTools") }, "Host tool scopes require approved mode")
        requireApi(!approved || write || command, "Approved mode must explicitly select a write or command scope")
        val servers = mcp.bind(body["mcpRefs"])
        requireApi(local || write || command || servers.isNotEmpty(), "Select at least one tool scope")
        return Binding(if (local || write || command) workspace.bind(projectId) else null, servers, local, write, command)
    }
    /** One validated binding is returned to the caller and installed directly in the live Run. */
    fun bindSubagent(parent: JsonObject, options: JsonObject, requireRevision: Boolean): Pair<Binding, JsonObject> {
        val normalized = ExplicitSubagentToolPolicy.normalize(options, requireRevision)
        requireApi(normalized.s("toolMode") == "read_only", "Explicit read-only scope is required")
        val binding = bind(parent.s("projectId"), normalized).copy(allowedNames = ExplicitSubagentToolPolicy.allowedTools(normalized),
            parentSessionId = parent.s("id"), projectId = parent.s("projectId"))
        val servers = JsonArray(binding.servers.sortedBy { it.id }.map {
            obj("id" to str(it.id), "name" to str(it.name), "url" to str(it.url), "revision" to str(it.revision))
        })
        val publicScope = JsonObject(normalized - "scopeRevision").patch(obj(
            "parentSessionId" to str(parent.s("id")), "projectId" to str(parent.s("projectId")),
            "directory" to str(binding.workspace?.directory.orEmpty()), "servers" to servers,
            "toolNames" to JsonArray(binding.allowedNames!!.sorted().map(::str))))
        // Include the secure descriptor's directory identity, not just its pathname. No file reads or network.
        val revision = java.security.MessageDigest.getInstance("SHA-256").digest(publicScope.patch(obj(
            "directoryIdentity" to str(binding.workspace?.identity.orEmpty()))).toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        requireApi(!requireRevision || normalized.s("scopeRevision") == revision,
            "Subagent scope changed; preview and confirm it again", 409)
        return binding to publicScope.patch(obj("scopeRevision" to str(revision)))
    }
    fun definitions(binding: Binding): JsonArray = JsonArray(
        ((if (binding.workspace != null && binding.workspaceTools) WorkspaceToolPolicy.definitions().toList() else emptyList()) +
            HostToolPolicy.definitions(binding.writeTools, binding.commandTools).toList() +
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
            } else emptyList())).filter { definition ->
                SubagentAllowedTools.isAllowed(definition.jsonObject["function"]!!.jsonObject.s("name"), binding.allowedNames)
            })
    fun validate(binding: Binding, call: ToolProtocol.Call) {
        requireApi(SubagentAllowedTools.isAllowed(call.name, binding.allowedNames), "Tool is not allowed for this run", 409)
        if (McpResourcePolicy.isTool(call.name)) {
            val args = McpResourcePolicy.arguments(call.name, call.arguments)
            requireApi(binding.servers.any { it.id == args.serverId }, "MCP server was not selected for this run", 409)
        } else if (HostToolPolicy.isTool(call.name)) {
            requireApi(binding.workspace != null && (if (call.name == "file_write") binding.writeTools else binding.commandTools),
                "Host tool scope was not selected for this run", 409)
            HostToolPolicy.validate(call.name, call.arguments)
        } else {
            requireApi(binding.workspace != null && binding.workspaceTools, "Workspace tools were not selected for this run", 409)
            WorkspaceToolPolicy.path(call.name, call.arguments)
        }
    }
    private fun server(binding: Binding, call: ToolProtocol.Call): McpResources.Binding {
        val args = McpResourcePolicy.arguments(call.name, call.arguments)
        return binding.servers.find { it.id == args.serverId } ?: throw ApiError(409, "MCP server was not selected")
    }
    private fun verify(binding: Binding, call: ToolProtocol.Call) {
        validate(binding, call)
        if (binding.parentSessionId != null) {
            val parent = store.find("sessions", binding.parentSessionId)
            requireApi(parent.s("kind") !in setOf("subagent", "automation") && parent.s("projectId") == binding.projectId,
                "Subagent parent scope changed", 409)
            binding.workspace?.let(workspace::verify)
            binding.servers.forEach(mcp::verify)
            return
        }
        if (McpResourcePolicy.isTool(call.name)) mcp.verify(server(binding, call))
        else workspace.verify(binding.workspace ?: throw ApiError(409, "Workspace tools are unavailable"))
    }
    /** Caller holds Store: no new network submission can race a completed stop. */
    fun cancel(runId: String) {
        active.remove(runId)?.cancel(true)
        processes.remove(runId)?.let(commands::cancel)
    }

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
                    else if (HostToolPolicy.isTool(call.name)) "User did not approve this tool call; no write or command was executed"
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
                } else if (call.name == "shell_execute") {
                    commands.execute(binding.workspace!!.directory, call.arguments) { start ->
                        synchronized(store) {
                            check(); verify(binding, call)
                            start().also { processes[runId] = it }
                        }
                    }
                } else synchronized(store) {
                    check(); verify(binding, call)
                    if (call.name == "file_write") workspace.write(binding.workspace!!, call.arguments)
                    else workspace.execute(binding.workspace!!, call.name, call.arguments)
                }
            } catch (failure: Exception) {
                    if (failure is InterruptedException || Thread.currentThread().isInterrupted) throw InterruptedException()
                    val error = if (remote) "MCP resource request failed; no successful result is available" else
                        if (HostToolPolicy.isTool(call.name)) "Approved host tool failed; effects may already have occurred; inspect the project before retrying" else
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
                processes.remove(runId)?.let { if (it.isAlive) commands.cancel(it) }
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

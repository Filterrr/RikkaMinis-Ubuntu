package com.rikkaminis.desktop

import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.tools.SubagentRoleLimits
import com.openminis.core.ExplicitSubagentToolPolicy
import kotlinx.serialization.json.*
import java.security.MessageDigest

/** Explicit delegation: text-only by default; reviewed read-only scopes never inherit parent context. */
class DesktopSubagents(private val store: Store, private val upstream: Upstream) {
    companion object {
        const val MAX_ACTIVE = 4
        fun public(record: JsonObject) = JsonObject(record.filterKeys { it !in setOf("requestId", "requestHash") })
    }

    fun list(): JsonArray = synchronized(store) { JsonArray(store.array("agentRuns").map(::live)) }
    fun get(runId: String): JsonObject = synchronized(store) { live(store.find("agentRuns", runId)) }
    private fun live(record: JsonObject): JsonObject = public(record).patch(obj("remainingMillis" to num(
        if (record.s("status") == "running") upstream.remainingMillis(record.s("childSessionId")) else 0L)))

    fun preview(parentId: String, body: JsonObject): JsonObject = synchronized(store) {
        val parent = store.find("sessions", parentId)
        requireApi(parent.s("kind") !in setOf("subagent", "automation"), "Generated transcripts cannot spawn subagents", 409)
        upstream.previewSubagent(parent, ExplicitSubagentToolPolicy.normalize(body, requireRevision = false))
    }

    fun start(parentId: String, body: JsonObject): JsonObject = synchronized(store) {
        requireApi(body.keys.all { it in setOf("agentId", "task", "requestId", "modelId", "thinkingLevel", "timeoutSeconds") || it in ExplicitSubagentToolPolicy.FIELDS }, "Unsupported subagent option")
        val options = ExplicitSubagentToolPolicy.normalize(JsonObject(body.filterKeys { it in ExplicitSubagentToolPolicy.FIELDS }))
        fun text(name: String): String {
            val v = body[name] ?: return ""
            requireApi(v is JsonPrimitive && v.isString, "$name must be a string")
            return v.jsonPrimitive.content
        }
        val requestId = text("requestId")
        requireApi(Regex("[A-Za-z0-9._-]{1,128}").matches(requestId), "A bounded requestId is required")
        val task = text("task")
        requireApi(task.isNotBlank() && task.length <= 256 * 1024, "Task must contain 1 to 262144 characters")
        val agentId = text("agentId")
        requireApi(agentId.isNotBlank(), "Agent id is required")
        val requestedModel = text("modelId")
        val requestedThinking = text("thinkingLevel")
        val requestedSeconds = body["timeoutSeconds"]?.let {
            requireApi(it is JsonPrimitive && !it.isString && it.intOrNull in 1..7200, "Budget must be an integer between 1 and 7200 seconds")
            it.jsonPrimitive.int
        } ?: 300
        val fingerprintInput = obj("agentId" to str(agentId), "task" to str(task),
            "modelId" to str(requestedModel), "thinkingLevel" to str(requestedThinking), "timeoutSeconds" to num(requestedSeconds))
            .patch(if (options.isNotEmpty()) obj("toolOptions" to options) else obj())
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(fingerprintInput.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val parent = store.find("sessions", parentId)
        requireApi(parent.s("kind") !in setOf("subagent", "automation"), "Generated read-only transcripts cannot spawn subagents", 409)
        store.array("agentRuns").find { it.s("parentSessionId") == parentId && it.s("requestId") == requestId }?.let {
            requireApi(it.s("requestHash") == fingerprint, "requestId was already used with different options", 409)
            return live(it)
        }
        requireApi(store.array("agentRuns").count { it.s("status") == "running" } < MAX_ACTIVE, "Four subagent tasks are already active; no queue is enabled", 409)
        val role = store.collection("agents").find { it.s("id") == agentId } ?: throw ApiError(404, "Agent role not found")
        val normalized = AgentRoles.normalize(role)
        requireApi(normalized.b("enabled", true), "Agent role is disabled")
        val modelId = requestedModel.ifBlank { normalized.s("modelId").ifBlank { parent.s("modelId").ifBlank { store.settings().s("defaultModelId") } } }
        val roleMinutes = normalized["maxMinutes"]!!.jsonPrimitive.int
        val seconds = minOf(requestedSeconds, SubagentRoleLimits.clampMinutes(roleMinutes, (requestedSeconds + 59) / 60) * 60)
        val thinking = requestedThinking.ifBlank { normalized.s("thinkingLevel") }
        if (thinking.isNotBlank()) requireApi(ThinkingLevel.parseOrNull(thinking) != null, "Invalid thinking level")
        val runId = id(); val childId = id(); val timestamp = now()
        val run = obj("id" to str(runId), "parentSessionId" to str(parentId), "childSessionId" to str(childId),
            "agentId" to str(agentId), "agentName" to str(normalized.s("name")), "task" to str(task),
            "requestedModelId" to str(modelId), "systemPrompt" to str(normalized.s("systemPrompt")),
            "timeoutSeconds" to num(seconds), "createdAt" to num(timestamp), "status" to str("running"),
            "requestId" to str(requestId), "requestHash" to str(fingerprint), "capability" to str(ExplicitSubagentToolPolicy.capability(options)))
        val child = obj("id" to str(childId), "title" to str("${normalized.s("name")} · ${task.take(32)}"),
            "kind" to str("subagent"), "agentRunId" to str(runId), "parentSessionId" to str(parentId), "agentId" to str(agentId),
            "projectId" to str(parent.s("projectId")), "modelId" to str(modelId), "running" to bool(false),
            "createdAt" to num(timestamp), "updatedAt" to num(timestamp), "messages" to JsonArray(emptyList()))
        val request = obj("content" to str(task), "modelId" to str(modelId)).patch(options).patch(if (thinking.isNotBlank()) obj("thinkingLevel" to str(thinking)) else obj())
        // Upstream validates the model/key/thinking before atomically committing child+run, then dispatches.
        upstream.startChild(child, request, run, normalized.s("systemPrompt"), seconds)
        live(store.find("agentRuns", runId))
    }

    fun stop(runId: String): JsonObject {
        val childId = synchronized(store) {
            store.find("agentRuns", runId).takeIf { it.s("status") == "running" }?.s("childSessionId")
        }
        // Stream.close() may wait for its worker; never hold the Store lock across it.
        if (childId != null) upstream.stop(childId)
        return get(runId)
    }
}

/** Backward-compatible desktop role adapter; it never grants a model access to host tools. */
object AgentRoles {
    fun normalize(value: JsonObject): JsonObject {
        val allowed = setOf("id", "createdAt", "name", "description", "modelId", "systemPrompt", "enabled", "maxMinutes", "thinkingLevel")
        requireApi(value.keys.all { it in allowed }, "Unsupported agent field; this executor supports text-only roles")
        for (name in setOf("name", "description", "modelId", "systemPrompt")) value[name]?.let {
            requireApi(it is JsonPrimitive && it.isString, "Agent $name must be a string")
        }
        value["thinkingLevel"]?.takeUnless { it is JsonNull }?.let {
            requireApi(it is JsonPrimitive && it.isString && (it.content.isBlank() || ThinkingLevel.parseOrNull(it.content) != null), "Invalid agent thinking level")
        }
        value["enabled"]?.let { requireApi(it is JsonPrimitive && !it.isString && it.booleanOrNull != null, "Agent enabled must be a boolean") }
        value["maxMinutes"]?.let { requireApi(it is JsonPrimitive && !it.isString && it.intOrNull in 1..120, "Agent budget must be an integer between 1 and 120 minutes") }
        requireApi(value.s("name", "Agent").isNotBlank() && value.s("name").length <= 120, "Agent name is required (maximum 120 characters)")
        requireApi(value.s("systemPrompt").length <= 4000 && value.s("description").length <= 4000, "Agent prompt or description exceeds 4000 characters")
        return value.patch(obj("name" to str(value.s("name", "Agent")), "maxMinutes" to (value["maxMinutes"] ?: num(5))))
    }
}

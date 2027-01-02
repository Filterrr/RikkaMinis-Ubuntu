package com.rikkaminis.desktop

import com.openminis.core.AutomationPolicy
import kotlinx.serialization.json.*

/** Portable, inert history. Never interpret or recursively sanitize authored text. */
object AutomationHistory {
    fun public(record: JsonObject): JsonObject = JsonObject(record - setOf("requestId", "requestHash"))

    fun recovered(record: JsonObject, reason: String): JsonObject {
        if (record.s("status") != "running") return record
        val finished = num(now())
        return record.patch(obj("status" to str("interrupted"), "finishedAt" to finished,
            "error" to str("$reason; run was not resubmitted"),
            "steps" to JsonArray(record.a("steps").map { value ->
                val step = value.jsonObject
                when (step.s("status")) {
                    "running" -> step.patch(obj("status" to str("interrupted"), "finishedAt" to finished))
                    "pending" -> step.patch(obj("status" to str("skipped"), "finishedAt" to finished))
                    else -> step
                }
            })))
    }

    private val terminal = setOf("complete", "error", "stopped", "timed_out", "interrupted")
    private val runFields = setOf("id", "kind", "sourceId", "name", "revision", "input", "status", "createdAt",
        "startedAt", "finishedAt", "timeoutSeconds", "capability", "steps", "triggerAtMillis", "stopRequested", "error")
    private val stepFields = setOf("name", "prompt", "modelId", "sessionId", "status", "thinkingLevel", "modelIds", "startedAt", "finishedAt")
    private val forbiddenRouting = setOf("agentId", "agentRunId", "parentSessionId", "childSessionId")
    private val toolFields = setOf("toolMode", "toolInvocations", "toolTranscript", "tools", "toolCalls", "tool_calls", "tool_call_id",
        "workspaceTools", "mcpRefs", "readTools", "writeTools", "commandTools", "toolScopes", "scopes", "attachments", "context", "contextRefs", "soul", "memory")
    private fun text(value: JsonObject, key: String, max: Int = Int.MAX_VALUE, nonblank: Boolean = false): String {
        val raw = value[key]
        requireApi(raw is JsonPrimitive && raw.isString, "Missing or invalid automation $key")
        val result = (raw as JsonPrimitive).content
        requireApi(result.length <= max && (!nonblank || result.isNotBlank()), "Invalid automation $key")
        try { result.encodeToByteArray(throwOnInvalidSequence = true) }
        catch (_: Exception) { throw ApiError(400, "Invalid Unicode in automation $key") }
        return result
    }
    private fun time(value: JsonObject, key: String) {
        value[key]?.let { requireApi(it is JsonPrimitive && !it.isString && it.longOrNull != null && it.long >= 0, "Invalid automation $key") }
    }
    private fun array(value: JsonObject, key: String): JsonArray = value[key] as? JsonArray ?: throw ApiError(400, "Invalid automation $key")
    private fun objectOf(value: JsonElement): JsonObject = value as? JsonObject ?: throw ApiError(400, "Invalid automation object")

    /** Preflight the SOURCE graph before any destination mutation. Unknown runtime metadata is discarded. */
    internal fun validated(incoming: JsonObject, sessions: List<JsonObject>): List<JsonObject> {
        val values = if ("automationRuns" in incoming) array(incoming, "automationRuns") else JsonArray(emptyList())
        val runIds = mutableSetOf<String>()
        val usedSessions = mutableSetOf<String>()
        val bySession = sessions.associateBy { it.s("id") }
        val result = values.map { value ->
            val raw = objectOf(value)
            val run = JsonObject(raw.filterKeys { it in runFields })
            val runId = text(run, "id", 128, true)
            requireApi(runIds.add(runId), "Duplicate automation run id")
            requireApi(text(run, "kind") in setOf("schedule", "workflow"), "Invalid automation kind")
            text(run, "sourceId", 128, true); text(run, "name", 120, true); text(run, "revision", 512, true)
            text(run, "input", AutomationPolicy.MAX_INPUT_UNITS)
            val status = text(run, "status")
            requireApi(status == "running" || status in terminal, "Invalid automation status")
            requireApi(text(run, "capability") == "text-only", "Unsupported automation capability")
            val seconds = run["timeoutSeconds"]
            requireApi(seconds is JsonPrimitive && !seconds.isString && seconds.intOrNull in 60..1800, "Invalid automation budget")
            requireApi("createdAt" in run, "Missing automation creation time")
            for (key in listOf("createdAt", "startedAt", "finishedAt", "triggerAtMillis")) time(run, key)
            run["stopRequested"]?.let { requireApi(it is JsonPrimitive && !it.isString && it.booleanOrNull != null, "Invalid automation stop flag") }
            if ("error" in run) text(run, "error")
            val steps = array(run, "steps")
            requireApi(steps.size in 1..AutomationPolicy.MAX_STEPS && (run.s("kind") != "schedule" || steps.size == 1), "Invalid automation step count")
            var outputUnits = 0L
            val normalizedSteps = steps.mapIndexed { index, stepValue ->
                val step = JsonObject(objectOf(stepValue).filterKeys { it in stepFields })
                text(step, "name", 120, true); text(step, "prompt", AutomationPolicy.MAX_PROMPT_UNITS, true)
                text(step, "modelId", 512, true); text(step, "thinkingLevel", 120)
                val stepStatus = text(step, "status")
                requireApi(stepStatus in terminal || stepStatus in setOf("pending", "running", "skipped"), "Invalid automation step status")
                requireApi(status == "running" || stepStatus !in setOf("pending", "running"), "Terminal automation has unfinished steps")
                for (key in listOf("startedAt", "finishedAt")) time(step, key)
                val models = array(step, "modelIds")
                requireApi(models.isNotEmpty(), "Invalid automation effective models")
                val refs = models.map { model ->
                    requireApi(model is JsonPrimitive && model.isString && model.content.isNotBlank() && model.content.length <= 512 && !model.content.startsWith("group:"), "Invalid concrete automation model")
                    model.jsonPrimitive.content
                }
                requireApi(refs.distinct().size == refs.size, "Duplicate automation effective model")
                val sessionId = text(step, "sessionId", 128, true)
                requireApi(usedSessions.add(sessionId), "Reused automation step session")
                val session = bySession[sessionId] ?: throw ApiError(400, "Missing automation step session")
                val stepIndex = session["automationStepIndex"]
                requireApi(session.s("kind") == "automation" && text(session, "automationRunId") == runId &&
                    stepIndex is JsonPrimitive && !stepIndex.isString && stepIndex.intOrNull == index, "Inconsistent automation step session")
                requireApi(session.s("projectId").isEmpty() && session.keys.none { it in forbiddenRouting || it in toolFields }, "Automation session has scopes or inherited context")
                if ("projectId" in session) text(session, "projectId", 0)
                val messages = if ("messages" in session) array(session, "messages") else JsonArray(emptyList())
                messages.forEach { messageValue ->
                    val message = objectOf(messageValue)
                    requireApi(message.keys.none { it in toolFields || it in forbiddenRouting }, "Automation message has tools or inherited context")
                    val role = text(message, "role")
                    requireApi(role in setOf("user", "assistant"), "Automation messages must be text only")
                    val content = text(message, "content")
                    if (role == "assistant") {
                        requireApi(content.length <= AutomationPolicy.MAX_INPUT_UNITS, "Automation output is too large")
                        outputUnits += content.length
                    } else requireApi(content.length <= AutomationPolicy.MAX_PROMPT_UNITS + 12L * AutomationPolicy.MAX_INPUT_UNITS + 4096, "Automation step input is too large")
                }
                step
            }
            requireApi(outputUnits <= AutomationPolicy.MAX_RUN_TEXT_UNITS, "Automation aggregate output is too large")
            run.patch(obj("steps" to JsonArray(normalizedSteps)))
        }
        sessions.forEach { session ->
            if (session.s("kind") == "automation") requireApi(session.s("id") in usedSessions, "Orphan automation session")
            else requireApi("automationRunId" !in session && "automationStepIndex" !in session, "Non-automation session has automation routing")
        }
        // Tool approvals are not portable execution authority for text-only transcripts.
        for (name in listOf("approvals")) {
            incoming[name]?.let { entries ->
                requireApi(entries is JsonArray, "Invalid $name history")
                (entries as JsonArray).forEach { value ->
                    val entry = objectOf(value)
                    requireApi(entry.s("sessionId") !in usedSessions && entry.s("automationRunId") !in runIds,
                        "Automation cannot have tool approvals")
                }
            }
        }
        return result
    }
}

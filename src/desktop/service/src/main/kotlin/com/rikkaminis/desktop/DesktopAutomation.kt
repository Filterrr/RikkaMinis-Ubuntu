package com.rikkaminis.desktop

import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.tools.SubagentBudgetClock
import com.openminis.core.AutomationPolicy
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** App-open text inference only. Configuration is never a durable execution grant. */
class DesktopAutomation(
    private val store: Store,
    private val upstream: Upstream,
    private val wallClock: () -> Long = ::now,
    private val nanoClock: () -> Long = System::nanoTime,
) : AutoCloseable {
    private data class Spec(val source: JsonObject, val kind: String, val input: String,
        val steps: JsonArray, val plans: List<GroupTargets.Plan>, val thinking: List<ThinkingLevel>,
        val seconds: Int, val revision: String)
    private data class Arm(val revision: String, var next: Long)
    private class Active(val spec: Spec, val clock: SubagentBudgetClock) {
        var sessionId: String? = null
        var index = 0
        var previous = ""
        var textUnits = 0L
        var stopping = false
        var timedOut = false
        var failure: String? = null
    }
    private val arms = linkedMapOf<String, Arm>()
    private val active = linkedMapOf<String, Active>()
    private val timer = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "desktop-automation").apply { isDaemon = true } }
    private var started = false
    private var closed = false

    fun start() = synchronized(store) {
        check(!closed)
        if (!started) {
            started = true
            timer.scheduleWithFixedDelay({ runCatching { tick() } }, 100, 100, TimeUnit.MILLISECONDS)
        }
    }

    fun status(): JsonObject = synchronized(store) {
        discardChangedArms()
        obj("available" to bool(!closed), "mode" to str("text-only-app-open"), "maxActive" to num(AutomationPolicy.MAX_ACTIVE),
            "armed" to JsonArray(arms.map { (sourceId, arm) -> obj("sourceId" to str(sourceId),
                "revision" to str(arm.revision), "nextRunAtMillis" to num(arm.next)) }),
            "runs" to JsonArray(store.array("automationRuns").map(AutomationHistory::public)))
    }

    fun preview(body: JsonObject): JsonObject = synchronized(store) {
        requireApi(body.keys.all { it in setOf("kind", "sourceId", "input") }, "Unsupported automation preview option")
        val spec = spec(text(body, "kind"), text(body, "sourceId"), text(body, "input"))
        preview(spec)
    }
    private fun preview(spec: Spec): JsonObject {
        val result = obj("revision" to str(spec.revision), "sourceId" to str(spec.source.s("id")), "kind" to str(spec.kind),
            "name" to str(spec.source.s("name")), "input" to str(spec.input), "steps" to spec.steps,
            "modelIds" to JsonArray(spec.plans.flatMap { plan -> plan.candidates.map { str(it.id) } }.distinct()),
            "timeoutSeconds" to num(spec.seconds), "capability" to str("text-only"))
        return if (spec.kind == "schedule") result.patch(obj("prompt" to str(spec.steps[0].jsonObject.s("prompt")),
            "nextRunAtMillis" to num(nextTrigger(spec.source, wallClock())))) else result
    }

    fun arm(body: JsonObject): JsonObject = synchronized(store) {
        requireApi(!closed, "Service is shutting down", 503)
        requireApi(body.keys == setOf("sourceId", "revision"), "Arm requires only sourceId and reviewed revision")
        val spec = spec("schedule", text(body, "sourceId"), "")
        requireApi(text(body, "revision") == spec.revision, "Configuration or model bindings changed; preview again", 409)
        val next = nextTrigger(spec.source, wallClock())
        arms[spec.source.s("id")] = Arm(spec.revision, next)
        status()
    }
    fun disarm(sourceId: String): JsonObject = synchronized(store) { arms.remove(sourceId); status() }
    fun changed(collection: String, sourceId: String) = synchronized(store) {
        if (collection == "schedules") arms.remove(sourceId)
        // Provider/model group edits revoke future launches, never the snapshot of an active run.
        if (collection == "groups") arms.clear()
    }
    fun revokeArms() = synchronized(store) { arms.clear() }

    fun run(body: JsonObject): JsonObject = synchronized(store) {
        requireApi(!closed, "Service is shutting down", 503)
        requireApi(body.keys.all { it in setOf("kind", "sourceId", "revision", "input", "requestId") }, "Unsupported automation run option")
        val kind = text(body, "kind"); val sourceId = text(body, "sourceId"); val revision = text(body, "revision")
        val input = text(body, "input"); val requestId = text(body, "requestId")
        requireApi(Regex("[A-Za-z0-9._-]{1,128}").matches(requestId), "A bounded requestId is required")
        requireApi(input.length <= AutomationPolicy.MAX_INPUT_UNITS, "Automation input is too large", 413)
        val requestHash = digest(obj("kind" to str(kind), "sourceId" to str(sourceId), "revision" to str(revision), "input" to str(input)))
        store.array("automationRuns").find { it.s("requestId") == requestId }?.let { old ->
            requireApi(old.s("requestHash") == requestHash, "requestId already belongs to different options", 409)
            return AutomationHistory.public(old)
        }
        val spec = spec(kind, sourceId, input)
        requireApi(revision == spec.revision, "Configuration or model bindings changed; preview again", 409)
        admit(spec, requestId, requestHash)
    }

    fun get(runId: String): JsonObject = synchronized(store) { AutomationHistory.public(store.find("automationRuns", runId)) }
    fun stop(runId: String): JsonObject {
        val sessionId = synchronized(store) {
            val record = store.find("automationRuns", runId)
            val live = active[runId] ?: return AutomationHistory.public(record)
            live.stopping = true
            store.put("automationRuns", record.patch(obj("stopRequested" to bool(true))))
            // Set the in-memory cancellation gate even when a disk failure prevents this checkpoint.
            store.save()
            live.sessionId
        }
        if (sessionId != null) upstream.stop(sessionId)
        tick()
        return get(runId)
    }

    private fun spec(kind: String, sourceId: String, input: String): Spec {
        requireApi(!closed, "Service is shutting down", 503)
        requireApi(kind in setOf("schedule", "workflow"), "Unsupported automation kind")
        requireApi(sourceId.isNotBlank() && sourceId.length <= 128, "Source id is required")
        requireApi(input.length <= AutomationPolicy.MAX_INPUT_UNITS, "Automation input is too large", 413)
        val collection = if (kind == "schedule") "schedules" else "workflows"
        val source = store.collection(collection).find { it.s("id") == sourceId } ?: throw ApiError(404, "Automation source not found")
        val normalized = AutomationDefinitions.normalize(collection, source)
        requireApi(normalized.b("enabled"), "Automation configuration is disabled", 409)
        val rawSteps = if (kind == "workflow") normalized.a("steps") else JsonArray(listOf(obj("name" to str(normalized.s("name")), "prompt" to str(normalized.s("prompt")))))
        val steps = try { AutomationPolicy.validatedSteps(rawSteps) } catch (_: IllegalArgumentException) { throw ApiError(400, "Invalid text-only automation steps") }
        val defaultModel = normalized.s("modelId").ifBlank { store.settings().s("defaultModelId") }
        val plans = steps.map { step -> upstream.textPlan(step.jsonObject.s("modelId").ifBlank { defaultModel }) }
        val thinking = plans.map { plan -> ThinkingLevel.parseOrNull(plan.group?.s("defaultThinkingLevel")?.takeIf { it.isNotBlank() }
            ?: store.settings().s("thinkingLevel", "HIGH")) ?: throw ApiError(400, "Invalid thinking level") }
        val effectiveSteps = JsonArray(steps.mapIndexed { index, value -> value.jsonObject.patch(obj("modelId" to str(plans[index].requestedId))) })
        val seconds = normalized["maxMinutes"]!!.jsonPrimitive.int * 60
        if (kind == "schedule") validateTrigger(normalized)
        // Candidate ordering may legitimately advance with round-robin. Consent binds the
        // entire exact provider/model set and routing policy, not an incidental anchor.
        val bindings = JsonArray(plans.mapIndexed { index, plan -> obj("requestedModelId" to str(plan.requestedId),
            "thinkingLevel" to str(thinking[index].name), "group" to (plan.group ?: JsonNull),
            "candidates" to JsonArray(plan.candidates.sortedBy { it.id }.map { candidate -> obj("id" to str(candidate.id),
                "provider" to candidate.provider, "model" to str(candidate.model)) })) })
        val revision = digest(obj("source" to normalized, "input" to str(input), "steps" to effectiveSteps, "bindings" to bindings))
        return Spec(normalized, kind, input, effectiveSteps, plans, thinking, seconds, revision)
    }

    private fun admit(spec: Spec, requestId: String, requestHash: String, slot: Long? = null): JsonObject {
        requireApi(active.size < AutomationPolicy.MAX_ACTIVE, "Four automation runs are active; no queue is enabled", 409)
        requireApi(active.values.none { it.spec.source.s("id") == spec.source.s("id") && it.spec.kind == spec.kind }, "This automation source is already running", 409)
        val runId = id(); val timestamp = wallClock()
        val steps = JsonArray(spec.steps.mapIndexed { index, value -> value.jsonObject.patch(obj("sessionId" to str(id()),
            "status" to str("pending"), "thinkingLevel" to str(spec.thinking[index].name),
            "modelIds" to JsonArray(spec.plans[index].candidates.map { str(it.id) }))) })
        val record = obj("id" to str(runId), "kind" to str(spec.kind), "sourceId" to str(spec.source.s("id")),
            "name" to str(spec.source.s("name")), "revision" to str(spec.revision), "input" to str(spec.input),
            "status" to str("running"), "createdAt" to num(timestamp), "startedAt" to num(timestamp),
            "timeoutSeconds" to num(spec.seconds), "capability" to str("text-only"), "steps" to steps,
            "requestId" to str(requestId), "requestHash" to str(requestHash))
            .patch(slot?.let { obj("triggerAtMillis" to num(it)) } ?: obj())
        store.transaction {
            store.put("automationRuns", record)
            steps.forEachIndexed { index, value ->
                val step = value.jsonObject
                store.put("sessions", obj("id" to str(step.s("sessionId")), "title" to str("${spec.source.s("name")} · ${step.s("name")}".take(240)),
                    "kind" to str("automation"), "automationRunId" to str(runId), "automationStepIndex" to num(index),
                    "projectId" to str(""), "modelId" to str(step.s("modelId")), "running" to bool(false),
                    "createdAt" to num(timestamp), "updatedAt" to num(timestamp), "messages" to JsonArray(emptyList())))
            }
        }
        val live = Active(spec, SubagentBudgetClock.startRun(spec.seconds, nanoClock()))
        active[runId] = live
        dispatch(runId, live)
        return get(runId)
    }

    private fun dispatch(runId: String, live: Active) {
        if (live.stopping || closed) return
        try {
            val remaining = live.clock.remainingMillisAt(nanoClock())
            if (remaining == 0L) { live.stopping = true; live.timedOut = true; finish(runId, live, "timed_out", "Automation total budget exhausted"); return }
            val record = store.find("automationRuns", runId)
            val step = record.a("steps")[live.index].jsonObject
            val prompt = AutomationPolicy.stepPrompt(step.s("prompt"), live.spec.input, live.previous)
            updateStep(runId, live.index, obj("status" to str("running"), "startedAt" to num(wallClock())))
            store.save()
            live.sessionId = step.s("sessionId")
            upstream.startAutomation(step.s("sessionId"), obj("content" to str(prompt), "modelId" to str(step.s("modelId")),
                "thinkingLevel" to str(live.spec.thinking[live.index].name)), ((remaining + 999) / 1000).toInt(), live.spec.plans[live.index],
                AutomationPolicy.outputLimit(live.textUnits))
        } catch (_: Exception) {
            finish(runId, live, "error", "Automation step could not start; nothing was retried")
        }
    }

    /** The timer is injected only through the clock; tests can call tick without an OS alarm. */
    internal fun tick() {
        val cancel = mutableListOf<String>()
        synchronized(store) {
            if (closed) return
            for ((runId, live) in active.toMap()) {
                try {
                    val expired = live.clock.remainingMillisAt(nanoClock()) == 0L
                    if (expired) { live.stopping = true; live.timedOut = true }
                    val sid = live.sessionId
                    if (live.stopping) {
                        if (sid != null && upstream.isActive(sid)) cancel += sid
                        else finish(runId, live, if (live.failure != null) "error" else if (live.timedOut) "timed_out" else "stopped",
                            live.failure ?: if (live.timedOut) "Automation total budget exhausted" else "Automation stopped by user")
                        continue
                    }
                    if (sid == null || upstream.isActive(sid)) continue
                    val session = store.find("sessions", sid)
                    val assistant = session.a("messages").lastOrNull()?.jsonObject
                    val status = assistant?.s("status")
                    if (status != "complete") {
                        finish(runId, live, if (status == "stopped") "stopped" else "error", assistant?.s("error")?.take(1024) ?: "Automation step did not complete")
                        continue
                    }
                    val output = assistant!!.s("content")
                    val units = live.textUnits + output.length
                    if (output.length > AutomationPolicy.MAX_INPUT_UNITS || units > AutomationPolicy.MAX_RUN_TEXT_UNITS) {
                        finish(runId, live, "error", "Automation output limit reached; no later step was started")
                        continue
                    }
                    live.textUnits = units
                    updateStep(runId, live.index, obj("status" to str("complete"), "finishedAt" to num(wallClock())))
                    live.previous = output
                    live.sessionId = null
                    live.index++
                    if (live.index == live.spec.steps.size) finish(runId, live, "complete", null)
                    else dispatch(runId, live)
                } catch (_: Exception) {
                    // A failed checkpoint must not dispatch the next step. Keep the timer alive.
                    live.stopping = true
                    live.failure = "Automation storage or lifecycle failure; no retry was submitted"
                    val stillActive = live.sessionId?.takeIf { upstream.isActive(it) }
                    if (stillActive != null) cancel += stillActive
                    else runCatching { finish(runId, live, "error", live.failure) }
                }
            }
            for ((sourceId, arm) in arms.toMap()) {
                if (arm.next > wallClock()) continue
                try {
                    val current = spec("schedule", sourceId, "")
                    if (current.revision != arm.revision) { arms.remove(sourceId); continue }
                    val slot = arm.next
                    if (current.source.s("cron").isBlank()) arms.remove(sourceId)
                    else arm.next = AutomationPolicy.nextCron(current.source.s("cron"), current.source.s("timezone"), wallClock())
                    if (active.size >= AutomationPolicy.MAX_ACTIVE || active.values.any { it.spec.kind == "schedule" && it.spec.source.s("id") == sourceId }) {
                        store.put("events", obj("id" to str(id()), "kind" to str("automation_missed"), "sourceId" to str(sourceId),
                            "createdAt" to num(wallClock()), "triggerAtMillis" to num(slot), "message" to str("Due slot skipped: source or global capacity busy; no backlog queued")))
                        store.save()
                        continue
                    }
                    val requestId = "timer:$sourceId:$slot"
                    if (store.array("automationRuns").any { it.s("requestId") == requestId }) continue
                    // Persist a distinct consumed slot before the first model request. Restart
                    // never restores arms, so an interrupted slot cannot automatically replay.
                    admit(current, requestId, digest(obj("sourceId" to str(sourceId), "slot" to num(slot), "revision" to str(current.revision))), slot)
                } catch (_: Exception) {
                    arms.remove(sourceId)
                }
            }
        }
        cancel.distinct().forEach { runCatching { upstream.stop(it) } }
    }

    private fun updateStep(runId: String, index: Int, patch: JsonObject) {
        val record = store.find("automationRuns", runId)
        store.put("automationRuns", record.patch(obj("steps" to JsonArray(record.a("steps").mapIndexed { i, value ->
            if (i == index) value.jsonObject.patch(patch) else value
        }))))
    }
    private fun finish(runId: String, live: Active, status: String, error: String?) {
        val record = store.find("automationRuns", runId)
        if (record.s("status") != "running") { active.remove(runId); return }
        val timestamp = wallClock()
        val steps = JsonArray(record.a("steps").map { value ->
            val step = value.jsonObject
            when (step.s("status")) {
                "pending" -> step.patch(obj("status" to str("skipped"), "finishedAt" to num(timestamp)))
                "running" -> step.patch(obj("status" to str(status), "finishedAt" to num(timestamp)))
                else -> step
            }
        })
        val result = record.patch(obj("status" to str(status), "finishedAt" to num(timestamp), "steps" to steps))
            .patch(error?.let { obj("error" to str(it)) } ?: obj())
        store.transaction { store.put("automationRuns", result) }
        active.remove(runId, live)
    }
    private fun discardChangedArms() {
        for ((sourceId, arm) in arms.toMap()) if (runCatching { spec("schedule", sourceId, "").revision == arm.revision }.getOrDefault(false).not()) arms.remove(sourceId)
    }
    private fun validateTrigger(source: JsonObject) {
        val at = source["triggerAtMillis"]!!.jsonPrimitive.long
        val cron = source.s("cron")
        requireApi((at > 0L) != cron.isNotBlank(), "Choose one future triggerAtMillis or a five-field cron expression")
        try {
            AutomationPolicy.validateTimezone(source.s("timezone"))
            if (cron.isNotBlank()) AutomationPolicy.nextCron(cron, source.s("timezone"), wallClock())
        } catch (_: IllegalArgumentException) { throw ApiError(400, "Invalid cron expression or IANA timezone") }
    }
    private fun nextTrigger(source: JsonObject, after: Long): Long {
        val cron = source.s("cron")
        if (cron.isNotBlank()) return AutomationPolicy.nextCron(cron, source.s("timezone"), after)
        val next = source["triggerAtMillis"]!!.jsonPrimitive.long
        requireApi(next > after, "One-shot trigger must be in the future; choose a new time", 409)
        return next
    }
    override fun close() {
        synchronized(store) { if (closed) return; closed = true; arms.clear(); active.values.forEach { it.stopping = true } }
        timer.shutdownNow()
        // Upstream owns the in-flight handles and shuts them down after this coordinator.
        // Durable running records are recovered as interrupted, never resumed.
    }
    companion object {
        internal fun text(value: JsonObject, name: String, fallback: String = ""): String {
            val raw = value[name] ?: return fallback
            requireApi(raw is JsonPrimitive && raw.isString, "$name must be a string")
            return raw.jsonPrimitive.content
        }
        internal fun digest(value: JsonElement): String = MessageDigest.getInstance("SHA-256").digest(value.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** Validate portable configurations without turning 'enabled' into an execution grant. */
object AutomationDefinitions {
    fun normalize(collection: String, source: JsonObject): JsonObject {
        requireApi(collection in setOf("schedules", "workflows"), "Unknown automation collection")
        val allowed = setOf("id", "createdAt", "name", "description", "enabled", "modelId", "maxMinutes") +
            if (collection == "schedules") setOf("cron", "timezone", "prompt", "triggerAtMillis") else setOf("steps")
        requireApi(source.keys.all { it in allowed }, "Unsupported automation field; execution grants cannot be saved as configuration")
        for (key in setOf("id", "name", "description", "modelId", "cron", "timezone", "prompt")) if (key in source) DesktopAutomation.text(source, key)
        requireApi(source.s("name").isNotBlank() && source.s("name").length <= 120, "Automation name must contain 1 to 120 characters")
        requireApi(source.s("description").length <= 4000 && source.s("modelId").length <= 512, "Automation description or model reference is too long")
        source["enabled"]?.let { requireApi(it is JsonPrimitive && !it.isString && it.booleanOrNull != null, "Automation enabled must be a boolean") }
        source["maxMinutes"]?.let { requireApi(it is JsonPrimitive && !it.isString && it.intOrNull in AutomationPolicy.MIN_MINUTES..AutomationPolicy.MAX_MINUTES,
            "Automation budget must be an integer between 1 and 30 minutes") }
        var normalized = source.patch(obj("enabled" to bool(source.b("enabled")), "maxMinutes" to (source["maxMinutes"] ?: num(AutomationPolicy.DEFAULT_MINUTES))))
        if (collection == "schedules") {
            source["triggerAtMillis"]?.let { requireApi(it is JsonPrimitive && !it.isString && it.longOrNull != null && it.long in 0L..253402300799999L,
                "triggerAtMillis must be a nonnegative epoch millisecond integer") }
            requireApi(source.s("prompt").length <= AutomationPolicy.MAX_PROMPT_UNITS && source.s("cron").length <= 256 && source.s("timezone").length <= 120,
                "Schedule prompt or trigger metadata exceeds its limit")
            normalized = normalized.patch(obj("timezone" to str(source.s("timezone", "Asia/Shanghai")), "triggerAtMillis" to (source["triggerAtMillis"] ?: num(0))))
        } else {
            source["steps"]?.let { requireApi(it is JsonArray && it.size <= AutomationPolicy.MAX_STEPS && it.all { step -> step is JsonObject }, "Workflow steps must be at most 16 objects") }
            normalized = normalized.patch(obj("steps" to (source["steps"] ?: JsonArray(emptyList()))))
        }
        return normalized
    }
}

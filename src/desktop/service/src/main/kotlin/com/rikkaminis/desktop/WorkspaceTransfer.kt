package com.rikkaminis.desktop

import kotlinx.serialization.json.*

/** Bounded, merge-only backup transfer. User-authored message/prompt text is never rewritten. */
class WorkspaceTransfer(
    private val store: Store,
    private val addProvider: (JsonObject) -> JsonObject,
) {
    companion object {
        const val MAX_IMPORT_BYTES = 64 * 1024 * 1024
        const val MAX_EXPORT_BYTES = 30 * 1024 * 1024
        private val settingNames = setOf("theme", "thinkingLevel", "defaultModelId", "soul", "sendWithEnter", "language", "fontSize", "notifications")
        private val pathNames = setOf("directory", "path", "cwd", "workingdirectory", "rootdirectory", "executable")
        private val secretNames = setOf("apikey", "apikeys", "token", "accesstoken", "refreshtoken", "idtoken", "secret", "clientsecret", "password", "credential", "credentials", "authorization", "cookie", "cookies", "headers", "customheaders")
        private fun normalized(key: String) = key.lowercase().filter { it.isLetterOrDigit() }
        private fun secret(key: String): Boolean {
            val name = normalized(key)
            return name in secretNames || name.endsWith("apikey") || name.endsWith("password") || name.endsWith("secret")
        }
        private fun absolutePath(value: String) = value.startsWith('/') || value.startsWith("\\\\") || Regex("^[A-Za-z]:[/\\\\]").containsMatchIn(value)
        private fun objectValue(value: JsonElement?, label: String): JsonObject = value as? JsonObject ?: throw ApiError(400, "$label must be an object")
        private fun records(root: JsonObject, key: String): List<JsonObject> {
            if (key !in root) return emptyList()
            val values = root[key] as? JsonArray ?: throw ApiError(400, "$key must be an array")
            return values.map { objectValue(it, "Record") }
        }
        private fun string(root: JsonObject, key: String, default: String = ""): String {
            val value = root[key] ?: return default
            requireApi(value is JsonPrimitive && value.isString, "Invalid string field")
            return value.jsonPrimitive.content
        }
        private fun timestamp(root: JsonObject, key: String): JsonElement {
            val value = root[key] ?: return num(now())
            requireApi(value is JsonPrimitive && !value.isString && value.longOrNull != null && value.long >= 0, "Invalid timestamp")
            return value
        }
        private fun idMap(values: List<JsonObject>): MutableMap<String, String> {
            val result = linkedMapOf<String, String>()
            values.forEach { value ->
                val old = string(value, "id")
                requireApi(old.isNotBlank() && old !in result, "Missing or duplicate record id")
                result[old] = id()
            }
            return result
        }
        private fun cleanMetadata(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(value.filterKeys { !secret(it) && it !in setOf("hasKey", "requestId", "requestHash") }.mapValues { (key, child) ->
                if (key in setOf("input", "prompt", "code", "result", "arguments", "steps")) child
                else if (normalized(key) in pathNames && child is JsonPrimitive && child.isString && absolutePath(child.content)) str("")
                else cleanMetadata(child)
            })
            is JsonArray -> JsonArray(value.map(::cleanMetadata))
            else -> value
        }
    }

    fun export(): JsonObject = synchronized(store) {
        val snapshot = store.snapshot()
        // Generic metadata scrubbing must NEVER visit tool result objects. Their keys
        // (token/path/sessionId/etc.) are user data, not credentials or routing fields.
        val withoutSessions = JsonObject(snapshot - setOf("sessions", "automationRuns", "automation", "automationArms", "arms", "activeRuns", "grants"))
        val safe = cleanMetadata(withoutSessions).jsonObject.patch(obj(
            "automationRuns" to JsonArray(snapshot.a("automationRuns").map { AutomationHistory.public(it.jsonObject) }),
            "projects" to JsonArray(snapshot.a("projects").map { element ->
                cleanMetadata(element).jsonObject.patch(obj("directory" to str("")))
            }),
            "sessions" to JsonArray(snapshot.a("sessions").map { element ->
                val session = element.jsonObject
                cleanMetadata(JsonObject(session - "messages")).jsonObject.patch(obj(
                    "messages" to JsonArray(session.a("messages").map { value ->
                        val message = value.jsonObject
                        cleanMetadata(JsonObject(message - setOf("toolInvocations", "toolTranscript"))).jsonObject
                            .patch(ToolHistory.exportedMessage(message))
                    }),
                ))
            }),
        ))
        val result = obj("format" to str("rikka-desktop"), "version" to num(1), "state" to safe)
        requireApi(result.toString().toByteArray(Charsets.UTF_8).size <= MAX_EXPORT_BYTES,
            "Workspace exceeds the 30 MiB portable backup limit; export fewer conversations", 413)
        result
    }

    fun import(data: JsonElement): JsonObject {
        val parsed = if (data is JsonPrimitive && data.isString) {
            try { codec.parseToJsonElement(data.content) } catch (_: Exception) { throw ApiError(400, "Invalid import JSON") }
        } else data
        return store.transaction {
            val warnings = mutableListOf<JsonElement>()
            when {
                parsed is JsonArray -> providers(parsed.map { objectValue(it, "Provider") })
                parsed is JsonObject && parsed.s("format") == "rikka-desktop" -> desktop(parsed, warnings)
                parsed is JsonObject && (parsed.s("format") == "rikka-providers" || ("providers" in parsed && "version" !in parsed && "settings" !in parsed)) -> providers(records(parsed, "providers"))
                parsed is JsonObject && parsed["instances"] is JsonArray -> android(parsed)
                else -> throw ApiError(400, "Unsupported import format")
            }
            ok().patch(if (warnings.isEmpty()) obj() else obj("warnings" to JsonArray(warnings)))
        }
    }

    private fun providers(values: List<JsonObject>) {
        // Store.transaction suppresses all intermediate disk writes and rolls back on any error.
        values.forEach { addProvider(it) }
    }

    /** Validate source identities before merging; destination records cannot repair a broken graph. */
    private fun subagentRuns(incoming: JsonObject, sessions: List<JsonObject>): List<JsonObject> {
        val fields = setOf("id", "parentSessionId", "childSessionId", "agentId", "agentName", "task",
            "requestedModelId", "systemPrompt", "thinkingLevel", "timeoutSeconds", "createdAt", "startedAt", "finishedAt", "status", "error", "capability")
        val requiredText = setOf("id", "parentSessionId", "childSessionId", "agentId", "agentName", "task", "requestedModelId", "systemPrompt", "status", "capability")
        val runs = records(incoming, "agentRuns").map { raw ->
            // Only portable fields survive: never restore idempotency keys or execution options.
            val run = JsonObject(raw.filterKeys { it in fields })
            requiredText.forEach { requireApi(it in run, "Missing subagent run field: $it"); string(run, it) }
            for (key in listOf("thinkingLevel", "error")) if (key in run) string(run, key)
            requireApi(run.s("agentId").isNotBlank(), "Missing historical agent identity")
            requireApi(run.s("task").isNotBlank() && run.s("task").length <= 256 * 1024, "Invalid subagent task")
            requireApi(run.s("capability") in setOf("text-only", "read-only-tools"), "Unsupported subagent capability")
            requireApi(run.s("status") in setOf("running", "complete", "error", "stopped", "timed_out", "interrupted"), "Invalid subagent status")
            val seconds = run["timeoutSeconds"]
            requireApi(seconds is JsonPrimitive && !seconds.isString && seconds.intOrNull in 1..7200, "Invalid subagent budget")
            requireApi("createdAt" in run, "Missing subagent creation time")
            for (key in listOf("createdAt", "startedAt", "finishedAt")) if (key in run) timestamp(run, key)
            if ("thinkingLevel" in run) requireApi(run.s("thinkingLevel").isBlank() ||
                com.openminis.app.data.model.ThinkingLevel.parseOrNull(run.s("thinkingLevel")) != null, "Invalid thinking level")
            run
        }
        idMap(runs) // Reject duplicate run identities before associating children.
        val bySession = sessions.associateBy { it.s("id") }
        val children = mutableSetOf<String>()
        runs.forEach { run ->
            val parent = bySession[string(run, "parentSessionId")] ?: throw ApiError(400, "Missing subagent parent")
            val child = bySession[string(run, "childSessionId")] ?: throw ApiError(400, "Missing subagent child")
            requireApi(parent.s("id") != child.s("id") && children.add(child.s("id")), "Duplicate or cyclic subagent child")
            requireApi(string(parent, "kind", "normal") == "normal", "A subagent child cannot be a parent")
            requireApi(string(child, "kind") == "subagent" && string(child, "agentRunId") == run.s("id") &&
                string(child, "parentSessionId") == parent.s("id") && string(child, "agentId") == run.s("agentId"), "Inconsistent subagent child mapping")
        }
        sessions.forEach { session ->
            val kind = string(session, "kind", "normal")
            requireApi(kind in setOf("normal", "subagent", "automation"), "Unsupported session kind")
            if (kind == "subagent") requireApi(session.s("id") in children, "Orphan subagent child")
            else requireApi("agentRunId" !in session && "parentSessionId" !in session, "Normal session has subagent references")
        }
        return runs
    }

    private fun desktop(root: JsonObject, warnings: MutableList<JsonElement>) {
        requireApi((root["version"] as? JsonPrimitive)?.intOrNull == 1, "Unsupported desktop export version")
        val incoming = objectValue(root["state"], "Exported state")
        val projects = records(incoming, "projects")
        val providers = records(incoming, "providers")
        val sessions = records(incoming, "sessions")
        val projectMap = idMap(projects)
        val providerMap = idMap(providers)
        val sessionMap = idMap(sessions)
        val runs = subagentRuns(incoming, sessions)
        val runMap = idMap(runs)
        val automationRuns = AutomationHistory.validated(incoming, sessions)
        val automationRunMap = idMap(automationRuns)
        requireApi(runMap.keys.intersect(automationRunMap.keys).isEmpty(), "Reused run id across history kinds")
        val collections = incoming["collections"]?.let { objectValue(it, "Collections") } ?: obj()
        val rawCollections = collectionNames.associateWith { records(collections, it) }
        // Validate source groups BEFORE remapping: deduplication must not make
        // malformed/unknown fields or repeated literal members look acceptable.
        val collectionRecords = rawCollections.mapValues { (name, values) ->
            when (name) {
                "groups" -> values.map(ModelGroups::normalize)
                "schedules", "workflows" -> values.map { AutomationDefinitions.normalize(name, it) }
                else -> values
            }
        }
        val collectionMaps = collectionRecords.mapValues { idMap(it.value) }
        // Deleted roles remain history without binding to a destination role with the same id.
        runs.forEach { run -> collectionMaps.getValue("agents").getOrPut(run.s("agentId")) { id() } }
        automationRuns.forEach { run ->
            val collection = if (run.s("kind") == "schedule") "schedules" else "workflows"
            collectionMaps.getValue(collection).getOrPut(run.s("sourceId")) { id() }
        }
        // Resolve portable identities against the SOURCE, never against models already
        // installed in the destination. A once-unique bare id may collide after merging.
        val sourceModels = providers.flatMap { provider ->
            provider.a("models").map { value ->
                provider.s("id") to (if (value is JsonPrimitive && value.isString) value.content else (value as? JsonObject)?.s("id").orEmpty())
            }.filter { it.second.isNotBlank() }
        }
        fun model(raw: String): String {
            if (raw.startsWith("group:")) return collectionMaps.getValue("groups")[raw.removePrefix("group:")]?.let { "group:$it" }.orEmpty()
            val explicit = sourceModels.filter { (provider, model) -> raw == "$provider:$model" }
            val matches = if (explicit.isNotEmpty()) explicit else sourceModels.filter { it.second == raw }
            requireApi(matches.size <= 1, "Ambiguous imported model reference; use provider:model")
            matches.singleOrNull()?.let { (provider, model) -> return "${providerMap.getValue(provider)}:$model" }
            // Preserve stale qualified references as unavailable, but rebind their provider.
            val prefix = raw.substringBefore(':')
            return if (':' in raw && prefix in providerMap) "${providerMap.getValue(prefix)}:${raw.substringAfter(':')}" else raw
        }
        fun remap(value: JsonElement): JsonElement = when (value) {
            is JsonArray -> JsonArray(value.map(::remap))
            is JsonObject -> JsonObject(value.mapValues { (key, child) ->
                if (child is JsonPrimitive && child.isString) {
                    val raw = child.content
                    when (key) {
                        "modelId", "requestedModelId", "defaultModelId", "agentModelId", "subAgentModelId" -> str(model(raw))
                        "projectId" -> str(projectMap[raw].orEmpty())
                        "sessionId", "parentSessionId", "childSessionId" -> str(sessionMap[raw].orEmpty())
                        "agentRunId" -> str(runMap[raw].orEmpty())
                        "automationRunId" -> str(automationRunMap[raw].orEmpty())
                        "providerId", "providerInstanceId" -> str(providerMap[raw].orEmpty())
                        "groupId" -> str(collectionMaps["groups"]?.get(raw).orEmpty())
                        "agentId" -> str(collectionMaps["agents"]?.get(raw).orEmpty())
                        "workflowId" -> str(collectionMaps["workflows"]?.get(raw).orEmpty())
                        "scheduleId" -> str(collectionMaps["schedules"]?.get(raw).orEmpty())
                        else -> child
                    }
                } else if (key == "memberModelIds" && child is JsonArray) JsonArray(child.map {
                    requireApi(it is JsonPrimitive && it.isString, "Invalid model reference")
                    str(model(it.jsonPrimitive.content))
                }) else if (key == "memberCosts" && child is JsonObject) {
                    val costs = linkedMapOf<String, JsonElement>()
                    child.forEach { (reference, cost) ->
                        val canonical = model(reference)
                        requireApi(canonical !in costs, "Ambiguous imported member costs")
                        costs[canonical] = cost
                    }
                    JsonObject(costs)
                } else if (key in setOf("input", "prompt", "content", "code", "result", "arguments", "toolTranscript", "toolInvocations")) child
                else remap(child)
            })
            else -> value
        }
        projects.forEach { value ->
            val name = string(value, "name", "Imported")
            requireApi(name.isNotBlank(), "Project name is required")
            store.put("projects", obj("id" to str(projectMap.getValue(value.s("id"))), "name" to str(name), "directory" to str(""), "createdAt" to timestamp(value, "createdAt")))
        }
        providers.forEach { value -> providerMap[value.s("id")] = addProvider(value).s("id") }
        val sourceApprovalIds = mutableSetOf<String>()
        fun newApprovalId(old: String): String {
            requireApi(sourceApprovalIds.add(old), "Duplicate tool approval id")
            return id()
        }
        sessions.forEach { value ->
            val messages = records(value, "messages").map { message ->
                val role = string(message, "role")
                requireApi(role in setOf("user", "assistant", "system"), "Invalid message role")
                val status = string(message, "status", "complete")
                requireApi(status in setOf("complete", "streaming", "error", "stopped", "interrupted"), "Invalid message status")
                obj("id" to str(id()), "role" to str(role), "content" to str(string(message, "content")),
                    "createdAt" to timestamp(message, "createdAt"), "status" to str(if (status == "streaming") "interrupted" else status))
                    .patch(if ("error" in message) obj("error" to str(string(message, "error"))) else obj())
                    .patch(remap(JsonObject(message.filterKeys { it in setOf("modelId", "requestedModelId", "groupId", "agentRunId", "automationRunId", "parentSessionId", "childSessionId", "sessionId", "agentId", "projectId", "providerId", "providerInstanceId") }.mapValues { (_, v) ->
                        requireApi(v is JsonPrimitive && v.isString, "Invalid message routing reference")
                        v
                    })).jsonObject)
                    .patch(if ("attempts" in message) obj("attempts" to JsonArray(records(message, "attempts").map { attempt ->
                        val outcome = string(attempt, "status", "interrupted")
                        requireApi(outcome in setOf("running", "complete", "error", "stopped", "interrupted"), "Invalid attempt status")
                        obj("modelId" to str(model(string(attempt, "modelId"))), "status" to str(if (outcome == "running") "interrupted" else outcome))
                            .patch(if ("error" in attempt) obj("error" to str(string(attempt, "error"))) else obj())
                            .patch(if ("httpStatus" in attempt) {
                                val code = (attempt["httpStatus"] as? JsonPrimitive)?.intOrNull
                                requireApi(code in 100..599, "Invalid attempt HTTP status")
                                obj("httpStatus" to num(code!!))
                            } else obj())
                    })) else obj())
                    // Only explicit metadata is remapped. Arguments/results remain opaque.
                    .patch(ToolHistory.importedMessage(message, ::newApprovalId) { raw -> projectMap[raw].orEmpty() })
            }
            store.put("sessions", obj("id" to str(sessionMap.getValue(value.s("id"))), "title" to str(string(value, "title", "Imported conversation")),
                "projectId" to str(projectMap[string(value, "projectId")].orEmpty()), "modelId" to str(model(string(value, "modelId"))),
                "createdAt" to timestamp(value, "createdAt"), "updatedAt" to timestamp(value, "updatedAt"),
                "running" to bool(false), "messages" to JsonArray(messages)).patch(
                    if (value.s("kind") == "subagent") remap(obj("kind" to str("subagent"),
                        "agentRunId" to str(value.s("agentRunId")), "parentSessionId" to str(value.s("parentSessionId")),
                        "agentId" to str(value.s("agentId")))).jsonObject
                    else if (value.s("kind") == "automation") obj("kind" to str("automation"),
                        "automationRunId" to str(automationRunMap.getValue(value.s("automationRunId"))),
                        "automationStepIndex" to value.getValue("automationStepIndex"))
                    else if ("kind" in value) obj("kind" to str("normal")) else obj()))
        }
        runs.forEach { run ->
            var mapped = remap(run).jsonObject.patch(obj("id" to str(runMap.getValue(run.s("id")))))
            if (run.s("status") == "running") mapped = mapped.patch(obj("status" to str("interrupted"),
                "finishedAt" to num(now()), "error" to str("Imported history; task was not resubmitted")))
            store.put("agentRuns", mapped)
        }
        automationRuns.forEach { run ->
            val collection = if (run.s("kind") == "schedule") "schedules" else "workflows"
            val mapped = run.patch(obj("id" to str(automationRunMap.getValue(run.s("id"))),
                "sourceId" to str(collectionMaps.getValue(collection).getValue(run.s("sourceId"))),
                "steps" to JsonArray(run.a("steps").map { value ->
                    val step = value.jsonObject
                    step.patch(obj("sessionId" to str(sessionMap.getValue(step.s("sessionId"))),
                        "modelId" to str(model(step.s("modelId"))),
                        "modelIds" to JsonArray(step.a("modelIds").map { str(model(it.jsonPrimitive.content)) })))
                })))
            store.put("automationRuns", AutomationHistory.recovered(AutomationHistory.public(mapped), "Imported history"))
        }
        collectionRecords.forEach { (name, values) -> values.forEach { value ->
            val newId = collectionMaps.getValue(name).getValue(value.s("id"))
            val mappedValue = if (name == "groups") {
                // GroupTargets deduplicates resolved identities in member order. Keep
                // that exact first-member cost policy, not whichever JSON cost key wins.
                val firstReferences = linkedMapOf<String, String>()
                value.a("memberModelIds").forEach { member ->
                    val raw = member.jsonPrimitive.content
                    firstReferences.putIfAbsent(model(raw), raw)
                }
                val costs = value["memberCosts"] as? JsonObject ?: obj()
                val mappedCosts = linkedMapOf<String, JsonElement>()
                firstReferences.forEach { (canonical, raw) -> costs[raw]?.let { mappedCosts[canonical] = it } }
                if (firstReferences.size < value.a("memberModelIds").size) warnings += obj(
                    "code" to str("group-aliases-collapsed"), "groupId" to str(newId),
                    "costPolicy" to str("first-member"),
                    "message" to str("Equivalent model references were merged; the first member's cost was retained"))
                remap(JsonObject(value.filterKeys { it !in setOf("memberModelIds", "memberCosts") })).jsonObject.patch(obj(
                    "memberModelIds" to JsonArray(firstReferences.keys.map(::str)), "memberCosts" to JsonObject(mappedCosts)))
            } else remap(value).jsonObject
            val mapped = mappedValue.patch(obj("id" to str(newId), "createdAt" to timestamp(value, "createdAt"))).let {
                // Resource connections always require a new explicit opt-in after restore.
                if (name in setOf("mcp", "schedules", "workflows")) it.patch(obj("enabled" to bool(false))) else it
            }
            store.collectionPut(name, mapped)
        } }
        incoming["settings"]?.let { settings ->
            val safe = objectValue(settings, "Settings")
            requireApi(safe.keys.all { it in settingNames }, "Unsupported imported setting")
            store.settings(remap(safe).jsonObject)
        }
        for (name in listOf("usage", "events", "approvals")) records(incoming, name).forEach { value ->
            var mapped = remap(value).jsonObject.patch(obj("id" to str(id())))
            // Restoring history never restores an authorization to execute an action.
            if (name == "approvals") mapped = mapped.patch(obj("status" to str("invalidated"), "approved" to bool(false), "imported" to bool(true)))
            store.put(name, mapped)
        }
    }

    private fun android(root: JsonObject) {
        val instances = records(root, "instances")
        idMap(instances) // reject missing/duplicate identities before any record is persisted
        val entriesKey = if ("entries" in root) "entries" else "modelEntries"
        val entries = records(root, entriesKey)
        val providerMap = mutableMapOf<String, String>()
        val entryModels = mutableMapOf<String, String>()
        val entryCosts = mutableMapOf<String, Int>()
        instances.forEach { instance ->
            val type = string(instance, "providerType")
            requireApi(type in providerTypes, "Unsupported Android provider type")
            requireApi(!instance.b("azureMode") && !instance.b("useResponsesAPI"), "Azure and Responses imports need a supported desktop adapter")
            requireApi(instance.s("credentialType", "apiKey") == "apiKey", "OAuth credentials must be connected separately on desktop")
            val custom = instance.s("customBaseURL")
            var base = custom.ifBlank { defaultBase(type) }
            if (custom.isNotBlank() && instance.b("appendV1Suffix", true) && !base.trimEnd('/').endsWith("/v1")) base = base.trimEnd('/') + "/v1"
            val selected = entries.filter { it.s("providerInstanceId") == instance.s("id") }
            val modelIds = selected.map { objectValue(it["model"], "Android model").s("id") }
            requireApi(modelIds.distinct().size == modelIds.size, "Android entries sharing the same provider and model need distinct desktop adapters; duplicate entries are unsupported")
            val models = JsonArray(selected.map { entry ->
                val original = objectValue(entry["model"], "Android model")
                val overrides = entry["overrides"]?.let { objectValue(it, "Model overrides") } ?: obj()
                requireApi(!overrides.containsKey("id") || overrides["id"] is JsonNull || overrides.s("id") == original.s("id"), "Android model id overrides are unsupported")
                val merged = original.patch(JsonObject(overrides.filter { it.value !is JsonNull }))
                merged.patch(obj("name" to str(merged.s("displayName", merged.s("id")))))
            })
            val saved = addProvider(obj("name" to str(string(instance, "label", type)), "type" to str(type), "baseUrl" to str(base),
                "enabled" to bool(instance.b("isEnabled", true)), "models" to models, "apiKey" to str(instance.s("apiKey"))))
            providerMap[instance.s("id")] = saved.s("id")
            selected.forEach { entry ->
                val uuid = entry.s("uuid", entry.s("id"))
                if (uuid.isNotBlank()) {
                    requireApi(uuid !in entryModels, "Duplicate Android model entry id")
                    entryModels[uuid] = "${saved.s("id")}:${objectValue(entry["model"], "Android model").s("id")}"
                    entry["costTier"]?.takeIf { it !is JsonNull }?.let { cost ->
                        requireApi(cost is JsonPrimitive && !cost.isString && cost.intOrNull in 0..1_000_000, "Invalid Android model cost")
                        entryCosts[uuid] = cost.jsonPrimitive.int
                    }
                }
            }
        }
        requireApi(entries.all { it.s("providerInstanceId") in providerMap }, "Android model references an unknown provider")
        val groupKey = if ("groups" in root) "groups" else "modelGroups"
        records(root, groupKey).forEach { group ->
            val memberEntries = group["memberEntryIds"] as? JsonArray ?: throw ApiError(400, "Android group members must be an array")
            val members = memberEntries.map { member ->
                requireApi(member is JsonPrimitive && member.isString, "Invalid group member")
                entryModels[member.jsonPrimitive.content] ?: throw ApiError(400, "Android group references an unknown model entry")
            }
            val costs = memberEntries.mapNotNull { member ->
                val entry = member.jsonPrimitive.content
                entryCosts[entry]?.let { entryModels.getValue(entry) to num(it) }
            }.toMap()
            val value = JsonObject(group.filterKeys { it != "memberEntryIds" }).patch(obj("id" to str(id()), "createdAt" to num(now()),
                "memberModelIds" to JsonArray(members.map(::str)), "memberCosts" to JsonObject(costs), "defaultModelId" to str(members.firstOrNull().orEmpty())))
            store.collectionPut("groups", value)
        }
    }
}

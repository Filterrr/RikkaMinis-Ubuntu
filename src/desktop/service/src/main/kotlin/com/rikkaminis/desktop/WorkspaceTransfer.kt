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
            is JsonObject -> JsonObject(value.filterKeys { !secret(it) && it != "hasKey" }.mapValues { (key, child) ->
                if (normalized(key) in pathNames && child is JsonPrimitive && child.isString && absolutePath(child.content)) str("")
                else cleanMetadata(child)
            })
            is JsonArray -> JsonArray(value.map(::cleanMetadata))
            else -> value
        }
    }

    fun export(): JsonObject = synchronized(store) {
        val snapshot = store.snapshot()
        val safe = cleanMetadata(snapshot).jsonObject.patch(obj(
            "projects" to JsonArray(snapshot.a("projects").map { element ->
                cleanMetadata(element).jsonObject.patch(obj("directory" to str("")))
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
            when {
                parsed is JsonArray -> providers(parsed.map { objectValue(it, "Provider") })
                parsed is JsonObject && parsed.s("format") == "rikka-desktop" -> desktop(parsed)
                parsed is JsonObject && (parsed.s("format") == "rikka-providers" || ("providers" in parsed && "version" !in parsed && "settings" !in parsed)) -> providers(records(parsed, "providers"))
                parsed is JsonObject && parsed["instances"] is JsonArray -> android(parsed)
                else -> throw ApiError(400, "Unsupported import format")
            }
            ok()
        }
    }

    private fun providers(values: List<JsonObject>) {
        // Store.transaction suppresses all intermediate disk writes and rolls back on any error.
        values.forEach { addProvider(it) }
    }

    private fun desktop(root: JsonObject) {
        requireApi((root["version"] as? JsonPrimitive)?.intOrNull == 1, "Unsupported desktop export version")
        val incoming = objectValue(root["state"], "Exported state")
        val projects = records(incoming, "projects")
        val providers = records(incoming, "providers")
        val sessions = records(incoming, "sessions")
        val projectMap = idMap(projects)
        val providerMap = idMap(providers)
        val sessionMap = idMap(sessions)
        val collections = incoming["collections"]?.let { objectValue(it, "Collections") } ?: obj()
        val collectionRecords = collectionNames.associateWith { records(collections, it) }
        val collectionMaps = collectionRecords.mapValues { idMap(it.value) }
        fun model(raw: String): String {
            val prefix = raw.substringBefore(':')
            return if (':' in raw && prefix in providerMap) "${providerMap.getValue(prefix)}:${raw.substringAfter(':')}" else raw
        }
        fun remap(value: JsonElement): JsonElement = when (value) {
            is JsonArray -> JsonArray(value.map(::remap))
            is JsonObject -> JsonObject(value.mapValues { (key, child) ->
                if (child is JsonPrimitive && child.isString) {
                    val raw = child.content
                    when (key) {
                        "modelId", "defaultModelId", "agentModelId", "subAgentModelId" -> str(model(raw))
                        "projectId" -> str(projectMap[raw].orEmpty())
                        "sessionId" -> str(sessionMap[raw].orEmpty())
                        "providerId", "providerInstanceId" -> str(providerMap[raw].orEmpty())
                        "groupId" -> str(collectionMaps["groups"]?.get(raw).orEmpty())
                        "agentId" -> str(collectionMaps["agents"]?.get(raw).orEmpty())
                        "workflowId" -> str(collectionMaps["workflows"]?.get(raw).orEmpty())
                        else -> child
                    }
                } else if (key == "memberModelIds" && child is JsonArray) JsonArray(child.map {
                    requireApi(it is JsonPrimitive && it.isString, "Invalid model reference")
                    str(model(it.jsonPrimitive.content))
                }) else remap(child)
            })
            else -> value
        }
        projects.forEach { value ->
            val name = string(value, "name", "Imported")
            requireApi(name.isNotBlank(), "Project name is required")
            store.put("projects", obj("id" to str(projectMap.getValue(value.s("id"))), "name" to str(name), "directory" to str(""), "createdAt" to timestamp(value, "createdAt")))
        }
        providers.forEach { value -> providerMap[value.s("id")] = addProvider(value).s("id") }
        sessions.forEach { value ->
            val messages = records(value, "messages").map { message ->
                val role = string(message, "role")
                requireApi(role in setOf("user", "assistant", "system"), "Invalid message role")
                val status = string(message, "status", "complete")
                requireApi(status in setOf("complete", "streaming", "error", "stopped", "interrupted"), "Invalid message status")
                obj("id" to str(id()), "role" to str(role), "content" to str(string(message, "content")),
                    "createdAt" to timestamp(message, "createdAt"), "status" to str(if (status == "streaming") "interrupted" else status))
                    .patch(if ("error" in message) obj("error" to str(string(message, "error"))) else obj())
            }
            store.put("sessions", obj("id" to str(sessionMap.getValue(value.s("id"))), "title" to str(string(value, "title", "Imported conversation")),
                "projectId" to str(projectMap[string(value, "projectId")].orEmpty()), "modelId" to str(model(string(value, "modelId"))),
                "createdAt" to timestamp(value, "createdAt"), "updatedAt" to timestamp(value, "updatedAt"),
                "running" to bool(false), "messages" to JsonArray(messages)))
        }
        collectionRecords.forEach { (name, values) -> values.forEach { value ->
            val mapped = remap(value).jsonObject.patch(obj("id" to str(collectionMaps.getValue(name).getValue(value.s("id"))), "createdAt" to timestamp(value, "createdAt")))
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
        instances.forEach { instance ->
            val type = string(instance, "providerType")
            requireApi(type in providerTypes, "Unsupported Android provider type")
            requireApi(!instance.b("azureMode") && !instance.b("useResponsesAPI"), "Azure and Responses imports need a supported desktop adapter")
            requireApi(instance.s("credentialType", "apiKey") == "apiKey", "OAuth credentials must be connected separately on desktop")
            val custom = instance.s("customBaseURL")
            var base = custom.ifBlank { defaultBase(type) }
            if (custom.isNotBlank() && instance.b("appendV1Suffix", true) && !base.trimEnd('/').endsWith("/v1")) base = base.trimEnd('/') + "/v1"
            val selected = entries.filter { it.s("providerInstanceId") == instance.s("id") }
            val models = JsonArray(selected.map { entry ->
                val original = objectValue(entry["model"], "Android model")
                val overrides = entry["overrides"]?.let { objectValue(it, "Model overrides") } ?: obj()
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
                }
            }
        }
        requireApi(entries.all { it.s("providerInstanceId") in providerMap }, "Android model references an unknown provider")
        val groupKey = if ("groups" in root) "groups" else "modelGroups"
        records(root, groupKey).forEach { group ->
            val members = (group["memberEntryIds"] as? JsonArray ?: JsonArray(emptyList())).map { member ->
                requireApi(member is JsonPrimitive && member.isString, "Invalid group member")
                entryModels[member.jsonPrimitive.content] ?: throw ApiError(400, "Android group references an unknown model entry")
            }
            val value = JsonObject(group.filterKeys { it != "memberEntryIds" }).patch(obj("id" to str(id()), "createdAt" to num(now()),
                "memberModelIds" to JsonArray(members.map(::str)), "defaultModelId" to str(members.firstOrNull().orEmpty())))
            store.collectionPut("groups", value)
        }
    }
}

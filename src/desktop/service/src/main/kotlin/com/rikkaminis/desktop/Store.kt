package com.rikkaminis.desktop

import kotlinx.serialization.json.*
import java.nio.file.*
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

val codec = Json { prettyPrint = true; ignoreUnknownKeys = true }
fun obj(vararg values: Pair<String, JsonElement>) = JsonObject(mapOf(*values))
fun str(s: String) = JsonPrimitive(s)
fun num(n: Number) = JsonPrimitive(n)
fun bool(b: Boolean) = JsonPrimitive(b)
fun now() = System.currentTimeMillis()
fun id() = UUID.randomUUID().toString()
fun JsonObject.s(k: String, default: String = "") = (this[k] as? JsonPrimitive)?.contentOrNull ?: default
fun JsonObject.b(k: String, default: Boolean = false) = (this[k] as? JsonPrimitive)?.booleanOrNull ?: default
fun JsonObject.a(k: String) = this[k] as? JsonArray ?: JsonArray(emptyList())
fun JsonObject.patch(other: JsonObject) = JsonObject(toMutableMap().apply { putAll(other) })
fun ok() = obj("ok" to bool(true))
class ApiError(val status: Int, override val message: String): RuntimeException(message)
fun requireApi(value: Boolean, message: String, status: Int = 400) { if (!value) throw ApiError(status, message) }
val collectionNames = setOf("skills", "mcp", "memory", "schedules", "workflows", "agents", "groups")

/** A desktop-only workspace. Credentials are stored separately, never in state or export. */
class Store(val directory: Path) {
    private val stateFile = directory.resolve("workspace.json")
    private val keysFile = directory.resolve("credentials.json")
    // Shared commit journal for imports and provider+credential mutations. Keep the
    // historical filename so interrupted commits from older versions remain recoverable.
    private val importJournal = directory.resolve(".import-commit.json")
    private var batching = false
    private var journalPending = false
    var state: JsonObject
        private set
    private val keys = mutableMapOf<String, String>()
    init {
        Files.createDirectories(directory)
        privatePermissions(directory, true)
        val committed = if (Files.exists(importJournal)) codec.parseToJsonElement(Files.readString(importJournal)).jsonObject else null
        state = committed?.get("state")?.jsonObject
            ?: if (Files.exists(stateFile)) codec.parseToJsonElement(Files.readString(stateFile)).jsonObject else initial()
        val credentials = committed?.get("credentials")?.jsonObject
            ?: if (Files.exists(keysFile)) codec.parseToJsonElement(Files.readString(keysFile)).jsonObject else obj()
        credentials.forEach { (k, v) -> keys[k] = v.jsonPrimitive.content }
        journalPending = committed != null
        setArray("automationRuns", state.a("automationRuns").map { element -> AutomationHistory.recovered(element.jsonObject, "Service restarted") })
        // A prior process may have exited while streaming. Never leave a phantom run.
        setArray("agentRuns", state.a("agentRuns").map { element ->
            val run = element.jsonObject
            if (run.s("status") == "running") run.patch(obj("status" to str("interrupted"),
                "finishedAt" to num(now()), "error" to str("Service restarted; task was not resubmitted"))) else run
        })
        setArray("sessions", state.a("sessions").map { element ->
            val s = element.jsonObject
            s.patch(obj("running" to bool(false), "messages" to JsonArray(s.a("messages").map { m ->
                val original = m.jsonObject
                val message = if (original["toolInvocations"] is JsonArray) original.patch(obj("toolInvocations" to JsonArray(original.a("toolInvocations").map { value ->
                    val tool = value.jsonObject
                    if (tool.s("status") in setOf("pending", "approved", "running")) tool.patch(obj("status" to str("interrupted"),
                        "error" to str("Service restarted; approval was not restored and no tool was resubmitted"))) else tool
                }))) else original
                val recovered = if (message.s("status") == "streaming") message.patch(obj("status" to str("interrupted"), "error" to str("Service restarted"))) else message
                if ("attempts" in recovered) recovered.patch(obj("attempts" to JsonArray(recovered.a("attempts").map { value ->
                    val attempt = value.jsonObject
                    if (attempt.s("status") == "running") attempt.patch(obj("status" to str("interrupted"))) else attempt
                }))) else recovered
            })))
        })
        save()
    }
    private fun initial() = obj(
        "projects" to JsonArray(listOf(obj("id" to str(id()), "name" to str("Personal"), "directory" to str(""), "createdAt" to num(now())))),
        "sessions" to JsonArray(emptyList()), "providers" to JsonArray(emptyList()),
        "settings" to obj("theme" to str("system"), "thinkingLevel" to str("HIGH"), "defaultModelId" to str(""), "soul" to str(""), "sendWithEnter" to bool(true)),
        "collections" to JsonObject(collectionNames.associateWith { JsonArray(emptyList()) }),
        "agentRuns" to JsonArray(emptyList()), "automationRuns" to JsonArray(emptyList()),
        "usage" to JsonArray(emptyList()), "events" to JsonArray(emptyList()), "approvals" to JsonArray(emptyList())
    )
    @Synchronized fun snapshot(): JsonObject = state.patch(obj(
        "providers" to JsonArray(state.a("providers").map { sanitizeProvider(it.jsonObject) }),
        "collections" to JsonObject(collectionNames.associateWith { JsonArray(collection(it)) }),
        "agentRuns" to JsonArray(state.a("agentRuns").map { DesktopSubagents.public(it.jsonObject) }),
        "automationRuns" to JsonArray(state.a("automationRuns").map { AutomationHistory.public(it.jsonObject) }),
    ))
    @Synchronized fun array(name: String) = state.a(name).map { it.jsonObject }
    @Synchronized fun find(name: String, itemId: String) = array(name).find { it.s("id") == itemId } ?: throw ApiError(404, "Record not found")
    @Synchronized fun setArray(name: String, values: List<JsonElement>) { state = state.patch(obj(name to JsonArray(values))) }
    @Synchronized fun put(name: String, value: JsonObject): JsonObject {
        val values = array(name).toMutableList(); val index = values.indexOfFirst { it.s("id") == value.s("id") }
        if (index >= 0) values[index] = value else values += value
        setArray(name, values); return value
    }
    @Synchronized fun delete(name: String, itemId: String) { find(name, itemId); setArray(name, array(name).filter { it.s("id") != itemId }); save() }
    /** Remove only the project record: sessions and files outlive their grouping. */
    @Synchronized fun deleteProject(projectId: String) {
        find("projects", projectId)
        setArray("projects", array("projects").filter { it.s("id") != projectId })
        setArray("sessions", array("sessions").map { session ->
            if (session.s("projectId") == projectId) session.patch(obj("projectId" to JsonNull)) else session
        })
        save()
    }
    @Synchronized fun settings() = state["settings"]!!.jsonObject
    @Synchronized fun settings(patch: JsonObject): JsonObject {
        val allowed = setOf("theme", "thinkingLevel", "defaultModelId", "soul", "sendWithEnter", "language", "fontSize", "notifications")
        requireApi(patch.keys.all { it in allowed }, "Unsupported setting")
        for (name in setOf("theme", "thinkingLevel", "defaultModelId", "soul", "language")) if (name in patch) {
            val v = patch[name]
            requireApi(v is JsonPrimitive && v.isString, "Setting must be a string")
        }
        for (name in setOf("sendWithEnter", "notifications")) if (name in patch) {
            val v = patch[name]
            requireApi(v is JsonPrimitive && !v.isString && v.booleanOrNull != null, "Setting must be a boolean")
        }
        if ("fontSize" in patch) {
            val v = patch["fontSize"]
            requireApi(v is JsonPrimitive && !v.isString && v.intOrNull in 10..32, "Font size must be between 10 and 32")
        }
        if ("theme" in patch) requireApi(patch.s("theme") in setOf("light", "dark", "system"), "Invalid theme")
        if ("thinkingLevel" in patch) requireApi(com.openminis.app.data.model.ThinkingLevel.parseOrNull(patch.s("thinkingLevel")) != null, "Invalid thinking level")
        val value = settings().patch(patch); state = state.patch(obj("settings" to value)); save(); return value
    }
    @Synchronized fun collection(name: String): List<JsonObject> {
        requireApi(name in collectionNames, "Unknown collection", 404)
        return state["collections"]!!.jsonObject.a(name).map { if (name == "groups") ModelGroups.public(it.jsonObject) else it.jsonObject }
    }
    @Synchronized fun collectionPut(name: String, item: JsonObject): JsonObject {
        val value = when (name) {
            "groups" -> ModelGroups.normalize(item)
            "agents" -> AgentRoles.normalize(item)
            "schedules", "workflows" -> AutomationDefinitions.normalize(name, item)
            else -> item
        }
        val items = collection(name).filter { it.s("id") != value.s("id") } + value
        val c = state["collections"]!!.jsonObject.patch(obj(name to JsonArray(items)))
        state = state.patch(obj("collections" to c)); save(); return value
    }
    @Synchronized fun collectionDelete(name: String, itemId: String) {
        val items = collection(name); requireApi(items.any { it.s("id") == itemId }, "Record not found", 404)
        state = state.patch(obj("collections" to state["collections"]!!.jsonObject.patch(obj(name to JsonArray(items.filter { it.s("id") != itemId })))))
        save()
    }
    @Synchronized fun key(providerId: String) = keys[providerId].orEmpty()
    @Synchronized fun updateKey(providerId: String, body: JsonObject) {
        if (body.b("clearKey")) keys.remove(providerId)
        else if (body.s("apiKey").isNotBlank()) keys[providerId] = body.s("apiKey")
        if (!batching) {
            if (journalPending) save() else writeAtomic(keysFile, keyJson().toString())
        }
    }
    @Synchronized fun sanitizeProvider(p: JsonObject) = JsonObject(p.filterKeys { it !in setOf("apiKey", "clearKey") }).patch(obj("hasKey" to bool(key(p.s("id")).isNotBlank())))
    /** Validation and all in-memory changes roll back until the private journal is atomically installed. */
    @Synchronized fun <T> transaction(operation: () -> T): T {
        check(!batching) { "Nested workspace transactions are not supported" }
        val oldState = state
        val oldKeys = keys.toMap()
        var committed = false
        batching = true
        try {
            val result = operation()
            writeAtomic(importJournal, obj("state" to state, "credentials" to keyJson()).toString())
            committed = true
            journalPending = true
            batching = false
            // The journal already contains the complete committed state. A failed mirror write
            // must not turn a committed import into a misleading error that users retry.
            runCatching { materializeJournal() }
            return result
        } catch (failure: Throwable) {
            if (!committed) {
                state = oldState
                keys.clear()
                keys.putAll(oldKeys)
            }
            throw failure
        } finally {
            batching = false
        }
    }
    private fun keyJson() = JsonObject(keys.mapValues { str(it.value) })
    private fun materializeJournal() {
        writeAtomic(keysFile, keyJson().toString())
        writeAtomic(stateFile, codec.encodeToString(JsonObject.serializer(), state))
        Files.deleteIfExists(importJournal)
        journalPending = false
    }
    @Synchronized fun save() {
        if (batching) return
        if (journalPending) {
            // Include mutations made since a previous mirror failed before clearing its journal.
            writeAtomic(importJournal, obj("state" to state, "credentials" to keyJson()).toString())
            // This is already a durable logical commit, exactly like transaction().
            // A still-blocked mirror must not prevent restart or report a false failure;
            // retain the complete journal until every mirror can be replaced.
            runCatching { materializeJournal() }
        } else writeAtomic(stateFile, codec.encodeToString(JsonObject.serializer(), state))
    }
    private fun writeAtomic(path: Path, content: String) {
        val temp = Files.createTempFile(directory, ".rikka-", ".tmp")
        try { privatePermissions(temp, false); Files.writeString(temp, content)
            try { Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING) }
            // The moved file already carries the private temp-file permissions. No fallible
            // operation may run after the atomic journal commit point and before return.
        } finally { Files.deleteIfExists(temp) }
    }
}
fun privatePermissions(path: Path, directory: Boolean) {
    if (Files.getFileStore(path).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(if (directory) "rwx------" else "rw-------"))
}
fun defaultDataDirectory(): Path {
    System.getenv("RIKKA_DESKTOP_DATA")?.takeIf { it.isNotBlank() }?.let { return Path.of(it) }
    val home = System.getProperty("user.home")
    val os = System.getProperty("os.name").lowercase()
    return when {
        os.contains("win") -> Path.of(System.getenv("LOCALAPPDATA") ?: "$home/AppData/Local", "RikkaMinis", "desktop")
        os.contains("mac") -> Path.of(home, "Library", "Application Support", "RikkaMinis", "desktop")
        else -> Path.of(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "rikkaminis-desktop")
    }
}

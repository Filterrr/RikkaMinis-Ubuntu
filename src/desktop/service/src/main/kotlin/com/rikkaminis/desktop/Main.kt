package com.rikkaminis.desktop

import com.sun.net.httpserver.*
import kotlinx.serialization.json.*
import java.net.*
import java.nio.file.*
import java.util.concurrent.Executors

class DesktopService(val store: Store, private val token: String, port: Int = 0): AutoCloseable {
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 32)
    private val executor = Executors.newFixedThreadPool(8)
    private val upstream = Upstream(store)
    private val subagents = DesktopSubagents(store, upstream)
    private val automation = DesktopAutomation(store, upstream)
    private val context = ExplicitContext(store)
    private val files = WorkspaceFiles(store)
    private val transfer = WorkspaceTransfer(store) { body -> saveProvider(body, null) }
    val port get() = server.address.port
    init {
        require(token.length >= 24) { "RIKKA_DESKTOP_TOKEN must contain at least 24 characters" }
        server.executor = executor
        server.createContext("/api/") { exchange -> handle(exchange) }
    }
    fun start() { server.start(); automation.start() }
    private fun handle(x: HttpExchange) {
        try {
            requireApi(x.remoteAddress.address.isLoopbackAddress, "Loopback only", 403)
            requireApi(x.requestHeaders.getFirst("Authorization") == "Bearer $token", "Unauthorized", 401)
            requireApi(x.requestHeaders.getFirst("Origin") == null, "Browser origins are not accepted", 403)
            val limit = if (x.requestMethod == "POST" && x.requestURI.path == "/api/import") WorkspaceTransfer.MAX_IMPORT_BYTES else 4 * 1024 * 1024
            val bytes = x.requestBody.use { it.readNBytes(limit + 1) }
            requireApi(bytes.size <= limit, "Request exceeds ${limit / (1024 * 1024)} MiB", 413)
            val body = if (bytes.isEmpty()) obj() else try { codec.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject } catch (_: Exception) { throw ApiError(400, "Expected a JSON object") }
            val result = route(x.requestMethod, x.requestURI, body)
            send(x, 200, result)
        } catch (e: Exception) {
            val status = if (e is ApiError) e.status else if (e is IllegalArgumentException || e is NoSuchFileException) 400 else 500
            val message = if (e is ApiError) e.message else if (status == 400) "Invalid request or unavailable path" else "Service operation failed"
            runCatching { send(x, status, obj("error" to str(message))) }
        } finally { x.close() }
    }
    private fun send(x: HttpExchange, code: Int, body: JsonElement) {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        x.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        x.responseHeaders.set("Cache-Control", "no-store")
        x.responseHeaders.set("X-Content-Type-Options", "nosniff")
        x.sendResponseHeaders(code, bytes.size.toLong()); x.responseBody.use { it.write(bytes) }
    }
    private fun route(method: String, uri: URI, body: JsonObject): JsonElement {
        val p = uri.path.removePrefix("/api/").trim('/').split('/')
        val resource = p[0]; val itemId = p.getOrNull(1)
        val query = uri.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { pair ->
            val (k,v) = pair.split('=', limit = 2); URLDecoder.decode(k, Charsets.UTF_8) to URLDecoder.decode(v, Charsets.UTF_8)
        }
        when {
            method == "GET" && resource == "health" -> return obj("version" to str("1.0.0"), "platform" to str(System.getProperty("os.name")), "sharedCore" to bool(true), "capabilities" to obj("terminal" to bool(true), "files" to bool(true), "notifications" to bool(false), "androidDevice" to bool(false), "textSubagents" to bool(true), "readOnlySubagentTools" to bool(true), "subagentToolMode" to str("explicit-read-only-per-call-approval"), "explicitContext" to bool(true), "agentTools" to bool(true), "agentToolMode" to str("read-only-per-call-approval"), "approvedHostTools" to bool(true), "hostToolMode" to str("explicit-scopes-per-call-approval"), "hostToolsRequireSecureDirectory" to bool(true), "hostCommandSandbox" to bool(false), "mcpResources" to bool(true), "mcpResourceMode" to str("unauthenticated-streamable-http-per-call-approval"), "mcpRemoteTools" to bool(false), "textAutomation" to bool(true), "scheduledTextRuns" to bool(true), "textWorkflows" to bool(true), "automationMode" to str("text-only-app-open"), "automationOsWakeup" to bool(false)))
            method == "GET" && resource == "state" -> return synchronized(store) { store.snapshot().patch(obj("agentRuns" to subagents.list(), "automation" to automation.status())) }
            method == "GET" && p == listOf("automation", "status") -> return automation.status()
            method == "POST" && p == listOf("automation", "preview") -> return automation.preview(body)
            method == "POST" && p == listOf("automation", "runs") -> return automation.run(body)
            method == "POST" && p == listOf("automation", "arms") -> return automation.arm(body)
            method == "DELETE" && resource == "automation" && itemId == "arms" && p.size == 3 -> return automation.disarm(p[2])
            method == "GET" && resource == "automation" && itemId == "runs" && p.size == 3 -> return automation.get(p[2])
            method == "POST" && resource == "automation" && itemId == "runs" && p.size == 4 && p[3] == "stop" -> return automation.stop(p[2])
            resource == "subagent-runs" && method == "GET" && itemId == null -> return subagents.list()
            resource == "subagent-runs" && method == "GET" && itemId != null && p.size == 2 -> return subagents.get(itemId)
            resource == "subagent-runs" && method == "POST" && itemId != null && p.getOrNull(2) == "stop" && p.size == 3 -> return subagents.stop(itemId)
            method == "POST" && resource == "sessions" && itemId != null && p.size == 5 && p[2] == "tool-approvals" && p[4] == "decision" -> return upstream.decideTool(itemId, p[3], body)
            method == "POST" && p == listOf("mcp", "resources", "preview") -> return upstream.previewMcp(body)
            method == "POST" && resource == "context" && p.size == 2 && itemId == "preview" -> return context.preview(body)
            method == "PATCH" && resource == "settings" -> return synchronized(store) {
                store.settings(body).also {
                    // Revoke at mutation time, not at a later status/timer sample: ABA must not revive consent.
                    if (body.keys.any { it in setOf("defaultModelId", "thinkingLevel") }) automation.revokeArms()
                }
            }
            method == "GET" && resource == "files" -> return files.list(query["projectId"].orEmpty(), query["path"].orEmpty())
            method == "GET" && resource == "file" -> return files.read(query["projectId"].orEmpty(), query["path"].orEmpty())
            method == "POST" && resource == "file" -> return files.write(body)
            method == "POST" && resource == "terminal" -> return files.terminal(body)
            method == "GET" && resource == "export" -> return transfer.export()
            method == "POST" && resource == "import" -> return synchronized(store) {
                transfer.import(body["data"] ?: throw ApiError(400, "Import data is required")).also { automation.revokeArms() }
            }
            resource == "providers" && method == "POST" && itemId != null && p.getOrNull(2) == "test" -> return upstream.test(store.find("providers", itemId))
            resource == "providers" -> synchronized(store) {
                // Imports already own a Store transaction; ordinary provider mutations must
                // create the same atomic endpoint/protocol/credential commit here, not inside saveProvider.
                if (method == "POST" && itemId == null) return store.transaction { saveProvider(body, null) }.also { automation.revokeArms() }
                requireApi(itemId != null, "Provider id is required", 404)
                val provider = store.find(resource, itemId!!)
                if (method == "PATCH") return store.transaction { saveProvider(body, provider) }.also { automation.revokeArms() }
                if (method == "DELETE") return store.transaction {
                    store.delete(resource, itemId); store.updateKey(itemId, obj("clearKey" to bool(true))); ok()
                }.also { automation.revokeArms() }
            }
            resource == "projects" -> synchronized(store) {
                if (method == "POST" && itemId == null) {
                    requireApi(body.s("name").isNotBlank(), "Project name is required")
                    val project = obj("id" to str(id()), "name" to str(body.s("name")), "directory" to str(projectDirectory(body.s("directory"))), "createdAt" to num(now()))
                    store.put(resource, project); store.save(); return project
                }
                requireApi(itemId != null, "Project id is required", 404)
                val project = store.find(resource, itemId!!)
                if (method == "PATCH") {
                    requireApi(!body.containsKey("name") || body.s("name").isNotBlank(), "Project name is required")
                    val value = project.patch(JsonObject(body.filterKeys { it == "name" })).let { if (body.containsKey("directory")) it.patch(obj("directory" to str(projectDirectory(body.s("directory"))))) else it }
                    store.put(resource, value); store.save(); return value
                }
                if (method == "DELETE") { store.delete(resource, itemId); return ok() }
            }
            resource == "sessions" -> {
                if (method == "POST" && itemId == null) return synchronized(store) {
                    val projectId = body.s("projectId", store.array("projects").firstOrNull()?.s("id").orEmpty())
                    if (projectId.isNotEmpty()) store.find("projects", projectId)
                    val timestamp = now()
                    val session = obj("id" to str(id()), "title" to str(body.s("title", "New conversation")), "projectId" to str(projectId), "modelId" to str(body.s("modelId", store.settings().s("defaultModelId"))), "updatedAt" to num(timestamp), "createdAt" to num(timestamp), "running" to bool(false), "messages" to JsonArray(emptyList()))
                    store.put(resource, session); store.save(); session
                }
                requireApi(itemId != null, "Session id is required", 404)
                if (method == "POST" && p.getOrNull(2) == "subagent-tools" && p.getOrNull(3) == "preview" && p.size == 4) return subagents.preview(itemId!!, body)
                if (method == "POST" && p.getOrNull(2) == "subagent-runs" && p.size == 3) return subagents.start(itemId!!, body)
                if (method == "POST" && p.getOrNull(2) == "messages") return upstream.start(itemId!!, body)
                if (method == "POST" && p.getOrNull(2) == "stop") return upstream.stop(itemId!!)
                synchronized(store) {
                    val session = store.find(resource, itemId!!)
                    if (method == "GET") return session
                    if (method == "PATCH") {
                        requireApi(session.s("kind") != "subagent", "Child transcripts are read-only", 409)
                        requireApi(session.s("kind") != "automation", "Automation transcripts are read-only", 409)
                        requireApi(!session.b("running"), "Stop the active run before editing", 409)
                        if (body.s("projectId").isNotEmpty()) store.find("projects", body.s("projectId"))
                        val value = session.patch(JsonObject(body.filterKeys { it in setOf("title", "modelId", "projectId") })).patch(obj("updatedAt" to num(now())))
                        store.put(resource, value); store.save(); return value
                    }
                    if (method == "DELETE") {
                        requireApi(session.s("kind") != "subagent", "Child transcripts are retained with their task record", 409)
                        requireApi(session.s("kind") != "automation", "Automation transcripts are retained with their run record", 409)
                        requireApi(!store.array("agentRuns").any { it.s("parentSessionId") == itemId }, "Parent has subagent task history; export it before archival", 409)
                        requireApi(!session.b("running"), "Stop the active run before deleting", 409)
                        store.delete(resource, itemId); return ok()
                    }
                }
            }
            resource == "collections" -> synchronized(store) {
                val name = itemId ?: throw ApiError(404, "Collection name is required")
                val entries = store.collection(name); val entryId = p.getOrNull(2)
                if (method == "GET") return JsonArray(entries)
                if (method == "POST" && entryId == null) return store.collectionPut(name, body.patch(obj("id" to str(id()), "createdAt" to num(now()))))
                requireApi(entryId != null, "Item id is required", 404)
                val existing = entries.find { it.s("id") == entryId } ?: throw ApiError(404, "Item not found")
                if (method == "PATCH") return store.collectionPut(name, existing.patch(JsonObject(body.filterKeys { it != "id" && it != "createdAt" }))).also { automation.changed(name, entryId!!) }
                if (method == "DELETE") { store.collectionDelete(name, entryId!!); automation.changed(name, entryId); return ok() }
            }
        }
        throw ApiError(404, "API route not found")
    }
    private fun projectDirectory(value: String): String {
        if (value.isBlank()) return ""
        val path = Path.of(value).toRealPath(); requireApi(Files.isDirectory(path), "Project directory must exist")
        return path.toString()
    }
    private fun saveProvider(body: JsonObject, previous: JsonObject?): JsonObject {
        val type = body.s("type", previous?.s("type") ?: "compatible")
        requireApi(type in providerTypes, "Unsupported provider type")
        val name = body.s("name", previous?.s("name") ?: type)
        requireApi(name.isNotBlank(), "Provider name is required")
        val providerId = previous?.s("id") ?: id()
        val provider = obj("id" to str(providerId), "name" to str(name), "type" to str(type),
            "baseUrl" to str(validateBase(body.s("baseUrl", previous?.s("baseUrl") ?: defaultBase(type)))),
            "enabled" to bool(body.b("enabled", previous?.b("enabled", true) ?: true)),
            "models" to if (body.containsKey("models")) modelList(body.a("models")) else previous?.get("models") ?: JsonArray(emptyList()))
        store.updateKey(providerId, body); store.put("providers", provider); store.save()
        return store.sanitizeProvider(provider)
    }
    override fun close() { server.stop(0); automation.close(); upstream.close(); executor.shutdownNow(); store.save() }
}

fun main() {
    val token = System.getenv("RIKKA_DESKTOP_TOKEN") ?: error("RIKKA_DESKTOP_TOKEN is required")
    val service = DesktopService(Store(defaultDataDirectory()), token)
    Runtime.getRuntime().addShutdownHook(Thread { service.close() })
    service.start()
    println("RIKKA_READY {\"port\":${service.port}}")
}

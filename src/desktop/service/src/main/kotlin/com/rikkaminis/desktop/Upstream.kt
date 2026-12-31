package com.rikkaminis.desktop

import com.openminis.app.data.model.ThinkingLevel
import com.openminis.core.ProviderProtocol
import com.openminis.core.SseDecoder
import kotlinx.serialization.json.*
import java.net.URI
import java.net.URLEncoder
import java.net.http.*
import java.time.Duration
import java.io.InputStream
import java.util.concurrent.*

val providerTypes = setOf("anthropic", "openAI", "gemini", "openRouter", "xAI", "compatible")
fun defaultBase(type: String) = when (type) {
    "anthropic" -> "https://api.anthropic.com/v1"
    "gemini" -> "https://generativelanguage.googleapis.com/v1beta"
    "openRouter" -> "https://openrouter.ai/api/v1"
    "xAI" -> "https://api.x.ai/v1"
    else -> "https://api.openai.com/v1"
}
fun validateBase(value: String): String {
    val uri = try { URI(value) } catch (_: Exception) { throw ApiError(400, "Invalid provider URL") }
    requireApi(uri.scheme in setOf("http", "https") && uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null,
        "Provider URL must be HTTP(S), without credentials, query or fragment")
    requireApi(uri.scheme == "https" || uri.host in setOf("localhost", "127.0.0.1", "[::1]", "::1"), "HTTP is allowed only for loopback providers")
    return value.trimEnd('/')
}
fun modelList(input: JsonArray): JsonArray = JsonArray(input.map { item ->
    val m = if (item is JsonPrimitive) obj("id" to item) else item.jsonObject
    requireApi(m.s("id").isNotBlank(), "Model id is required")
    JsonObject(m.filterKeys { it in setOf("id", "name", "contextWindow", "inputModalities", "outputModalities") }).patch(obj("name" to str(m.s("name", m.s("displayName", m.s("id"))))))
})

class Upstream(private val store: Store): AutoCloseable {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build()
    private val pool = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private class Run(val runId: String, val messageId: String) {
        @Volatile var stopped = false
        @Volatile var stream: InputStream? = null
        @Volatile var worker: Thread? = null
        fun cancel() { stopped = true; worker?.interrupt(); runCatching { stream?.close() } }
    }
    private val runs = ConcurrentHashMap<String, Run>()
    private fun request(provider: JsonObject, suffix: String): HttpRequest.Builder {
        val key = store.key(provider.s("id"))
        val b = HttpRequest.newBuilder(URI(validateBase(provider.s("baseUrl")) + suffix)).timeout(Duration.ofSeconds(120)).header("Accept", "application/json")
        when (provider.s("type")) {
            "anthropic" -> b.header("x-api-key", key).header("anthropic-version", "2023-06-01")
            "gemini" -> b.header("x-goog-api-key", key)
            else -> if (key.isNotBlank()) b.header("Authorization", "Bearer $key")
        }
        return b
    }
    fun test(provider: JsonObject): JsonObject {
        requireApi(store.key(provider.s("id")).isNotBlank(), "Save a provider API key first")
        val start = System.nanoTime()
        val response = try { client.send(request(provider, "/models").GET().build(), HttpResponse.BodyHandlers.ofInputStream()) }
            catch (_: Exception) { throw ApiError(502, "Provider connection failed") }
        response.body().use { body ->
            requireApi(response.statusCode() in 200..299, "Provider models request failed (HTTP ${response.statusCode()})", 502)
            val bytes = body.readNBytes(2 * 1024 * 1024 + 1)
            requireApi(bytes.size <= 2 * 1024 * 1024, "Provider model list is too large", 502)
            val root = try { codec.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject }
                catch (_: Exception) { throw ApiError(502, "Invalid provider models response") }
            val source = (root["data"] ?: root["models"]) as? JsonArray ?: throw ApiError(502, "Provider did not return a model list")
            val models = JsonArray(source.map { item ->
                val m = item.jsonObject; val mid = m.s("id", m.s("name").removePrefix("models/"))
                requireApi(mid.isNotBlank(), "Invalid model entry", 502)
                obj("id" to str(mid), "name" to str(m.s("display_name", m.s("displayName", m.s("name", mid)))))
            })
            return obj("ok" to bool(true), "latencyMs" to num((System.nanoTime() - start) / 1_000_000), "models" to models)
        }
    }
    private fun select(modelId: String): Pair<JsonObject, String> {
        requireApi(modelId.isNotBlank(), "Select a model before sending")
        val providers = store.array("providers").filter { it.b("enabled", true) }
        val matches = providers.flatMap { p -> p.a("models").map { it.jsonObject.s("id") }.filter { m -> modelId == "${p.s("id")}:$m" || modelId == m }.map { p to it } }
        requireApi(matches.size == 1, if (matches.isEmpty()) "Selected model is unavailable" else "Model id is ambiguous; select provider:model", 400)
        val result = matches.single()
        requireApi(store.key(result.first.s("id")).isNotBlank(), "Save a provider API key first")
        return result
    }
    fun start(sessionId: String, body: JsonObject): JsonObject = synchronized(store) {
        val session = store.find("sessions", sessionId)
        requireApi(!session.b("running") && !runs.containsKey(sessionId), "Session already has an active run", 409)
        val content = body.s("content")
        requireApi(content.isNotBlank(), "Message content is required")
        val modelId = body.s("modelId", session.s("modelId", store.settings().s("defaultModelId")))
        val (provider, upstreamModel) = select(modelId)
        val thinking = ThinkingLevel.parseOrNull(body.s("thinkingLevel", store.settings().s("thinkingLevel", "HIGH")))
            ?: throw ApiError(400, "Invalid thinking level")
        val attachments = body.a("attachments").map { attachment ->
            val a = attachment.jsonObject
            requireApi(a.s("content").toByteArray().size <= 1024 * 1024, "Attachment limited to 1 MiB", 413)
            "\n\n--- Attachment: ${a.s("name")} ---\n${a.s("content")}"
        }.joinToString("")
        val run = Run(id(), id()); val timestamp = now()
        val user = obj("id" to str(id()), "role" to str("user"), "content" to str(content + attachments), "createdAt" to num(timestamp), "status" to str("complete"))
        val assistant = obj("id" to str(run.messageId), "role" to str("assistant"), "content" to str(""), "createdAt" to num(timestamp), "status" to str("streaming"))
        val history = session.a("messages").filter { it.jsonObject.s("status") == "complete" }.map { m ->
            val message = m.jsonObject; obj("role" to str(message.s("role")), "content" to str(message.s("content")))
        } + obj("role" to str("user"), "content" to str(content + attachments))
        store.put("sessions", session.patch(obj("modelId" to str(modelId), "running" to bool(true), "updatedAt" to num(timestamp), "messages" to JsonArray(session.a("messages") + user + assistant))))
        store.save(); runs[sessionId] = run
        val soul = store.settings().s("soul")
        pool.submit { execute(sessionId, run, provider, upstreamModel, modelId, JsonArray(history), soul, thinking) }
        obj("runId" to str(run.runId))
    }
    private fun execute(sessionId: String, run: Run, provider: JsonObject, model: String, modelId: String, history: JsonArray, soul: String, thinking: ThinkingLevel) {
        run.worker = Thread.currentThread()
        var status = "complete"; var error: String? = null; var inputTokens: Long? = null; var outputTokens: Long? = null
        val timeout = timer.schedule({ run.cancel() }, 5, TimeUnit.MINUTES)
        try {
            if (run.stopped) throw InterruptedException()
            val type = provider.s("type")
            val suffix = when (type) {
                "anthropic" -> "/messages"
                "gemini" -> "/models/${URLEncoder.encode(model, Charsets.UTF_8).replace("+", "%20")}:streamGenerateContent?alt=sse"
                else -> "/chat/completions"
            }
            val body = ProviderProtocol.request(type, model, history, soul, thinking)
            val response = client.send(request(provider, suffix).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofInputStream())
            run.stream = response.body()
            requireApi(response.statusCode() in 200..299, "Upstream request failed (HTTP ${response.statusCode()})", 502)
            var received = false
            val decoder = SseDecoder { event ->
                if (run.stopped || Thread.currentThread().isInterrupted) throw InterruptedException()
                val delta = ProviderProtocol.delta(type, event)
                inputTokens = delta.inputTokens ?: inputTokens; outputTokens = delta.outputTokens ?: outputTokens
                if (delta.text.isNotEmpty()) {
                    received = true
                    synchronized(store) {
                        val s = store.find("sessions", sessionId)
                        store.put("sessions", s.patch(obj("messages" to JsonArray(s.a("messages").map { m ->
                            val message = m.jsonObject
                            if (message.s("id") == run.messageId) {
                                requireApi(message.s("content").length + delta.text.length <= 4 * 1024 * 1024, "Response exceeds 4 MiB", 502)
                                message.patch(obj("content" to str(message.s("content") + delta.text)))
                            } else message
                        }))))
                    }
                }
            }
            response.body().bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) { val line = reader.readLine() ?: break; requireApi(line.length <= 2 * 1024 * 1024, "Upstream event too large", 502); decoder.line(line) }
                decoder.flush()
            }
            if (run.stopped) throw InterruptedException()
            requireApi(received, "Upstream returned no text response", 502)
        } catch (e: Exception) {
            status = if (run.stopped || e is InterruptedException) "stopped" else "error"
            error = when { status == "stopped" -> "Generation stopped or timed out"; e is ApiError -> e.message; else -> "Provider stream failed; check configuration and connection" }
        } finally {
            timeout.cancel(false); runCatching { run.stream?.close() }
            synchronized(store) {
                val s = runCatching { store.find("sessions", sessionId) }.getOrNull()
                if (s != null) {
                    store.put("sessions", s.patch(obj("running" to bool(false), "updatedAt" to num(now()), "messages" to JsonArray(s.a("messages").map { m ->
                        val message = m.jsonObject
                        if (message.s("id") == run.messageId) message.patch(obj("status" to str(status)).patch(if (error != null) obj("error" to str(error!!)) else obj())) else message
                    }))))
                    if (inputTokens != null || outputTokens != null) store.put("usage", obj("id" to str(id()), "sessionId" to str(sessionId), "modelId" to str(modelId), "inputTokens" to num(inputTokens ?: 0), "outputTokens" to num(outputTokens ?: 0), "createdAt" to num(now())))
                    store.save()
                }
                runs.remove(sessionId, run)
            }
        }
    }
    fun stop(sessionId: String): JsonObject { store.find("sessions", sessionId); runs[sessionId]?.cancel(); return ok() }
    override fun close() {
        runs.values.forEach { it.cancel() }; pool.shutdown()
        runCatching { pool.awaitTermination(3, TimeUnit.SECONDS) }
        pool.shutdownNow(); timer.shutdownNow()
    }
}

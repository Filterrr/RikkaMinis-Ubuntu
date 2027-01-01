package com.rikkaminis.desktop

import com.openminis.core.McpResourcePolicy
import com.openminis.core.ToolProtocol
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.net.*
import java.net.http.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.Flow

/** Opt-in resources only. Remote content is untrusted; a method allowlist is not a remote sandbox. */
class McpResources(private val store: Store) {
    @ConsistentCopyVisibility
    data class Binding internal constructor(val id: String, val name: String, val url: String, val revision: String,
                                           internal val configuration: JsonObject)

    private fun invalid(): Nothing = throw ApiError(400, "Invalid or unavailable MCP resource configuration")
    private fun failed(): Nothing = throw ApiError(502, "MCP resource request failed or returned invalid data")
    private fun text(value: JsonElement?): String = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()
    private fun validText(value: String, max: Int, nonblank: Boolean = false): String {
        if ((nonblank && value.isBlank()) || value.length > max) invalid()
        val bytes = try { Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(value)).remaining() }
        catch (_: Exception) { invalid() }
        if (bytes > max || value.any { it == '\u0000' }) invalid()
        return value
    }
    private fun endpoint(value: String): URI {
        validText(value, 4096, true)
        val uri = try { URI(value) } catch (_: Exception) { invalid() }
        if (!uri.isAbsolute || uri.isOpaque || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
            uri.host.isNullOrBlank() || uri.port !in -1..65535 || uri.port == 0 || value.any { it.isWhitespace() || it.code < 32 || it.code == 127 }) invalid()
        val host = uri.host.lowercase().removePrefix("[").removeSuffix("]")
        val loopback = host == "::1" || host == "0:0:0:0:0:0:0:1" ||
            (host.matches(Regex("127\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})")) &&
                host.split('.').all { it.toInt() <= 255 })
        if (uri.scheme != "https" && !(uri.scheme == "http" && loopback)) invalid()
        return uri
    }
    private fun canonical(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
        is JsonArray -> JsonArray(value.map(::canonical))
        else -> value
    }
    private fun eligible(row: JsonObject): Binding {
        // Unknown fields fail closed rather than accidentally admitting credentials or process options.
        if (row.keys.any { it !in setOf("id", "name", "url", "enabled", "transport", "command", "args", "createdAt", "updatedAt") }) invalid()
        val enabled = row["enabled"] as? JsonPrimitive
        if (enabled == null || enabled.isString || enabled.booleanOrNull != true || text(row["transport"]) != "streamable-http") invalid()
        row["command"]?.let { if (text(it).isNotBlank()) invalid() }
        row["args"]?.let {
            if (!(it is JsonArray && it.isEmpty()) && !(it is JsonPrimitive && it.isString && it.content.trim() == "[]")) invalid()
        }
        val id = validText(text(row["id"]), 128, true)
        val name = validText(text(row["name"]), 256, true)
        val url = text(row["url"])
        endpoint(url)
        val revision = MessageDigest.getInstance("SHA-256").digest(canonical(row).toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return Binding(id, name, url, revision, row)
    }
    private fun lookup(id: String): Binding {
        val rows = store.collection("mcp").filter { (it["id"] as? JsonPrimitive)?.content == id }
        if (rows.size != 1) invalid()
        return eligible(rows.single())
    }
    fun preview(body: JsonObject): JsonObject = synchronized(store) {
        if (body.keys != setOf("serverIds")) invalid()
        val ids = body["serverIds"] as? JsonArray ?: invalid()
        if (ids.size !in 1..4) invalid()
        val names = ids.map { validText(text(it), 128, true) }
        if (names.distinct().size != names.size) invalid()
        obj("servers" to JsonArray(names.map { name -> lookup(name).let {
            obj("id" to str(it.id), "name" to str(it.name), "url" to str(it.url), "revision" to str(it.revision))
        } }))
    }
    fun bind(value: JsonElement?): List<Binding> = synchronized(store) {
        if (value == null || value == JsonNull) return@synchronized emptyList()
        val refs = value as? JsonArray ?: invalid()
        if (refs.size > 4) invalid()
        val ids = mutableSetOf<String>()
        val bindings = refs.map { ref ->
            val o = ref as? JsonObject ?: invalid()
            if (o.keys != setOf("id", "revision")) invalid()
            val id = validText(text(o["id"]), 128, true)
            if (!ids.add(id)) invalid()
            val revision = text(o["revision"])
            if (!revision.matches(Regex("[0-9a-f]{64}"))) invalid()
            val binding = try { lookup(id) } catch (_: ApiError) { stale() }
            if (revision != binding.revision) stale()
            binding
        }
        bindings
    }
    private fun stale(): Nothing = throw ApiError(409, "MCP resource configuration changed; select the server again")
    fun verify(binding: Binding) = synchronized(store) {
        val current = try { lookup(binding.id) } catch (_: ApiError) { stale() }
        if (current.revision != binding.revision || current.configuration != binding.configuration || current.url != binding.url) stale()
    }

    fun execute(binding: Binding, call: ToolProtocol.Call,
                dispatch: (start: () -> CompletableFuture<HttpResponse<ByteArray>>) -> CompletableFuture<HttpResponse<ByteArray>>): JsonObject {
        val args = McpResourcePolicy.arguments(call.name, call.arguments)
        if (args.serverId != binding.id) invalid()
        verify(binding)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(15)).proxy(object : ProxySelector() {
                override fun select(uri: URI) = listOf(Proxy.NO_PROXY)
                override fun connectFailed(uri: URI, sa: SocketAddress, ioe: java.io.IOException) { }
            }).build()
        var session: String? = null
        var protocol = "2025-03-26"
        var active: CompletableFuture<HttpResponse<ByteArray>>? = null
        fun send(body: JsonObject, expectedId: JsonElement?): HttpResponse<ByteArray> {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val remaining = end - System.nanoTime()
            if (remaining <= 0) throw TimeoutException()
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_WIRE) failed()
            val builder = HttpRequest.newBuilder(endpoint(binding.url)).timeout(Duration.ofNanos(remaining))
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
            if (session != null) builder.header("Mcp-Session-Id", session!!)
            if (body.s("method") != "initialize") builder.header("MCP-Protocol-Version", protocol)
            val request = builder.build()
            var submitted: CompletableFuture<HttpResponse<ByteArray>>? = null
            val future = try { dispatch {
                verify(binding)
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (System.nanoTime() >= end) throw TimeoutException()
                val exposed = CompletableFuture<HttpResponse<ByteArray>>()
                val subscriber = java.util.concurrent.atomic.AtomicReference<BoundedBody?>()
                val network = client.sendAsync(request, HttpResponse.BodyHandler { info ->
                    BoundedBody(info, expectedId).also {
                        subscriber.set(it)
                        if (exposed.isCancelled) it.cancel()
                    }
                })
                exposed.whenComplete { _, _ ->
                    if (exposed.isCancelled) { subscriber.get()?.cancel(); network.cancel(true) }
                }
                network.whenComplete { response, error ->
                    if (error != null) exposed.completeExceptionally(error) else exposed.complete(response)
                }
                exposed.also { submitted = it }
            } } catch (e: Exception) { submitted?.cancel(true); throw e }
            active = future
            try { return future.get((end - System.nanoTime()).coerceAtLeast(1), TimeUnit.NANOSECONDS) }
            catch (e: Exception) { future.cancel(true); submitted?.cancel(true); throw e }
            finally { active = null }
        }
        try {
            val init = send(obj("jsonrpc" to str("2.0"), "id" to num(1), "method" to str("initialize"),
                "params" to obj("protocolVersion" to str(protocol), "capabilities" to obj(),
                    "clientInfo" to obj("name" to str("RikkaMinis"), "version" to str("1")))), num(1))
            val initialized = rpcBody(init, num(1))
            val negotiated = remoteString(initialized["protocolVersion"], 64)
            if (negotiated !in setOf("2025-03-26", "2025-06-18")) failed()
            val serverInfo = initialized["serverInfo"] as? JsonObject ?: failed()
            if (remoteString(serverInfo["name"], 4096).isBlank() || remoteString(serverInfo["version"], 256).isBlank()) failed()
            val capabilities = initialized["capabilities"] as? JsonObject ?: failed()
            if (capabilities["resources"] !is JsonObject) failed()
            // Per-call local session, never written to Store and never reused on a different endpoint.
            val sessions = init.headers().allValues("Mcp-Session-Id")
            if (sessions.size > 1) failed()
            session = sessions.singleOrNull()?.also {
                if (it.isEmpty() || it.length > 256 || it.any { c -> c.code !in 33..126 }) failed()
            }
            // The negotiated protocol is used after initialize.
            protocol = negotiated
            val ack = send(obj("jsonrpc" to str("2.0"), "method" to str("notifications/initialized")), null)
            if (ack.statusCode() !in setOf(200, 202, 204) || ack.body().isNotEmpty()) failed()
            val method = when (call.name) {
                McpResourcePolicy.LIST -> "resources/list"
                McpResourcePolicy.READ -> "resources/read"
                else -> invalid()
            }
            val params = if (method == "resources/read") obj("uri" to str(args.uri ?: invalid())) else obj()
            val response = send(obj("jsonrpc" to str("2.0"), "id" to num(2), "method" to str(method), "params" to params), num(2))
            val result = rpcBody(response, num(2))
            return if (method == "resources/list") resourceList(result) else resourceRead(result)
        } catch (e: InterruptedException) {
            active?.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (_: Exception) {
            active?.cancel(true)
            failed()
        }
    }
    private fun remoteString(value: JsonElement?, limit: Int): String {
        val v = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: failed()
        return try { validText(v, limit) } catch (_: Exception) { failed() }
    }
    private fun resourceUri(value: JsonElement?): String {
        val uri = remoteString(value, 4096)
        try { McpResourcePolicy.arguments(McpResourcePolicy.READ, obj("serverId" to str("validation"), "uri" to str(uri))) }
        catch (_: Exception) { failed() }
        return uri
    }
    private fun optionalStrings(source: JsonObject, target: MutableMap<String, JsonElement>, keys: Set<String>) {
        for (key in keys) source[key]?.let { target[key] = str(remoteString(it, 65536)) }
    }
    private fun resourceList(result: JsonObject): JsonObject {
        val resources = result["resources"] as? JsonArray ?: failed()
        if (resources.size > 100) failed()
        val out = resources.map { value ->
            val r = value as? JsonObject ?: failed()
            val fields = linkedMapOf<String, JsonElement>("uri" to str(resourceUri(r["uri"])), "name" to str(remoteString(r["name"], 4096)))
            if (fields["name"]!!.jsonPrimitive.content.isBlank()) failed()
            optionalStrings(r, fields, setOf("title", "description", "mimeType"))
            JsonObject(fields)
        }
        val fields = linkedMapOf<String, JsonElement>("resources" to JsonArray(out))
        result["nextCursor"]?.let { fields["nextCursor"] = str(remoteString(it, 4096)) }
        return JsonObject(fields)
    }
    private fun resourceRead(result: JsonObject): JsonObject {
        val contents = result["contents"] as? JsonArray ?: failed()
        if (contents.isEmpty()) failed()
        var total = 0
        return obj("contents" to JsonArray(contents.map { value ->
            val c = value as? JsonObject ?: failed()
            if ("blob" in c || c.keys.any { it !in setOf("uri", "mimeType", "text", "_meta") }) failed()
            val text = remoteString(c["text"], 65536)
            if (text.any { (it.code < 32 && it !in "\t\n\r") || it.code == 127 }) failed()
            total += text.toByteArray(Charsets.UTF_8).size
            if (total > 65536) failed()
            val fields = linkedMapOf<String, JsonElement>("uri" to str(resourceUri(c["uri"])), "text" to str(text))
            c["mimeType"]?.let {
                val mime = remoteString(it, 256)
                val base = mime.substringBefore(';').trim().lowercase()
                if (!base.startsWith("text/") && base !in setOf("application/json", "application/xml", "application/javascript", "application/yaml", "application/toml") &&
                    !base.endsWith("+json") && !base.endsWith("+xml")) failed()
                fields["mimeType"] = str(mime)
            }
            JsonObject(fields)
        }))
    }
    private fun rpcBody(response: HttpResponse<ByteArray>, id: JsonElement): JsonObject {
        if (response.statusCode() != 200) failed()
        return rpc(parse(response.body()), id)
    }
    private fun rpc(value: JsonObject, id: JsonElement): JsonObject {
        if (value.keys != setOf("jsonrpc", "id", "result") || value["jsonrpc"] != str("2.0") || value["id"] != id) failed()
        return value["result"] as? JsonObject ?: failed()
    }
    private fun parse(bytes: ByteArray): JsonObject {
        val text = try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString() }
        catch (_: Exception) { failed() }
        try {
            StrictJson(text).validate()
            return Json.parseToJsonElement(text) as? JsonObject ?: failed()
        } catch (_: Exception) { failed() }
    }

    /** Requests one buffer at a time; never delegates to the unbounded ofByteArray subscriber. */
    private inner class BoundedBody(info: HttpResponse.ResponseInfo, private val expected: JsonElement?): HttpResponse.BodySubscriber<ByteArray> {
        private val result = CompletableFuture<ByteArray>()
        @Volatile private var subscription: Flow.Subscription? = null
        private val output = ByteArrayOutputStream()
        private val line = ByteArrayOutputStream()
        private val event = StringBuilder()
        private var count = 0
        private var previousCR = false
        private val notification = expected == null
        private val type = info.headers().firstValue("Content-Type").orElse("").substringBefore(';').trim().lowercase()
        private val sse = type == "text/event-stream"
        private val bad = info.statusCode() !in (if (notification) setOf(200, 202, 204) else setOf(200)) ||
            (!notification && type !in setOf("application/json", "text/event-stream")) ||
            info.headers().firstValueAsLong("Content-Length").orElse(0) > MAX_WIRE ||
            info.headers().allValues("Content-Encoding").any { !it.equals("identity", true) }
        override fun getBody(): CompletionStage<ByteArray> = result
        override fun onSubscribe(s: Flow.Subscription) {
            subscription = s
            result.whenComplete { _, _ -> if (result.isCancelled) s.cancel() }
            if (bad || result.isDone) { s.cancel(); if (bad) abort() } else s.request(1)
        }
        fun cancel() { result.cancel(true); subscription?.cancel() }
        private fun abort() { subscription?.cancel(); result.completeExceptionally(ApiError(502, "Invalid MCP response")) }
        override fun onNext(items: List<ByteBuffer>) {
            if (result.isDone) return
            try {
                var completed: ByteArray? = null
                for (buffer in items) {
                    if (buffer.remaining() > MAX_WIRE - count) { abort(); return }
                    count += buffer.remaining()
                    while (buffer.hasRemaining()) {
                        val b = buffer.get().toInt() and 255
                        if (sse && !notification) {
                            if (b == 13 || b == 10) {
                                if (!(b == 10 && previousCR)) {
                                    val found = consumeLine()
                                    if (found != null) {
                                        if (completed != null) { abort(); return }
                                        completed = found
                                    }
                                }
                                previousCR = b == 13
                            } else { previousCR = false; line.write(b) }
                        } else output.write(b)
                    }
                }
                if (completed != null) { subscription?.cancel(); result.complete(completed); return }
                subscription?.request(1)
            } catch (_: Exception) { abort() }
        }
        private fun consumeLine(): ByteArray? {
            val bytes = line.toByteArray(); line.reset()
            val value = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            if (value.isEmpty()) {
                if (event.isEmpty()) return null
                val data = event.toString().removeSuffix("\n").toByteArray(Charsets.UTF_8); event.setLength(0)
                rpc(parse(data), expected ?: failed())
                return data
            }
            if (value.startsWith(':')) return null
            val field = value.substringBefore(':')
            val data = value.substringAfter(':', "").removePrefix(" ")
            when (field) {
                "data" -> event.append(data).append('\n')
                "event" -> if (data !in setOf("", "message")) failed()
                "id", "retry" -> Unit
                else -> failed()
            }
            return null
        }
        override fun onError(t: Throwable) { result.completeExceptionally(ApiError(502, "MCP response interrupted")) }
        override fun onComplete() {
            if (result.isDone) return
            if (sse && !notification) abort() else result.complete(output.toByteArray())
        }
    }

    /** Validate duplicate members and Unicode escapes before kotlinx Json can collapse object keys. */
    private class StrictJson(private val input: String) {
        private var p = 0
        private fun bad(): Nothing = throw IllegalArgumentException("Invalid JSON")
        private fun ws() { while (p < input.length && input[p] in " \t\n\r") p++ }
        fun validate() { value(0); ws(); if (p != input.length) bad() }
        private fun take(c: Char): Boolean { ws(); if (p < input.length && input[p] == c) { p++; return true }; return false }
        private fun string(): String {
            ws(); val start = p
            if (p >= input.length || input[p++] != '"') bad()
            while (p < input.length) {
                val c = input[p++]
                if (c == '"') {
                    val s = Json.parseToJsonElement(input.substring(start, p)).jsonPrimitive.content
                    Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(s))
                    return s
                }
                if (c.code < 32) bad()
                if (c == '\\') {
                    if (p >= input.length) bad()
                    when (input[p++]) {
                        '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                        'u' -> { repeat(4) { if (p >= input.length || input[p++].digitToIntOrNull(16) == null) bad() } }
                        else -> bad()
                    }
                }
            }
            bad()
        }
        private fun value(depth: Int) {
            ws(); if (depth > 32 || p >= input.length) bad()
            when (input[p]) {
                '{' -> {
                    p++; val keys = HashSet<String>(); if (take('}')) return
                    do { if (!keys.add(string()) || !take(':')) bad(); value(depth + 1) } while (take(','))
                    if (!take('}')) bad()
                }
                '[' -> { p++; if (take(']')) return; do { value(depth + 1) } while (take(',')); if (!take(']')) bad() }
                '"' -> string()
                else -> {
                    val start = p
                    while (p < input.length && input[p] !in " \t\r\n,]}:") p++
                    val literal = input.substring(start, p)
                    if (literal !in setOf("true", "false", "null") && !literal.matches(Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?"))) bad()
                }
            }
        }
    }
    companion object {
        private const val MAX_WIRE = 256 * 1024
    }
}

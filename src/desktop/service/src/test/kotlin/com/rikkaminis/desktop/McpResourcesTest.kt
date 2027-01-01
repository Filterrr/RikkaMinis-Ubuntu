package com.rikkaminis.desktop

import com.openminis.core.McpResourcePolicy
import com.openminis.core.ToolProtocol
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.net.*
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*

/** Real mock loopback HTTP only; no saved user configuration, remote services or credentials. */
class McpResourcesTest {
    companion object {
        private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)).hostAddress
        private val privateHost = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1)).hostAddress
        private val invalidHost = "127.0.0.999"
    }
    private class Mock(private val handler: (HttpExchange, JsonObject, Int) -> Unit) : AutoCloseable {
        val requests = CopyOnWriteArrayList<JsonObject>()
        val headers = CopyOnWriteArrayList<Map<String, List<String>>>()
        private val workers = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("${loopback}", 0), 8)
        val url get() = "http://${loopback}:${server.address.port}/mcp"
        init {
            server.executor = workers
            server.createContext("/") { x ->
                try {
                    val body = Json.parseToJsonElement(x.requestBody.readAllBytes().toString(Charsets.UTF_8)).jsonObject
                    requests += body
                    headers += x.requestHeaders.entries.associate { it.key.lowercase() to it.value.toList() }
                    handler(x, body, requests.size)
                } catch (_: java.io.IOException) { // Expected when a bounded/cancelled client closes the socket.
                } finally { x.close() }
            }
            server.start()
        }
        override fun close() { server.stop(0); workers.shutdownNow(); workers.awaitTermination(3, TimeUnit.SECONDS) }
    }
    private fun fixture(block: (Store, McpResources) -> Unit) {
        val home = Files.createTempDirectory("mcp-resources-test-")
        try { val store = Store(home); block(store, McpResources(store)) }
        finally { Files.walk(home).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
    }
    private fun row(url: String) = obj("id" to str("selected"), "name" to str("Mock resource server"), "url" to str(url),
        "transport" to str("streamable-http"), "enabled" to bool(true), "command" to str(""), "args" to str("[]"))
    private fun binding(store: Store, mcp: McpResources, url: String): McpResources.Binding {
        store.collectionPut("mcp", row(url))
        val preview = mcp.preview(obj("serverIds" to JsonArray(listOf(str("selected"))))).a("servers").single().jsonObject
        assertEquals(setOf("id", "name", "url", "revision"), preview.keys)
        return mcp.bind(JsonArray(listOf(obj("id" to preview["id"]!!, "revision" to preview["revision"]!!)))).single()
    }
    private fun call(read: Boolean = false) = ToolProtocol.Call("call", if (read) McpResourcePolicy.READ else McpResourcePolicy.LIST,
        if (read) obj("serverId" to str("selected"), "uri" to str("test:///document")) else obj("serverId" to str("selected")))
    private fun execute(mcp: McpResources, b: McpResources.Binding, read: Boolean = false): JsonObject =
        mcp.execute(b, call(read)) { start -> start() }
    private fun reply(x: HttpExchange, body: String, status: Int = 200, type: String = "application/json") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        x.responseHeaders.set("Content-Type", type)
        x.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) x.responseBody.write(bytes)
    }
    private fun rpc(body: JsonObject, result: JsonObject) = obj("jsonrpc" to str("2.0"), "id" to body["id"]!!, "result" to result).toString()
    private fun initResult(version: String = "2025-03-26") = obj("protocolVersion" to str(version),
        "capabilities" to obj("resources" to obj()), "serverInfo" to obj("name" to str("mock"), "version" to str("1")))
    private fun listing(count: Int = 1) = obj("resources" to JsonArray((0 until count).map {
        obj("uri" to str("test:///document$it"), "name" to str("Document $it"), "title" to str("Remote text"), "mimeType" to str("text/plain"))
    }), "nextCursor" to str("page-two-not-fetched"))
    private fun reading(text: String = "remote text", extra: JsonObject = obj()) = obj("contents" to JsonArray(listOf(
        obj("uri" to str("test:///document"), "text" to str(text), "mimeType" to str("text/plain")).patch(extra))))
    private fun handshake(x: HttpExchange, body: JsonObject, ack: Int = 202, version: String = "2025-03-26"): Boolean {
        when (body.s("method")) {
            "initialize" -> { x.responseHeaders.set("Mcp-Session-Id", "local-session"); reply(x, rpc(body, initResult(version))); return true }
            "notifications/initialized" -> { reply(x, "", ack); return true }
        }
        return false
    }
    private fun await(message: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < end) { if (condition()) return; Thread.sleep(10) }
        fail(message)
    }

    @Test fun previewAndBindNeverConnectAndRevisionFailsClosed() = fixture { store, mcp ->
        Mock { _, _, _ -> fail("Preview must not contact the endpoint") }.use { server ->
            val b = binding(store, mcp, server.url)
            assertEquals(64, b.revision.length)
            assertTrue(server.requests.isEmpty())
            assertTrue(mcp.bind(null).isEmpty()); assertTrue(mcp.bind(JsonNull).isEmpty())
            mcp.verify(b)
            val reversed = JsonObject(row(server.url).entries.reversed().associate { it.toPair() })
            store.collectionPut("mcp", reversed)
            mcp.verify(b) // Canonical order does not change revision.
            store.collectionPut("mcp", reversed.patch(obj("name" to str("Changed"))))
            assertEquals(409, assertFailsWith<ApiError> { mcp.verify(b) }.status)
            val refs = JsonArray(listOf(obj("id" to str(b.id), "revision" to str(b.revision))))
            assertEquals(409, assertFailsWith<ApiError> { mcp.bind(refs) }.status)
            assertFailsWith<ApiError> { execute(mcp, b) }
            store.collectionDelete("mcp", "selected")
            assertEquals(409, assertFailsWith<ApiError> { mcp.verify(b) }.status)
            assertEquals(409, assertFailsWith<ApiError> { mcp.bind(refs) }.status)
            assertTrue(server.requests.isEmpty())
        }
    }
    @Test fun exactConfigurationShapesAndOptInAreRequired() = fixture { store, mcp ->
        val base = row("http://${loopback}:1/mcp")
        fun rejected(change: JsonObject) {
            store.collectionPut("mcp", base.patch(change))
            assertFailsWith<ApiError> { mcp.preview(obj("serverIds" to JsonArray(listOf(str("selected"))))) }
        }
        listOf(obj("enabled" to str("true")), obj("enabled" to bool(false)), obj("command" to str("run-server")),
            obj("args" to JsonArray(listOf(str("--start")))), obj("args" to str("[\"--start\"]")),
            obj("transport" to str("stdio")), obj("transport" to str("sse")), obj("headers" to obj()),
            obj("env" to obj()), obj("authorization" to str("")), obj("auth" to JsonNull)).forEach(::rejected)
        store.collectionPut("mcp", base.patch(obj("args" to JsonArray(emptyList()))))
        mcp.preview(obj("serverIds" to JsonArray(listOf(str("selected")))))
        assertFailsWith<ApiError> { mcp.preview(obj()) }
        assertFailsWith<ApiError> { mcp.preview(obj("serverIds" to JsonArray(emptyList()))) }
        assertFailsWith<ApiError> { mcp.preview(obj("serverIds" to JsonArray(listOf(str("selected"), str("selected"))))) }
        assertFailsWith<ApiError> { mcp.preview(obj("serverIds" to JsonArray(listOf(str("selected"))), "extra" to bool(true))) }
        assertFailsWith<ApiError> { mcp.bind(JsonArray(listOf(obj("id" to str("selected"), "revision" to str("stale"))))) }
        assertFailsWith<ApiError> { mcp.bind(obj()) }
    }
    @Test fun endpointsRejectUnsafeSchemesNamesAndComponents() = fixture { store, mcp ->
        val invalid = listOf("http://localhost:1/", "http://example.com/", "http://${privateHost}/", "http://127.1/", "http://2130706433/",
            "http://${loopback}:1/?secret=x", "http://user@${loopback}/", "http://${loopback}/#fragment", "file:///etc/passwd", "ftp://${loopback}/",
            "https://example.com:0/", "https://example.com:65536/", "https://example.com/?query", "https://example.com/#blocked", "http://${invalidHost}/")
        for (url in invalid) {
            store.collectionPut("mcp", row(url))
            assertFailsWith<ApiError>(url) { mcp.preview(obj("serverIds" to JsonArray(listOf(str("selected"))))) }
        }
        for (url in listOf("https://example.com/mcp", "https://${privateHost}/mcp", "http://${loopback}:1/", "http://[::1]:1/")) {
            binding(store, mcp, url) // Configuration validation only; no network.
        }
    }
    @Test fun listInitializesEachCallAndSendsOnlyThreeAllowlistedMethods() = fixture { store, mcp ->
        for (ack in listOf(200, 202, 204)) for (version in listOf("2025-03-26", "2025-06-18")) {
            Mock { x, body, _ -> if (!handshake(x, body, ack, version)) reply(x, rpc(body, listing())) }.use { server ->
                val b = binding(store, mcp, server.url)
                repeat(2) { assertEquals("page-two-not-fetched", execute(mcp, b).s("nextCursor")) }
                assertEquals(listOf("initialize", "notifications/initialized", "resources/list", "initialize", "notifications/initialized", "resources/list"), server.requests.map { it.s("method") })
                assertTrue(server.requests.filter { it.s("method") == "resources/list" }.all { it["params"] == obj() })
                for (i in server.headers.indices) {
                    val headers = server.headers[i]
                    if (i % 3 == 0) assertNull(headers["mcp-session-id"])
                    else { assertEquals(listOf("local-session"), headers["mcp-session-id"]); assertEquals(listOf(version), headers["mcp-protocol-version"]) }
                    assertNull(headers["authorization"]); assertNull(headers["cookie"])
                }
                assertFalse(store.state.toString().contains("local-session"))
            }
        }
    }
    @Test fun readsCustomUriAsDataAndNeverFetchesIt() = fixture { store, mcp ->
        Mock { x, body, _ -> if (!handshake(x, body)) reply(x, rpc(body, reading("你好\nremote text"))) }.use { server ->
            val b = binding(store, mcp, server.url)
            val result = execute(mcp, b, true)
            assertEquals("你好\nremote text", result.a("contents").single().jsonObject.s("text"))
            assertEquals("test:///document", server.requests.last()["params"]!!.jsonObject.s("uri"))
            assertEquals(3, server.requests.size)
        }
    }
    @Test fun unknownMethodOrServerNeverSubmitsHttp() = fixture { store, mcp ->
        Mock { _, _, _ -> fail("Rejected tool must not connect") }.use { server ->
            val b = binding(store, mcp, server.url)
            for (c in listOf(ToolProtocol.Call("x", "tools/call", obj("serverId" to str("selected"))),
                ToolProtocol.Call("x", McpResourcePolicy.LIST, obj("serverId" to str("other"))),
                ToolProtocol.Call("x", McpResourcePolicy.LIST, obj("serverId" to str("selected"), "uri" to str("test:///x"))))) {
                assertFailsWith<Exception> { mcp.execute(b, c) { it() } }
            }
            assertTrue(server.requests.isEmpty())
        }
    }
    @Test fun redirectsAreNeverFollowed() = fixture { store, mcp ->
        Mock { _, _, _ -> fail("Redirect target was fetched") }.use { destination ->
            for (status in listOf(301, 302, 303, 307, 308)) {
                Mock { x, _, _ -> x.responseHeaders.set("Location", destination.url); reply(x, "", status) }.use { server ->
                    val b = binding(store, mcp, server.url)
                    assertFailsWith<ApiError> { execute(mcp, b) }
                    assertEquals(1, server.requests.size)
                }
            }
            assertTrue(destination.requests.isEmpty())
        }
    }
    @Test fun strictJsonRpcRejectsErrorsWrongIdsBatchesAndDuplicateKeys() = fixture { store, mcp ->
        val badResponses = listOf(
            "{\"jsonrpc\":\"1.0\",\"id\":2,\"result\":{\"resources\":[]}}",
            "{\"jsonrpc\":\"2.0\",\"id\":\"2\",\"result\":{\"resources\":[]}}",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"resources\":[]}}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"error\":{\"message\":\"REMOTE-SECRET\"}}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{},\"error\":{}}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"id\":2,\"result\":{\"resources\":[]}}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"\\u0069d\":2,\"result\":{\"resources\":[]}}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"roots/list\",\"params\":{}}",
            "[{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"resources\":[]}}]",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":null}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"resources\":[],\"nextCursor\":\"\\ud800\"}}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"resources\":[],\"resources\":[]}}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"resources\":[]}} trailing")
        for (bad in badResponses) Mock { x, body, _ -> if (!handshake(x, body)) reply(x, bad) }.use { server ->
            val b = binding(store, mcp, server.url)
            val failure = assertFailsWith<ApiError>(bad) { execute(mcp, b) }
            assertFalse(failure.message.contains("REMOTE-SECRET"))
            assertEquals(3, server.requests.size)
        }
    }
    @Test fun invalidInitializeAndNotificationStopBeforeResourceRequest() = fixture { store, mcp ->
        Mock { x, body, _ -> reply(x, rpc(body, initResult("unknown-version"))) }.use { server ->
            assertFailsWith<ApiError> { execute(mcp, binding(store, mcp, server.url)) }
            assertEquals(1, server.requests.size)
        }
        Mock { x, body, _ ->
            if (body.s("method") == "initialize") reply(x, rpc(body, initResult())) else reply(x, "{\"unexpected\":true}")
        }.use { server ->
            assertFailsWith<ApiError> { execute(mcp, binding(store, mcp, server.url)) }
            assertEquals(2, server.requests.size)
        }
    }
    @Test fun readRejectsBinaryBlobInvalidTextAndUtf8Overflow() = fixture { store, mcp ->
        val bad = listOf(reading("", obj("blob" to str("YmluYXJ5"))), reading("binary", obj("mimeType" to str("application/octet-stream"))),
            reading("x".repeat(65537)), reading("汉".repeat(21846)),
            obj("contents" to JsonArray(listOf(obj("uri" to str("test:///x"), "text" to num(42))))),
            obj("contents" to JsonArray(List(2) { obj("uri" to str("test:///x"), "text" to str("x".repeat(32769))) })))
        for (result in bad) Mock { x, body, _ -> if (!handshake(x, body)) reply(x, rpc(body, result)) }.use { server ->
            assertFailsWith<ApiError> { execute(mcp, binding(store, mcp, server.url), true) }
        }
        Mock { x, body, _ -> if (!handshake(x, body)) reply(x, rpc(body, reading("x".repeat(65536)))) }.use { server ->
            assertEquals(65536, execute(mcp, binding(store, mcp, server.url), true).a("contents").single().jsonObject.s("text").length)
        }
    }
    @Test fun listRejectsOverHundredAndNeverFollowsCursor() = fixture { store, mcp ->
        for (size in listOf(100, 101)) Mock { x, body, _ -> if (!handshake(x, body)) reply(x, rpc(body, listing(size))) }.use { server ->
            val b = binding(store, mcp, server.url)
            if (size == 100) assertEquals(100, execute(mcp, b).a("resources").size)
            else assertFailsWith<ApiError> { execute(mcp, b) }
            assertEquals(3, server.requests.size)
        }
    }
    @Test fun boundedBodiesRejectOversizedKnownAndChunkedResponses() = fixture { store, mcp ->
        for (chunked in listOf(false, true)) Mock { x, body, _ ->
            if (!handshake(x, body)) {
                val data = rpc(body, obj("resources" to JsonArray(emptyList()), "padding" to str("x".repeat(262144)))).toByteArray()
                x.responseHeaders.set("Content-Type", "application/json")
                x.sendResponseHeaders(200, if (chunked) 0 else data.size.toLong())
                x.responseBody.write(data)
            }
        }.use { server -> assertFailsWith<ApiError> { execute(mcp, binding(store, mcp, server.url)) } }
    }
    @Test fun malformedWireUtf8AndContentTypeAreRejected() = fixture { store, mcp ->
        for (type in listOf("application/json", "text/html")) Mock { x, body, _ ->
            if (!handshake(x, body)) {
                x.responseHeaders.set("Content-Type", type)
                val bytes = "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"resources\":[],\"nextCursor\":\"".toByteArray() + byteArrayOf(0xc3.toByte(), 0x28) + "\"}}".toByteArray()
                x.sendResponseHeaders(200, bytes.size.toLong()); x.responseBody.write(bytes)
            }
        }.use { server -> assertFailsWith<ApiError> { execute(mcp, binding(store, mcp, server.url)) } }
    }
    @Test fun sseMatchingFrameCompletesWithoutWaitingForPermanentStreamEof() = fixture { store, mcp ->
        val hold = CountDownLatch(1)
        Mock { x, body, _ ->
            when (body.s("method")) {
                "initialize", "resources/list" -> {
                    val result = if (body.s("method") == "initialize") initResult() else listing()
                    x.responseHeaders.set("Content-Type", "text/event-stream; charset=utf-8")
                    x.sendResponseHeaders(200, 0)
                    val frame = ": heartbeat\r\nevent: message\r\ndata: ${rpc(body, result)}\r\n\r\n"
                    // Deliberately split UTF-8 and CRLF across writes.
                    for (byte in frame.toByteArray()) { x.responseBody.write(byte.toInt()); x.responseBody.flush() }
                    hold.await(5, TimeUnit.SECONDS)
                }
                else -> reply(x, "", 204)
            }
        }.use { server ->
            try {
                val b = binding(store, mcp, server.url)
                val start = System.nanoTime()
                assertEquals(1, execute(mcp, b).a("resources").size)
                assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3), "SSE waited for EOF")
            } finally { hold.countDown() }
        }
    }
    @Test fun sseRejectsWrongIdServerRequestDuplicateFramesAndOversize() = fixture { store, mcp ->
        val response = obj("jsonrpc" to str("2.0"), "id" to num(2), "result" to listing()).toString()
        val frames = listOf("data: {\"jsonrpc\":\"2.0\",\"id\":99,\"result\":{}}\n\n",
            "data: {\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"roots/list\"}\n\n",
            "data: $response\n\ndata: $response\n\n", "data: ${"x".repeat(262145)}\n\n", "data: $response")
        for (frame in frames) Mock { x, body, _ -> if (!handshake(x, body)) reply(x, frame, type = "text/event-stream") }.use { server ->
            assertFailsWith<ApiError> { execute(mcp, binding(store, mcp, server.url)) }
        }
    }
    @Test fun everyHttpSubmissionUsesDispatchAndRechecksRevision() = fixture { store, mcp ->
        Mock { x, body, _ -> if (!handshake(x, body)) reply(x, rpc(body, listing())) }.use { server ->
            val b = binding(store, mcp, server.url)
            val admitted = AtomicInteger()
            assertFailsWith<ApiError> {
                mcp.execute(b, call()) { start ->
                    synchronized(store) {
                        if (admitted.incrementAndGet() == 3) store.collectionPut("mcp", row(server.url).patch(obj("enabled" to bool(false))))
                        start()
                    }
                }
            }
            assertEquals(3, admitted.get()); assertEquals(2, server.requests.size)
        }
    }
    @Test fun dispatchWaitsOutsideStoreLockAndCancellationStopsActiveHttp() = fixture { store, mcp ->
        val entered = CountDownLatch(1); val hold = CountDownLatch(1)
        Mock { x, body, _ ->
            if (!handshake(x, body)) {
                x.responseHeaders.set("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, 0)
                x.responseBody.write(": waiting\n\n".toByteArray()); x.responseBody.flush()
                entered.countDown(); hold.await(5, TimeUnit.SECONDS)
            }
        }.use { server ->
            val b = binding(store, mcp, server.url)
            val active = AtomicReference<CompletableFuture<HttpResponse<ByteArray>>>()
            val result = CompletableFuture<JsonObject>()
            val worker = Thread {
                try { result.complete(mcp.execute(b, call()) { start -> synchronized(store) { start().also { active.set(it) } } }) }
                catch (e: Exception) { result.completeExceptionally(e) }
            }
            try {
                worker.start(); assertTrue(entered.await(5, TimeUnit.SECONDS))
                // This lock must be available while the network is waiting indefinitely.
                synchronized(store) { active.get().cancel(true) }
                assertFailsWith<ExecutionException> { result.get(3, TimeUnit.SECONDS) }
                assertTrue(active.get().isCancelled)
                assertEquals(3, server.requests.size)
            } finally { hold.countDown(); worker.interrupt(); worker.join(3000) }
        }
    }
    @Test fun interruptionCancelsInFlightRequestAndPreservesInterrupt() = fixture { store, mcp ->
        val entered = CountDownLatch(1); val hold = CountDownLatch(1)
        Mock { x, body, _ ->
            if (!handshake(x, body)) {
                x.responseHeaders.set("Content-Type", "application/json"); x.sendResponseHeaders(200, 0)
                x.responseBody.write("{".toByteArray()); x.responseBody.flush()
                entered.countDown(); hold.await(5, TimeUnit.SECONDS)
            }
        }.use { server ->
            val b = binding(store, mcp, server.url)
            val active = AtomicReference<CompletableFuture<HttpResponse<ByteArray>>>()
            val interrupted = CompletableFuture<Boolean>()
            val worker = Thread {
                try { mcp.execute(b, call()) { start -> start().also { active.set(it) } }; interrupted.complete(false) }
                catch (_: InterruptedException) { interrupted.complete(Thread.currentThread().isInterrupted) }
                catch (_: Exception) { interrupted.complete(false) }
            }
            try {
                worker.start(); assertTrue(entered.await(5, TimeUnit.SECONDS)); worker.interrupt()
                assertTrue(interrupted.get(3, TimeUnit.SECONDS)); assertTrue(active.get().isCancelled)
                assertEquals(3, server.requests.size)
            } finally { hold.countDown(); worker.interrupt(); worker.join(3000) }
        }
    }
    @Test fun totalDeadlineCoversInitializeAndLaterRequestsWithoutPerHopReset() = fixture { store, mcp ->
        val hold = CountDownLatch(1)
        val active = AtomicReference<CompletableFuture<HttpResponse<ByteArray>>>()
        Mock { x, body, _ ->
            when (body.s("method")) {
                "initialize" -> { Thread.sleep(2500); reply(x, rpc(body, initResult())) }
                "notifications/initialized" -> reply(x, "", 202)
                else -> {
                    x.responseHeaders.set("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, 0)
                    x.responseBody.write(": wait\n\n".toByteArray()); x.responseBody.flush()
                    hold.await(25, TimeUnit.SECONDS)
                }
            }
        }.use { server ->
            try {
                val b = binding(store, mcp, server.url)
                val start = System.nanoTime()
                assertFailsWith<ApiError> { mcp.execute(b, call()) { send -> send().also { active.set(it) } } }
                val elapsed = System.nanoTime() - start
                assertTrue(elapsed >= TimeUnit.SECONDS.toNanos(14), "Deadline failed prematurely")
                assertTrue(elapsed < TimeUnit.MILLISECONDS.toNanos(17000), "Per-hop timeout extended the total deadline")
                assertTrue(active.get().isCancelled || active.get().isCompletedExceptionally)
                assertEquals(3, server.requests.size)
            } finally { hold.countDown() }
        }
    }
    @Test fun initializeRequiresResourcesCapabilityAndStructuredServerInfo() = fixture { store, mcp ->
        val bad = listOf(
            obj("protocolVersion" to str("2025-03-26")),
            initResult().patch(obj("serverInfo" to str("server"))),
            initResult().patch(obj("serverInfo" to obj("name" to str("server")))),
            initResult().patch(obj("serverInfo" to obj("name" to num(1), "version" to str("1")))),
            initResult().patch(obj("serverInfo" to obj("name" to str(" "), "version" to str("1")))),
            initResult().patch(obj("capabilities" to JsonArray(emptyList()))),
            initResult().patch(obj("capabilities" to obj())),
            initResult().patch(obj("capabilities" to obj("resources" to bool(true)))))
        for (result in bad) Mock { x, body, _ -> reply(x, rpc(body, result)) }.use { server ->
            assertFailsWith<ApiError> { execute(mcp, binding(store, mcp, server.url)) }
            assertEquals(1, server.requests.size)
        }
    }
    @Test fun binaryControlCharactersAndEmptyReadAreRejectedButTextWhitespaceIsAllowed() = fixture { store, mcp ->
        val bad = listOf(obj("contents" to JsonArray(emptyList()))) +
            (0..31).filter { it !in listOf(9, 10, 13) }.map { reading("bad${it.toChar()}text") } + reading("bad${127.toChar()}text")
        for (result in bad) Mock { x, body, _ -> if (!handshake(x, body)) reply(x, rpc(body, result)) }.use { server ->
            assertFailsWith<ApiError> { execute(mcp, binding(store, mcp, server.url), true) }
        }
        Mock { x, body, _ -> if (!handshake(x, body)) reply(x, rpc(body, reading("\t\n\rtext"))) }.use { server ->
            assertEquals("\t\n\rtext", execute(mcp, binding(store, mcp, server.url), true).a("contents").single().jsonObject.s("text"))
        }
        Mock { x, body, _ -> if (!handshake(x, body)) reply(x, rpc(body,
            obj("resources" to JsonArray(listOf(obj("uri" to str("test:///x"), "name" to str("  "))))))) }.use { server ->
            assertFailsWith<ApiError> { execute(mcp, binding(store, mcp, server.url)) }
        }
    }
    @Test fun stopAdmissionPreventsLaterHttpSubmissionsWithoutDeleteCleanup() = fixture { store, mcp ->
        Mock { x, body, _ -> if (!handshake(x, body)) reply(x, rpc(body, listing())) }.use { server ->
            val b = binding(store, mcp, server.url)
            var dispatches = 0
            assertFailsWith<InterruptedException> {
                mcp.execute(b, call()) { start -> if (++dispatches == 2) throw InterruptedException() else start() }
            }
            assertTrue(Thread.interrupted()) // Clear the preserved test-thread interrupt before later tests.
            assertEquals(listOf("initialize"), server.requests.map { it.s("method") })
        }
    }
}

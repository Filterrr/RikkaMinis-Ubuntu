package com.rikkaminis.desktop

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.net.*
import java.net.http.*
import java.nio.file.*
import java.time.Duration
import java.util.concurrent.*
import kotlin.test.*

class GroupRoutingServiceTest {
    private val token = "group-routing-local-test-token-123456"
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()

    private fun call(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonObject {
        val request = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path"))
            .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer $token")
            .method(method, body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody()).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        return codec.parseToJsonElement(response.body()).jsonObject
    }
    private fun provider(service: DesktopService, mock: Mock, model: String, type: String = "openAI", extra: JsonObject = obj()): String =
        call(service, "POST", "providers", obj("name" to str(model), "type" to str(type), "baseUrl" to str(mock.base),
            "apiKey" to str("local-placeholder-key"), "models" to JsonArray(listOf(obj("id" to str(model))))).patch(extra)).s("id")
    private fun group(service: DesktopService, members: List<String>, extra: JsonObject = obj()): String =
        call(service, "POST", "collections/groups", obj("name" to str("Local group"),
            "memberModelIds" to JsonArray(members.map(::str))).patch(extra)).s("id")
    private fun session(service: DesktopService, target: String) = call(service, "POST", "sessions", obj("modelId" to str(target))).s("id")
    private fun send(service: DesktopService, session: String, extra: JsonObject = obj(), expected: Int = 200) =
        call(service, "POST", "sessions/$session/messages", obj("content" to str("local test")).patch(extra), expected)

    // The API has no completion notification. A bounded scheduled check avoids sleep/spin loops.
    private fun done(service: DesktopService, session: String): JsonObject {
        val finished = CountDownLatch(1)
        val poller = Executors.newSingleThreadScheduledExecutor()
        var result: JsonObject? = null
        var failure: Throwable? = null
        try {
            poller.scheduleWithFixedDelay({
                try {
                    val state = call(service, "GET", "sessions/$session")
                    if (!state.b("running")) { result = state; finished.countDown() }
                } catch (e: Throwable) { failure = e; finished.countDown() }
            }, 0, 20, TimeUnit.MILLISECONDS)
            assertTrue(finished.await(10, TimeUnit.SECONDS), "Run did not finish: $session")
            failure?.let { throw it }
            return requireNotNull(result)
        } finally { poller.shutdownNow() }
    }
    private fun last(state: JsonObject) = state.a("messages").last().jsonObject
    private fun attempts(message: JsonObject) = message.a("attempts").map { it.jsonObject.s("modelId") }
    private fun withData(test: (Path) -> Unit) {
        val directory = Files.createTempDirectory("rikka-group-routing-")
        try { test(directory) } finally {
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
    }
    private class Mock(private val handler: (HttpExchange, JsonObject) -> Unit) : AutoCloseable {
        private val pool = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 16)
        val requests = LinkedBlockingQueue<JsonObject>()
        val errors = LinkedBlockingQueue<Throwable>()
        val base get() = "http://localhost:${server.address.port}/v1"
        init {
            server.executor = pool
            server.createContext("/") { exchange ->
                try {
                    val body = codec.parseToJsonElement(exchange.requestBody.use { it.readAllBytes() }.toString(Charsets.UTF_8)).jsonObject
                    requests.add(body)
                    handler(exchange, body)
                } catch (e: java.io.IOException) {
                    // Cancellation deliberately closes a streaming socket.
                } catch (e: Throwable) { errors.add(e) } finally { exchange.close() }
            }
            server.start()
        }
        override fun close() {
            server.stop(0); pool.shutdownNow()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS), "Mock workers did not stop")
            assertTrue(errors.isEmpty(), "Mock handler failed: ${errors.peek()}")
        }
    }
    private fun sse(x: HttpExchange, vararg events: String) {
        x.responseHeaders.set("Content-Type", "text/event-stream")
        val bytes = events.joinToString("") { "data: $it\n\n" }.toByteArray()
        x.sendResponseHeaders(200, bytes.size.toLong())
        x.responseBody.write(bytes)
    }
    private fun text(value: String = "ok") = """{"choices":[{"delta":{"content":"$value"}}]}"""
    private fun success(x: HttpExchange) = sse(x, text(), "[DONE]")

    @Test fun roundRobinAdvancesOnlyOnAcceptanceAndResetsAfterRestart() = withData { directory ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        Mock { x, body ->
            if (body.s("model") == "a") {
                entered.countDown()
                check(release.await(8, TimeUnit.SECONDS))
                x.sendResponseHeaders(503, -1)
            } else success(x)
        }.use { mock ->
            var gid = ""; var sid = ""; var a = ""; var b = ""
            try {
                DesktopService(Store(directory), token).use { service ->
                    service.start()
                    a = "${provider(service, mock, "a")}:a"; b = "${provider(service, mock, "b")}:b"
                    gid = group(service, listOf(a, b), obj("strategy" to str("loadBalance")))
                    sid = session(service, "group:$gid")
                    send(service, sid, obj("thinkingLevel" to str("invalid")), 400)
                    assertTrue(call(service, "GET", "sessions/$sid").a("messages").isEmpty())
                    send(service, sid)
                    assertTrue(entered.await(3, TimeUnit.SECONDS))
                    send(service, sid, expected = 409)
                    release.countDown()
                    val first = last(done(service, sid))
                    assertEquals(listOf(a, b), attempts(first))
                    assertEquals("complete", first.s("status"))
                    send(service, sid)
                    assertEquals(listOf(b), attempts(last(done(service, sid))), "Fallback and rejected sends must not advance the anchor")
                }
                DesktopService(Store(directory), token).use { service ->
                    service.start(); send(service, sid)
                    assertEquals(listOf(a, b), attempts(last(done(service, sid))), "Round-robin anchor is process-local")
                    assertFalse(call(service, "GET", "sessions/$sid").b("running"))
                }
            } finally { release.countDown() }
        }
    }

    @Test fun unavailableGroupsRejectWithoutSavingMessagesAndMembersAreFiltered() = withData { directory ->
        Mock { x, _ -> success(x) }.use { mock ->
            DesktopService(Store(directory), token).use { service ->
                service.start()
                val good = "${provider(service, mock, "good")}:good"
                val disabled = "${provider(service, mock, "off", extra = obj("enabled" to bool(false)))}:off"
                val noKeyProvider = provider(service, mock, "no-key")
                call(service, "PATCH", "providers/$noKeyProvider", obj("clearKey" to bool(true)))
                val image = "${provider(service, mock, "image", extra = obj("models" to JsonArray(listOf(obj("id" to str("image"), "outputModalities" to JsonArray(listOf(str("image"))))))))}:image"
                val gid = group(service, listOf("missing", disabled, "$noKeyProvider:no-key", image, good))
                val sid = session(service, "group:$gid")
                send(service, sid)
                assertEquals(listOf(good), attempts(last(done(service, sid))))
                val badGroups = listOf("missing", group(service, emptyList()), group(service, listOf(good), obj("enabled" to bool(false))),
                    group(service, listOf(disabled, "$noKeyProvider:no-key", image)))
                for (bad in badGroups) {
                    val rejected = session(service, "group:$bad")
                    send(service, rejected, expected = 400)
                    assertTrue(call(service, "GET", "sessions/$rejected").a("messages").isEmpty())
                }
                assertEquals(1, mock.requests.size)
            }
        }
    }

    @Test fun providerQualifiedIdentityWinsAndSameNameProvidersRemainIndependent() = withData { directory ->
        Mock { x, _ -> x.sendResponseHeaders(503, -1) }.use { first ->
            Mock { x, _ -> success(x) }.use { second ->
                DesktopService(Store(directory), token).use { service ->
                    service.start()
                    val p = provider(service, first, "same")
                    val q = provider(service, second, "same")
                    val shadow = provider(service, second, "$p:same")
                    val gid = group(service, listOf("$p:same", "$q:same"))
                    val sid = session(service, "group:$gid")
                    send(service, sid)
                    assertEquals(listOf("$p:same", "$q:same"), attempts(last(done(service, sid))))
                    assertEquals("same", first.requests.single().s("model"))
                    assertEquals("same", second.requests.single().s("model"))
                    val ambiguous = session(service, "same")
                    send(service, ambiguous, expected = 400)
                    assertTrue(call(service, "GET", "sessions/$ambiguous").a("messages").isEmpty())
                    call(service, "PATCH", "providers/$p", obj("enabled" to bool(false)))
                    val explicit = session(service, "$p:same")
                    send(service, explicit, expected = 400)
                    assertTrue(call(service, "GET", "sessions/$explicit").a("messages").isEmpty())
                    assertEquals(1, second.requests.size, "Disabled explicit provider must not fall back to $shadow's raw id")
                }
            }
        }
    }

    @Test fun httpNetworkEmptyAndProtocolFallbackRespectPolicyAndAttemptUsage() = withData { directory ->
        Mock { x, body ->
            when (body.s("model")) {
                "http" -> x.sendResponseHeaders(429, -1)
                "empty" -> sse(x, "[DONE]")
                "protocol" -> sse(x, "not-json")
                "usage-error" -> sse(x, """{"choices":[],"usage":{"prompt_tokens":7,"completion_tokens":2}}""", """{"error":{"message":"local failure"}}""")
                else -> sse(x, text(), """{"choices":[],"usage":{"prompt_tokens":11,"completion_tokens":3}}""", "[DONE]")
            }
        }.use { mock ->
            DesktopService(Store(directory), token).use { service ->
                service.start()
                val good = "${provider(service, mock, "good")}:good"
                // Reserve then close a loopback port. No public host, DNS or paid service is used.
                val closedPort = java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
                val network = "${provider(service, mock, "network", extra = obj("baseUrl" to str("http://localhost:$closedPort/v1")))}:network"
                for (failure in listOf("http", "network", "empty", "protocol", "usage-error")) {
                    val bad = if (failure == "network") network else "${provider(service, mock, failure)}:$failure"
                    for (policy in listOf("default", "always")) {
                        val gid = group(service, listOf(bad, good), obj("fallbackStrategy" to str(policy)))
                        val sid = session(service, "group:$gid")
                        send(service, sid)
                        val message = last(done(service, sid))
                        val switches = failure != "protocol" || policy == "always"
                        assertEquals(if (switches) listOf(bad, good) else listOf(bad), attempts(message), "$failure/$policy")
                        assertEquals(if (switches) "complete" else "error", message.s("status"))
                        assertEquals("group:$gid", message.s("requestedModelId"))
                        assertEquals(gid, message.s("groupId"))
                        if (failure == "http") assertEquals(429, message.a("attempts").first().jsonObject["httpStatus"]!!.jsonPrimitive.int)
                        val usage = call(service, "GET", "state").a("usage").map { it.jsonObject }.filter { it.s("sessionId") == sid }
                        assertEquals(if (failure == "usage-error") 2 else if (switches) 1 else 0, usage.size)
                        if (failure == "usage-error") {
                            assertEquals(listOf(bad, good), usage.map { it.s("modelId") })
                            assertEquals(listOf(7, 11), usage.map { it["inputTokens"]!!.jsonPrimitive.int })
                            assertEquals(listOf(2, 3), usage.map { it["outputTokens"]!!.jsonPrimitive.int })
                            assertTrue(usage.all { it.s("groupId") == gid && it.s("requestedModelId") == "group:$gid" })
                        }
                    }
                }
            }
        }
    }

    @Test fun publishedTextNeverSwitchesAndAllProtocolsRequireCompletionAtEof() = withData { directory ->
        for (type in listOf("openAI", "anthropic", "gemini")) {
            for (ending in listOf("eof", "provider-error", "complete")) {
                Mock { x, _ ->
                    val event = when (type) {
                        "anthropic" -> """{"type":"content_block_delta","delta":{"text":"partial"}}"""
                        "gemini" -> """{"candidates":[{"content":{"parts":[{"text":"partial"}]}}]}"""
                        else -> text("partial")
                    }
                    when (ending) {
                        "eof" -> sse(x, event)
                        "provider-error" -> sse(x, event, """{"error":{"message":"local error after text"}}""")
                        else -> sse(x, event, when (type) {
                            "anthropic" -> """{"type":"message_stop"}"""
                            "gemini" -> """{"candidates":[{"finishReason":"STOP"}]}"""
                            else -> "[DONE]"
                        })
                    }
            }.use { partial ->
                Mock { x, _ -> success(x) }.use { fallback ->
                    DesktopService(Store(directory), token).use { service ->
                        service.start()
                        val bad = "${provider(service, partial, "partial", type)}:partial"
                        val good = "${provider(service, fallback, "good")}:good"
                        val gid = group(service, listOf(bad, good), obj("fallbackStrategy" to str("always")))
                        val sid = session(service, "group:$gid"); send(service, sid)
                        val message = last(done(service, sid))
                        assertEquals(if (ending == "complete") "complete" else "error", message.s("status"), "$type/$ending")
                        assertEquals("partial", message.s("content"), type)
                        assertEquals(listOf(bad), attempts(message), type)
                        if (ending == "eof") assertTrue(message.s("error").contains("completion"), type)
                        assertTrue(fallback.requests.isEmpty(), type)
                    }
                }
            }
            }
        }
    }

    @Test fun cheapestFirstUsesCostsAndDefaultSessionAndExplicitTargetsAgree() = withData { directory ->
        Mock { x, _ -> success(x) }.use { mock ->
            DesktopService(Store(directory), token).use { service ->
                service.start()
                val expensive = "${provider(service, mock, "expensive")}:expensive"
                val cheap = "${provider(service, mock, "cheap")}:cheap"
                val gid = group(service, listOf(expensive, cheap), obj("strategy" to str("cheapestFirst"),
                    "memberCosts" to obj(expensive to num(9), cheap to num(1))))
                val target = "group:$gid"
                call(service, "PATCH", "settings", obj("defaultModelId" to str(target)))
                val fromDefault = call(service, "POST", "sessions", obj()).s("id")
                assertEquals(target, call(service, "GET", "sessions/$fromDefault").s("modelId"))
                send(service, fromDefault)
                assertEquals(listOf(cheap), attempts(last(done(service, fromDefault))))
                val explicit = session(service, expensive)
                send(service, explicit, obj("modelId" to str(target)))
                val completed = done(service, explicit)
                assertEquals(target, completed.s("modelId"))
                assertEquals(target, last(completed).s("requestedModelId"))
                assertEquals(listOf(cheap), attempts(last(completed)))
                assertEquals(listOf("cheap", "cheap"), mock.requests.map { it.s("model") })
            }
        }
    }

    @Test fun oversizedLocalEventCannotTriggerFallbackEvenWithAlwaysPolicy() = withData { directory ->
        Mock { x, _ -> sse(x, "x".repeat(2 * 1024 * 1024 + 1)) }.use { oversized ->
            Mock { x, _ -> success(x) }.use { fallback ->
                DesktopService(Store(directory), token).use { service ->
                    service.start()
                    val bad = "${provider(service, oversized, "oversized")}:oversized"
                    val good = "${provider(service, fallback, "good")}:good"
                    val gid = group(service, listOf(bad, good), obj("fallbackStrategy" to str("always")))
                    val sid = session(service, "group:$gid")
                    send(service, sid)
                    val message = last(done(service, sid))
                    assertEquals("error", message.s("status"))
                    assertEquals("Upstream event too large", message.s("error"))
                    assertEquals(listOf(bad), attempts(message))
                    assertTrue(fallback.requests.isEmpty(), "A local resource limit is not an upstream failure")
                }
            }
        }
    }

    @Test fun stopDoesNotFallbackAndPersistsFinalStateAndThinkingOverrides() = withData { directory ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        Mock { x, body ->
            if (body.a("messages").last().jsonObject.s("content") == "hold") {
                x.responseHeaders.set("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, 0)
                x.responseBody.write(": waiting\n\n".toByteArray()); x.responseBody.flush()
                entered.countDown(); check(release.await(8, TimeUnit.SECONDS))
            } else success(x)
        }.use { mock ->
            var sid = ""
            try {
                DesktopService(Store(directory), token).use { service ->
                    service.start()
                    val a = "${provider(service, mock, "gpt-5-local")}:gpt-5-local"
                    val b = "${provider(service, mock, "backup")}:backup"
                    val gid = group(service, listOf(a, b), obj("defaultThinkingLevel" to str("LOW"), "fallbackStrategy" to str("always")))
                    call(service, "PATCH", "settings", obj("thinkingLevel" to str("HIGH")))
                    sid = session(service, "group:$gid")
                    send(service, sid); done(service, sid)
                    assertEquals("low", mock.requests.poll(3, TimeUnit.SECONDS)!!.s("reasoning_effort"))
                    send(service, sid, obj("thinkingLevel" to str("MEDIUM"))); done(service, sid)
                    assertEquals("medium", mock.requests.poll(3, TimeUnit.SECONDS)!!.s("reasoning_effort"))
                    send(service, sid, obj("content" to str("hold")))
                    assertTrue(entered.await(3, TimeUnit.SECONDS))
                    call(service, "POST", "sessions/$sid/stop")
                    release.countDown()
                    val stopped = last(done(service, sid))
                    assertEquals("stopped", stopped.s("status"))
                    assertEquals(listOf(a), attempts(stopped))
                    assertEquals("stopped", stopped.a("attempts").single().jsonObject.s("status"))
                    assertEquals(1, mock.requests.size, "Stop must not start a fallback")
                }
                val reopened = Store(directory)
                assertFalse(reopened.find("sessions", sid).b("running"))
                assertEquals("stopped", last(reopened.find("sessions", sid)).s("status"))
                // Simulate an unclean exit independently of graceful cancellation.
                val stale = reopened.find("sessions", sid).patch(obj("running" to bool(true), "messages" to JsonArray(listOf(obj("role" to str("assistant"), "status" to str("streaming"))))))
                reopened.put("sessions", stale); reopened.save()
                val recovered = Store(directory).find("sessions", sid)
                assertFalse(recovered.b("running"))
                assertEquals("interrupted", last(recovered).s("status"))
            } finally { release.countDown() }
        }
    }
}

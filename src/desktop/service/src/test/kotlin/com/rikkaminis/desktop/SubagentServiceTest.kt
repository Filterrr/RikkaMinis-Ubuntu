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

/** Loopback-only integration tests, including actual streaming cancellation and atomic admission. */
class SubagentServiceTest {
    private val token = "local-text-subagent-test-token-12345"
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private fun call(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonElement {
        val request = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path")).timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer $token").method(method,
                body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody()).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        return codec.parseToJsonElement(response.body())
    }
    private class Mock(private val handler: (HttpExchange, JsonObject) -> Unit): AutoCloseable {
        private val pool = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 16)
        val requests = LinkedBlockingQueue<JsonObject>()
        val errors = LinkedBlockingQueue<Throwable>()
        val base get() = "http://localhost:${server.address.port}/v1"
        init {
            server.executor = pool
            server.createContext("/") { x ->
                try {
                    val body = codec.parseToJsonElement(x.requestBody.use { it.readAllBytes() }.toString(Charsets.UTF_8)).jsonObject
                    requests += body; handler(x, body)
                } catch (_: java.io.IOException) { /* A cancellation deliberately closes this socket. */ }
                catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                catch (e: Throwable) { errors += e }
                finally { x.close() }
            }
            server.start()
        }
        override fun close() {
            server.stop(0); pool.shutdownNow()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS), "Mock workers did not stop")
            assertTrue(errors.isEmpty(), "Mock handler failed: ${errors.peek()}")
        }
    }
    private fun sse(x: HttpExchange, value: String = "real local report") {
        val bytes = ("data: {\"choices\":[{\"delta\":{\"content\":\"$value\"}}]}\n\n" +
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":11,\"completion_tokens\":3}}\n\n" + "data: [DONE]\n\n").toByteArray()
        x.responseHeaders.set("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, bytes.size.toLong()); x.responseBody.write(bytes)
    }
    private fun withData(test: (Path) -> Unit) {
        val dir = Files.createTempDirectory("rikka-text-subagent-")
        try { test(dir) } finally { Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
    }
    private fun provider(s: DesktopService, m: Mock, model: String = "gpt-5-local") = call(s, "POST", "providers", obj(
        "name" to str("Local"), "type" to str("openAI"), "baseUrl" to str(m.base), "apiKey" to str("synthetic-only"),
        "models" to JsonArray(listOf(obj("id" to str(model)))))).jsonObject.s("id") + ":$model"
    private fun parent(s: DesktopService, target: String = "") = call(s, "POST", "sessions", obj("modelId" to str(target), "title" to str("parent"))).jsonObject
    private fun role(s: DesktopService, target: String = "", extra: JsonObject = obj()) = call(s, "POST", "collections/agents", obj(
        "name" to str("Analyst"), "modelId" to str(target), "systemPrompt" to str("ROLE_ONLY"), "enabled" to bool(true)).patch(extra)).jsonObject
    private fun body(agent: JsonObject, task: String = "TASK_ONLY", request: String = id(), extra: JsonObject = obj()) =
        obj("agentId" to str(agent.s("id")), "task" to str(task), "requestId" to str(request)).patch(extra)
    private fun start(s: DesktopService, p: JsonObject, b: JsonObject, expected: Int = 200) = call(s, "POST", "sessions/${p.s("id")}/subagent-runs", b, expected).jsonObject
    private fun state(s: DesktopService) = call(s, "GET", "state").jsonObject
    private fun waitUntil(check: () -> Boolean) {
        val finished = CountDownLatch(1); val scheduler = Executors.newSingleThreadScheduledExecutor(); var failure: Throwable? = null
        try {
            scheduler.scheduleWithFixedDelay({ try { if (check()) finished.countDown() } catch (e: Throwable) { failure = e; finished.countDown() } }, 0, 20, TimeUnit.MILLISECONDS)
            assertTrue(finished.await(9, TimeUnit.SECONDS), "Condition did not become true")
            failure?.let { throw it }
        } finally { scheduler.shutdownNow() }
    }
    private fun done(s: DesktopService, run: JsonObject): JsonObject {
        var result = run
        waitUntil { result = call(s, "GET", "subagent-runs/${run.s("id")}").jsonObject; result.s("status") != "running" }
        return result
    }
    private fun child(s: DesktopService, run: JsonObject) = call(s, "GET", "sessions/${run.s("childSessionId")}").jsonObject

    @Test fun realIsolatedTextRequestAndReadOnlyTranscriptWithUsage() = withData { dir ->
        Mock { x, _ -> sse(x) }.use { m -> DesktopService(Store(dir), token).use { s ->
            s.start(); val model = provider(s, m); val p = parent(s, model); val a = role(s)
            call(s, "PATCH", "settings", obj("soul" to str("GLOBAL_NOT_INHERITED")))
            val before = state(s)
            val request = body(a, extra = obj("thinkingLevel" to str("MEDIUM")))
            val run = start(s, p, request)
            assertEquals("text-only", run.s("capability")); assertFalse("requestId" in run); assertFalse("requestHash" in run)
            val finished = done(s, run); assertEquals("complete", finished.s("status")); assertEquals(0, finished["remainingMillis"]!!.jsonPrimitive.long)
            val received = m.requests.single(); assertFalse(received.toString().contains("GLOBAL_NOT_INHERITED"))
            assertFalse("tools" in received); assertEquals(listOf("ROLE_ONLY", "TASK_ONLY"), received.a("messages").map { it.jsonObject.s("content") })
            assertEquals("medium", received.s("reasoning_effort")); assertEquals("MEDIUM", finished.s("thinkingLevel"))
            val c = child(s, run); assertEquals("subagent", c.s("kind")); assertEquals(p.s("id"), c.s("parentSessionId")); assertFalse(c.b("running"))
            assertEquals("real local report", c.a("messages").last().jsonObject.s("content"))
            assertEquals(run.s("id"), c.a("messages").last().jsonObject.s("agentRunId"))
            val current = state(s); assertEquals(before.a("sessions").single(), current.a("sessions").first { it.jsonObject.s("id") == p.s("id") })
            val usage = current.a("usage").single().jsonObject
            assertEquals(run.s("id"), usage.s("agentRunId")); assertEquals(p.s("id"), usage.s("parentSessionId")); assertEquals(11, usage["inputTokens"]!!.jsonPrimitive.int)
            call(s, "POST", "sessions/${c.s("id")}/messages", obj("content" to str("cannot continue")), 409)
            call(s, "PATCH", "sessions/${c.s("id")}", obj("modelId" to str(model)), 409)
            call(s, "DELETE", "sessions/${c.s("id")}", expected = 409)
            call(s, "DELETE", "sessions/${p.s("id")}", expected = 409)
            start(s, c, body(a), 409)
            assertEquals(run.s("id"), start(s, p, request).s("id")); assertEquals(1, m.requests.size)
            start(s, p, request.patch(obj("task" to str("different"))), 409)
        } }
    }

    @Test fun invalidAdmissionAndStorageFailureDoNotLeaveGhostChildren() = withData { dir ->
        Mock { x, _ -> sse(x) }.use { m -> DesktopService(Store(dir), token).use { s ->
            s.start(); val model = provider(s, m); val p = parent(s, model); val a = role(s)
            val before = state(s)
            for (patch in listOf(obj("task" to str(" ")), obj("requestId" to str("")), obj("requestId" to num(3)),
                obj("timeoutSeconds" to num(0)), obj("timeoutSeconds" to str("1")), obj("timeoutSeconds" to num(7201)),
                obj("modelId" to str("missing:model")), obj("thinkingLevel" to str("bad")), obj("tools" to JsonArray(emptyList())))) {
                start(s, p, body(a).patch(patch), 400)
                assertEquals(before, state(s))
            }
            call(s, "PATCH", "collections/agents/${a.s("id")}", obj("maxMinutes" to num(-1)), 400)
            call(s, "PATCH", "collections/agents/${a.s("id")}", obj("systemPrompt" to str("x".repeat(4001))), 400)
            call(s, "PATCH", "collections/agents/${a.s("id")}", obj("enabled" to bool(false)))
            start(s, p, body(a), 400)
            call(s, "PATCH", "collections/agents/${a.s("id")}", obj("enabled" to bool(true)))
            val snapshot = state(s)
            val stateFile = dir.resolve("workspace.json"); val previous = Files.readAllBytes(stateFile)
            Files.delete(stateFile); Files.createDirectory(stateFile)
            try { start(s, p, body(a), 500); assertEquals(snapshot, state(s)); assertTrue(m.requests.isEmpty()) }
            finally { Files.delete(stateFile); Files.write(stateFile, previous) }
        } }
    }

    @Test fun concurrentRetriesAdmitExactlyOnceAndRejectDifferentOptions() = withData { dir ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        Mock { x, _ -> entered.countDown(); release.await(8, TimeUnit.SECONDS); sse(x) }.use { m ->
            try { DesktopService(Store(dir), token).use { s ->
                s.start(); val p = parent(s, provider(s, m)); val a = role(s); val b = body(a)
                val pool = Executors.newFixedThreadPool(2)
                val records = try { (1..2).map { pool.submit<JsonObject> { start(s, p, b) } }.map { it.get(5, TimeUnit.SECONDS) } } finally { pool.shutdownNow() }
                assertEquals(records[0].s("id"), records[1].s("id")); assertTrue(entered.await(3, TimeUnit.SECONDS))
                assertEquals(1, state(s).a("agentRuns").size); assertEquals(2, state(s).a("sessions").size); assertEquals(1, m.requests.size)
                start(s, p, b.patch(obj("timeoutSeconds" to num(4))), 409)
                release.countDown(); done(s, records[0])
            } } finally { release.countDown() }
        }
    }

    @Test fun groupFallbackAndRolePromptAreFrozenAtAdmission() = withData { dir ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        Mock { x, b -> if (b.s("model") == "gpt-5-alpha") { entered.countDown(); release.await(8, TimeUnit.SECONDS); x.sendResponseHeaders(503, -1) } else sse(x) }.use { m ->
            try { DesktopService(Store(dir), token).use { s ->
                s.start(); val alpha = provider(s, m, "gpt-5-alpha"); val beta = provider(s, m, "gpt-5-beta"); val p = parent(s, alpha)
                val group = call(s, "POST", "collections/groups", obj("name" to str("Fallback"), "memberModelIds" to JsonArray(listOf(str(alpha), str(beta))), "defaultThinkingLevel" to str("LOW"))).jsonObject
                val a = role(s, "group:${group.s("id")}")
                val run = start(s, p, body(a)); assertTrue(entered.await(3, TimeUnit.SECONDS))
                call(s, "PATCH", "collections/agents/${a.s("id")}", obj("systemPrompt" to str("EDITED"), "modelId" to str(alpha)))
                call(s, "DELETE", "collections/groups/${group.s("id")}")
                release.countDown(); assertEquals("complete", done(s, run).s("status"))
                val result = child(s, run).a("messages").last().jsonObject
                assertEquals(listOf(alpha, beta), result.a("attempts").map { it.jsonObject.s("modelId") })
                assertEquals("group:${group.s("id")}", run.s("requestedModelId"))
                assertEquals(2, m.requests.size)
                m.requests.forEach { assertEquals("ROLE_ONLY", it.a("messages").first().jsonObject.s("content")); assertEquals("low", it.s("reasoning_effort")) }
            } } finally { release.countDown() }
        }
    }

    @Test fun roleThinkingAndModelPrecedenceAndBudgetUseSmallerCeiling() = withData { dir ->
        Mock { x, _ -> sse(x) }.use { m -> DesktopService(Store(dir), token).use { s ->
            s.start(); val one = provider(s, m, "one"); val two = provider(s, m, "two"); val p = parent(s, one)
            val a = role(s, two, obj("thinkingLevel" to str("LOW"), "maxMinutes" to num(1)))
            val first = done(s, start(s, p, body(a, extra = obj("timeoutSeconds" to num(119)))))
            assertEquals(two, first.s("requestedModelId")); assertEquals(60, first["timeoutSeconds"]!!.jsonPrimitive.int); assertEquals("LOW", first.s("thinkingLevel"))
            val second = done(s, start(s, p, body(a, extra = obj("modelId" to str(one), "thinkingLevel" to str("OFF"), "timeoutSeconds" to num(1)))))
            assertEquals(one, second.s("requestedModelId")); assertEquals(1, second["timeoutSeconds"]!!.jsonPrimitive.int); assertEquals("OFF", second.s("thinkingLevel"))
        } }
    }

    @Test fun timeoutAfterVisibleTextPreservesPartialAndNeverFallsBack() = withData { dir ->
        val release = CountDownLatch(1)
        Mock { x, _ ->
            x.responseHeaders.set("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, 0)
            x.responseBody.write("data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n".toByteArray()); x.responseBody.flush()
            release.await(8, TimeUnit.SECONDS)
        }.use { m ->
            var saved: JsonObject? = null
            try { DesktopService(Store(dir), token).use { s ->
                s.start(); val model = provider(s, m); val other = provider(s, m, "other")
                val group = call(s, "POST", "collections/groups", obj("name" to str("Timeout group"), "memberModelIds" to JsonArray(listOf(str(model), str(other))))).jsonObject
                val p = parent(s); val a = role(s, "group:${group.s("id")}")
                val run = start(s, p, body(a, extra = obj("timeoutSeconds" to num(1)))); saved = run
                waitUntil { child(s, run).a("messages").last().jsonObject.s("content") == "partial" }
                val remaining = call(s, "GET", "subagent-runs/${run.s("id")}").jsonObject["remainingMillis"]!!.jsonPrimitive.long
                assertTrue(remaining in 1..999, "Shared monotonic clock must report a draining budget")
                val result = done(s, run); assertEquals("timed_out", result.s("status")); assertTrue(result.s("error").contains("budget"))
                val message = child(s, run).a("messages").last().jsonObject
                assertEquals("partial", message.s("content")); assertEquals("stopped", message.s("status")); assertEquals(1, message.a("attempts").size); assertEquals(1, m.requests.size)
            }
            DesktopService(Store(dir), token).use { s -> s.start(); assertEquals("timed_out", done(s, saved!!).s("status")); assertEquals("partial", child(s, saved!!).a("messages").last().jsonObject.s("content")) }
            } finally { release.countDown() }
        }
    }

    @Test fun stopWhileWaitingHeadersDoesNotStopOtherChildOrParent() = withData { dir ->
        val entered = CountDownLatch(2); val release = CountDownLatch(1)
        Mock { x, b ->
            if (b.a("messages").any { it.jsonObject.s("content").contains("WAIT") }) { entered.countDown(); release.await(8, TimeUnit.SECONDS) }
            sse(x)
        }.use { m ->
            try { DesktopService(Store(dir), token).use { s ->
                s.start(); val p = parent(s, provider(s, m)); val a = role(s)
                val first = start(s, p, body(a, "WAIT_FIRST")); val second = start(s, p, body(a, "WAIT_SECOND"))
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                call(s, "POST", "sessions/${p.s("id")}/stop", obj())
                assertEquals("running", call(s, "GET", "subagent-runs/${first.s("id")}").jsonObject.s("status"))
                call(s, "POST", "subagent-runs/${first.s("id")}/stop", obj())
                assertEquals("stopped", done(s, first).s("status"))
                assertEquals("running", call(s, "GET", "subagent-runs/${second.s("id")}").jsonObject.s("status"))
                release.countDown(); assertEquals("complete", done(s, second).s("status"))
                call(s, "POST", "subagent-runs/${second.s("id")}/stop", obj()); assertEquals("complete", done(s, second).s("status"))
                assertTrue(call(s, "GET", "sessions/${p.s("id")}").jsonObject.a("messages").isEmpty())
            } } finally { release.countDown() }
        }
    }

    @Test fun concurrencyCapRejectsWithoutQueueOrGhostAndReleasesSlot() = withData { dir ->
        val entered = CountDownLatch(4); val release = CountDownLatch(1)
        Mock { x, _ -> entered.countDown(); release.await(8, TimeUnit.SECONDS); sse(x) }.use { m ->
            try { DesktopService(Store(dir), token).use { s ->
                s.start(); val p = parent(s, provider(s, m)); val a = role(s)
                val runs = (1..4).map { start(s, p, body(a, "task $it")) }; assertTrue(entered.await(3, TimeUnit.SECONDS))
                val snapshot = state(s); val fifth = body(a)
                start(s, p, fifth, 409)
                assertEquals(snapshot.a("sessions"), state(s).a("sessions")); assertEquals(4, state(s).a("agentRuns").size); assertEquals(4, m.requests.size)
                call(s, "POST", "subagent-runs/${runs.first().s("id")}/stop", obj()); done(s, runs.first())
                release.countDown(); val accepted = start(s, p, fifth); assertEquals("complete", done(s, accepted).s("status")); runs.drop(1).forEach { done(s, it) }
            } } finally { release.countDown() }
        }
    }

    @Test fun providerEndpointChangeMustNotSendReplacementCredentialToSnapshotEndpoint() = withData { dir ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        Mock { x, _ -> entered.countDown(); release.await(8, TimeUnit.SECONDS); x.sendResponseHeaders(503, -1) }.use { first ->
            Mock { x, _ -> sse(x) }.use { oldEndpoint -> Mock { x, _ -> sse(x) }.use { replacement ->
                try { DesktopService(Store(dir), token).use { s ->
                    s.start(); val alpha = provider(s, first); val beta = provider(s, oldEndpoint)
                    val group = call(s, "POST", "collections/groups", obj("name" to str("Credential binding"),
                        "memberModelIds" to JsonArray(listOf(str(alpha), str(beta))), "fallbackStrategy" to str("always"))).jsonObject
                    val p = parent(s); val a = role(s, "group:${group.s("id")}")
                    val run = start(s, p, body(a)); assertTrue(entered.await(3, TimeUnit.SECONDS))
                    call(s, "PATCH", "providers/${beta.substringBefore(':')}", obj("baseUrl" to str(replacement.base), "apiKey" to str("new-synthetic-key")))
                    release.countDown(); assertEquals("error", done(s, run).s("status"))
                    assertTrue(oldEndpoint.requests.isEmpty(), "An endpoint snapshot must not receive a credential saved for its replacement")
                    assertTrue(replacement.requests.isEmpty(), "An admitted task must not silently follow an edited endpoint")
                    assertFalse(state(s).toString().contains("new-synthetic-key"))
                } } finally { release.countDown() }
            } }
        }
    }

    @Test fun crashRecoveryInterruptsWithoutResubmissionAndKeepsLinkage() = withData { dir ->
        val store = Store(dir)
        val p = obj("id" to str("parent"), "running" to bool(false), "messages" to JsonArray(emptyList()))
        val c = obj("id" to str("child"), "kind" to str("subagent"), "parentSessionId" to str("parent"), "agentRunId" to str("run"), "running" to bool(true),
            "messages" to JsonArray(listOf(obj("id" to str("message"), "role" to str("assistant"), "status" to str("streaming"), "content" to str("persisted partial")))))
        store.put("sessions", p); store.put("sessions", c); store.put("agentRuns", obj("id" to str("run"), "parentSessionId" to str("parent"), "childSessionId" to str("child"), "status" to str("running"), "capability" to str("text-only"))); store.save()
        DesktopService(Store(dir), token).use { s ->
            s.start(); val run = call(s, "GET", "subagent-runs/run").jsonObject
            assertEquals("interrupted", run.s("status")); assertEquals(0, run["remainingMillis"]!!.jsonPrimitive.long)
            val recovered = call(s, "GET", "sessions/child").jsonObject
            assertEquals("parent", recovered.s("parentSessionId")); assertEquals("run", recovered.s("agentRunId")); assertFalse(recovered.b("running"))
            assertEquals("interrupted", recovered.a("messages").single().jsonObject.s("status")); assertEquals("persisted partial", recovered.a("messages").single().jsonObject.s("content"))
        }
    }
}

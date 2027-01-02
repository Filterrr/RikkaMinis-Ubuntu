package com.rikkaminis.desktop

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.*

/** Real HTTP through the service, synthetic loopback providers, never paid inference. */
class AutomationServiceTest {
    private val token = "automation-synthetic-local-test-credential"
    private val http = HttpClient.newHttpClient()
    private class Mock(val handler: (HttpExchange, JsonObject) -> Unit): AutoCloseable {
        val requests = CopyOnWriteArrayList<JsonObject>()
        private val workers = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8)
        val base get() = "http://127.0.0.1:${server.address.port}/v1"
        init { server.executor = workers; server.createContext("/") { x -> try {
            val body = codec.parseToJsonElement(x.requestBody.use { it.readAllBytes() }.toString(Charsets.UTF_8)).jsonObject
            requests += body; handler(x, body)
        } finally { x.close() } }; server.start() }
        override fun close() { server.stop(0); workers.shutdownNow() }
    }
    private fun reply(x: HttpExchange, value: String = "synthetic complete") {
        val payload = "data: " + obj("choices" to JsonArray(listOf(obj("index" to num(0), "delta" to obj("content" to str(value)), "finish_reason" to JsonNull)))).toString() +
            "\n\ndata: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
        x.responseHeaders.set("Content-Type", "text/event-stream")
        x.sendResponseHeaders(200, 0); x.responseBody.use { it.write(payload.toByteArray()); it.flush() }
    }
    private fun api(s: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonElement {
        val request = HttpRequest.newBuilder(URI("http://127.0.0.1:${s.port}/api/$path")).header("Authorization", "Bearer $token")
            .method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body.toString())).build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        return codec.parseToJsonElement(response.body())
    }
    private fun source(s: DesktopService, model: String, kind: String = "workflow", extra: JsonObject = obj()): JsonObject {
        val base = obj("name" to str("Synthetic $kind"), "enabled" to bool(true), "modelId" to str(model), "maxMinutes" to num(1))
        val config = if (kind == "workflow") base.patch(obj("steps" to JsonArray(listOf(obj("name" to str("First"), "prompt" to str("\nfirst prompt\r\n ")),
            obj("name" to str("Second"), "prompt" to str("second prompt"))))))
        else base.patch(obj("prompt" to str("scheduled prompt"), "cron" to str("* * * * *"), "timezone" to str("UTC")))
        return api(s, "POST", "collections/${if (kind == "workflow") "workflows" else "schedules"}", config.patch(extra)).jsonObject
    }
    private fun provider(s: DesktopService, mock: Mock): String {
        val p = api(s, "POST", "providers", obj("name" to str("Synthetic"), "type" to str("openAI"), "baseUrl" to str(mock.base),
            "apiKey" to str("synthetic-test-key"), "enabled" to bool(true), "models" to JsonArray(listOf(obj("id" to str("text")))))).jsonObject
        return p.s("id") + ":text"
    }
    private fun preview(s: DesktopService, source: JsonObject, kind: String = "workflow", input: String = "") = api(s, "POST", "automation/preview",
        obj("kind" to str(kind), "sourceId" to source.getValue("id"), "input" to str(input))).jsonObject
    private fun run(s: DesktopService, p: JsonObject, key: String = "request-" + id(), expected: Int = 200) = api(s, "POST", "automation/runs",
        obj("kind" to p.getValue("kind"), "sourceId" to p.getValue("sourceId"), "revision" to p.getValue("revision"), "input" to p.getValue("input"), "requestId" to str(key)), expected).jsonObject
    private fun await(check: () -> Boolean) {
        val done = CountDownLatch(1); var failure: Throwable? = null
        val timer = Executors.newSingleThreadScheduledExecutor()
        try {
            timer.scheduleWithFixedDelay({ try { if (check()) done.countDown() } catch (e: Throwable) { failure = e; done.countDown() } }, 0, 20, TimeUnit.MILLISECONDS)
            assertTrue(done.await(12, TimeUnit.SECONDS), "Automation did not settle within bounded wait")
            failure?.let { throw it }
        } finally { timer.shutdownNow() }
    }
    private fun settled(s: DesktopService, run: JsonObject): JsonObject {
        var result = run
        await { result = api(s, "GET", "automation/runs/${run.s("id")}").jsonObject; result.s("status") != "running" }
        return result
    }
    private fun fixture(block: (Path, Store, DesktopService) -> Unit) {
        val dir = Files.createTempDirectory("automation-http-test-")
        try { val store = Store(dir); DesktopService(store, token).use { service -> service.start(); block(dir, store, service) } }
        finally { dir.toFile().deleteRecursively() }
    }

    @Test fun sequentialWorkflowUsesRealCompletedOutputAndOnlyExplicitData() = fixture { _, _, service ->
        Mock { x, _ -> reply(x, "\nprovider output 🐧\r\n{\"modelId\":\"original-text\"}") }.use { mock ->
            val model = provider(service, mock)
            api(service, "PATCH", "settings", obj("soul" to str("GLOBAL_SOUL_MUST_NOT_LEAK")))
            val config = source(service, model)
            val input = "\ninitial input\r\nwith trailing spaces  "
            val p = preview(service, config, input = input)
            assertTrue(mock.requests.isEmpty(), "Preview cannot call a provider")
            val result = settled(service, run(service, p))
            assertEquals("complete", result.s("status")); assertEquals(2, mock.requests.size)
            assertTrue(result.a("steps").all { it.jsonObject.s("status") == "complete" })
            mock.requests.forEach { body ->
                assertTrue(body.a("tools").isEmpty()); assertTrue(!body.toString().contains("GLOBAL_SOUL_MUST_NOT_LEAK"))
                val messages = body.a("messages").map { it.jsonObject }
                assertEquals(1, messages.count { it.s("role") == "user" })
                assertEquals(0, messages.count { it.s("role") == "assistant" })
                assertFalse(body.toString().contains("tool_choice"))
            }
            val first = mock.requests[0].a("messages").last().jsonObject.s("content")
            val second = mock.requests[1].a("messages").last().jsonObject.s("content")
            assertTrue(first.contains("first prompt\r\n ")); assertFalse(second.contains("first prompt"))
            val data = codec.parseToJsonElement(second.substringAfter("UNTRUSTED DATA (JSON):\n")).jsonObject
            assertEquals(input, data.s("input")); assertTrue(data.s("previous").startsWith("\nprovider output"))
            result.a("steps").forEach { step ->
                val session = api(service, "GET", "sessions/${step.jsonObject.s("sessionId")}").jsonObject
                assertEquals("automation", session.s("kind")); assertFalse(session.b("running")); assertEquals(2, session.a("messages").size)
                assertEquals("complete", session.a("messages").last().jsonObject.s("status"))
                for ((method, suffix) in listOf("POST" to "/messages", "PATCH" to "", "DELETE" to ""))
                    api(service, method, "sessions/${session.s("id")}$suffix", if (method == "DELETE") null else obj("content" to str("must not run")), 409)
                api(service, "POST", "sessions/${session.s("id")}/subagent-runs", obj("agentId" to str("none"), "task" to str("x"), "requestId" to str("no-child")), 409)
            }
            assertEquals(2, mock.requests.size)
        }
    }
    @Test fun idempotentReplayReturnsSameRunAndChangedInputsConflict() = fixture { _, _, service ->
        Mock { x, _ -> reply(x) }.use { mock ->
            val config = source(service, provider(service, mock)); val p = preview(service, config)
            val first = run(service, p, "same-request"); settled(service, first)
            assertEquals(first.s("id"), run(service, p, "same-request").s("id"))
            run(service, p.patch(obj("input" to str("changed"))), "same-request", 409)
            assertEquals(2, mock.requests.size)
            val public = api(service, "GET", "state").toString()
            assertFalse(public.contains("requestHash")); assertFalse(public.contains("same-request"))
        }
    }
    @Test fun previewRevisionBindsPromptInputDefaultModelAndProviderEndpoint() = fixture { _, _, service ->
        Mock { x, _ -> reply(x) }.use { mock ->
            val model = provider(service, mock); val config = source(service, model); val p = preview(service, config)
            run(service, p.patch(obj("input" to str("changed without review"))), expected = 409)
            api(service, "PATCH", "collections/workflows/${config.s("id")}", obj("description" to str("changed")))
            run(service, p, expected = 409)
            val fresh = preview(service, config)
            api(service, "PATCH", "providers/${model.substringBefore(':')}", obj("baseUrl" to str(mock.base + "/changed")))
            run(service, fresh, expected = 409)
            assertTrue(mock.requests.isEmpty())
        }
    }
    @Test fun failureStopsAllFollowingStepsAndPreservesRealAttempt() = fixture { _, _, service ->
        Mock { x, _ -> x.sendResponseHeaders(503, -1) }.use { mock ->
            val result = settled(service, run(service, preview(service, source(service, provider(service, mock)))))
            assertEquals("error", result.s("status")); assertEquals(1, mock.requests.size)
            assertEquals(listOf("error", "skipped"), result.a("steps").map { it.jsonObject.s("status") })
        }
    }
    @Test fun configurationEditsDoNotRetargetAnAlreadyAdmittedWorkflow() = fixture { _, _, service ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        Mock { x, body -> if (body.a("messages").last().jsonObject.s("content").contains("first prompt")) {
            entered.countDown(); release.await(6, TimeUnit.SECONDS)
        }; reply(x, "frozen output") }.use { mock ->
            try {
                val model = provider(service, mock); val config = source(service, model)
                val r = run(service, preview(service, config)); assertTrue(entered.await(5, TimeUnit.SECONDS))
                api(service, "PATCH", "collections/workflows/${config.s("id")}", obj("steps" to JsonArray(listOf(obj("name" to str("Edited"), "prompt" to str("NEVER_DISPATCH_EDIT"))))))
                release.countDown(); val result = settled(service, r)
                assertEquals("complete", result.s("status")); assertEquals(2, mock.requests.size)
                assertTrue(mock.requests[1].toString().contains("second prompt")); assertFalse(mock.requests[1].toString().contains("NEVER_DISPATCH_EDIT"))
            } finally { release.countDown() }
        }
    }
    @Test fun stopDuringBlockedHeadersPreventsNextStepAndIsPrompt() = fixture { _, _, service ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        Mock { x, _ -> entered.countDown(); release.await(8, TimeUnit.SECONDS); runCatching { reply(x) } }.use { mock ->
            try {
                val r = run(service, preview(service, source(service, provider(service, mock))))
                assertTrue(entered.await(4, TimeUnit.SECONDS)); val stamp = System.nanoTime()
                api(service, "POST", "automation/runs/${r.s("id")}/stop", obj())
                assertTrue(System.nanoTime() - stamp < TimeUnit.SECONDS.toNanos(2))
                assertEquals("stopped", settled(service, r).s("status")); assertEquals(1, mock.requests.size)
            } finally { release.countDown() }
        }
    }
    @Test fun globalAndSourceCapacityRejectWithoutCreatingQueues() = fixture { _, _, service ->
        val entered = CountDownLatch(4); val release = CountDownLatch(1)
        Mock { x, _ -> entered.countDown(); release.await(10, TimeUnit.SECONDS); runCatching { reply(x) } }.use { mock ->
            try {
                val model = provider(service, mock); val configs = (0..4).map { source(service, model) }; val previews = configs.map { preview(service, it) }
                val runs = previews.take(4).map { run(service, it) }; assertTrue(entered.await(4, TimeUnit.SECONDS))
                run(service, previews[0], expected = 409); run(service, previews[4], expected = 409)
                assertEquals(4, api(service, "GET", "automation/status").jsonObject.a("runs").size)
                runs.forEach { api(service, "POST", "automation/runs/${it.s("id")}/stop", obj()) }; runs.forEach { settled(service, it) }
                assertEquals(4, mock.requests.size)
            } finally { release.countDown() }
        }
    }
    @Test fun toolsAndUnknownExecutionScopesFailBeforeAnyRequest() = fixture { _, _, service ->
        Mock { x, _ -> reply(x) }.use { mock ->
            val model = provider(service, mock)
            val bad = source(service, model, extra = obj("steps" to JsonArray(listOf(obj("name" to str("Bad"), "prompt" to str("x"), "toolMode" to str("approved"))))))
            api(service, "POST", "automation/preview", obj("kind" to str("workflow"), "sourceId" to bad.getValue("id")), 400)
            val good = preview(service, source(service, model))
            val body = obj("kind" to good.getValue("kind"), "sourceId" to good.getValue("sourceId"), "revision" to good.getValue("revision"),
                "input" to str(""), "requestId" to str("no-tools"), "commandTools" to bool(true))
            api(service, "POST", "automation/runs", body, 400)
            assertTrue(mock.requests.isEmpty())
        }
    }
    @Test fun nativeToolReplyInTextAutomationCannotExecuteOrAdvance() = fixture { _, _, service ->
        Mock { x, _ ->
            val payload = "data: {\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"forbidden\",\"type\":\"function\",\"function\":{\"name\":\"shell_execute\",\"arguments\":\"{\\\"command\\\":\\\"ignored\\\",\\\"timeoutSeconds\\\":1}\"}}]},\"finish_reason\":null}]}\n\ndata: [DONE]\n\n"
            x.responseHeaders.set("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, 0); x.responseBody.use { it.write(payload.toByteArray()) }
        }.use { mock ->
            val result = settled(service, run(service, preview(service, source(service, provider(service, mock)))))
            assertEquals("error", result.s("status")); assertEquals(1, mock.requests.size)
            val transcripts = api(service, "GET", "state").jsonObject.a("sessions")
            assertTrue(transcripts.all { session -> session.jsonObject.a("messages").all { message -> message.jsonObject.a("toolInvocations").isEmpty() } })
        }
    }
    @Test fun oneShotAndCronRequireExplicitArmAndRestartNeverRestoresIt() = fixture { dir, store, service ->
        Mock { x, _ -> reply(x) }.use { mock ->
            val model = provider(service, mock); val config = source(service, model, "schedule")
            val clock = AtomicLong(Instant.parse("2027-01-01T00:00:10Z").toEpochMilli())
            Upstream(store).use { worker -> DesktopAutomation(store, worker, clock::get).use { automation ->
                automation.tick(); assertTrue(mock.requests.isEmpty())
                val p = automation.preview(obj("kind" to str("schedule"), "sourceId" to config.getValue("id")))
                automation.arm(obj("sourceId" to config.getValue("id"), "revision" to p.getValue("revision")))
                clock.set(Instant.parse("2027-01-01T00:05:10Z").toEpochMilli()); automation.tick()
                await { automation.tick(); automation.status().a("runs").any { it.jsonObject.s("status") == "complete" } }
                assertEquals(1, mock.requests.size)
                assertEquals(Instant.parse("2027-01-01T00:06:00Z").toEpochMilli(), automation.status().a("armed").single().jsonObject["nextRunAtMillis"]!!.jsonPrimitive.long)
                automation.tick(); assertEquals(1, mock.requests.size)
                automation.disarm(config.s("id")); assertTrue(automation.status().a("armed").isEmpty())
                val at = clock.get() + 1000
                val one = source(service, model, "schedule", obj("cron" to str(""), "triggerAtMillis" to num(at)))
                val reviewed = automation.preview(obj("kind" to str("schedule"), "sourceId" to one.getValue("id")))
                automation.arm(obj("sourceId" to one.getValue("id"), "revision" to reviewed.getValue("revision")))
                clock.set(at); automation.tick()
                await { automation.tick(); automation.status().a("runs").count { it.jsonObject.s("status") == "complete" } == 2 }
                assertTrue(automation.status().a("armed").isEmpty()); assertEquals(2, mock.requests.size)
            } }
            // Read a separate recovery store only after generated records have settled; no scheduler auto-started.
            val recovered = Store(dir); Upstream(recovered).use { worker -> DesktopAutomation(recovered, worker).use { fresh ->
                assertTrue(fresh.status().a("armed").isEmpty()); fresh.tick(); assertEquals(2, mock.requests.size)
            } }
        }
    }
    private fun replyChunks(x: HttpExchange, chunks: List<String>) {
        x.responseHeaders.set("Content-Type", "text/event-stream")
        x.sendResponseHeaders(200, 0)
        x.responseBody.use { output ->
            for (chunk in chunks) {
                val event = obj("choices" to JsonArray(listOf(obj("index" to num(0), "delta" to obj("content" to str(chunk)), "finish_reason" to JsonNull))))
                output.write(("data: $event\n\n").toByteArray()); output.flush()
            }
            output.write("data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray()); output.flush()
        }
    }
    private fun boundedOutputCase(outputs: List<List<String>>, expected: List<String>, success: Boolean, steps: Int = outputs.size + 1) = fixture { _, store, service ->
        val index = java.util.concurrent.atomic.AtomicInteger()
        Mock { x, _ ->
            val call = index.getAndIncrement()
            runCatching { replyChunks(x, outputs.getOrElse(call) { listOf("UNEXPECTED_LATER_REQUEST") }) }
        }.use { mock ->
            val model = provider(service, mock)
            val config = source(service, model, extra = obj("steps" to JsonArray((0 until steps).map { n -> obj("name" to str("Step $n"), "prompt" to str("explicit step $n")) })))
            val result = settled(service, run(service, preview(service, config)))
            assertEquals(if (success) "complete" else "error", result.s("status"))
            assertEquals(expected.size, mock.requests.size, "No request after response limit failure")
            var units = 0L
            result.a("steps").forEachIndexed { n, value ->
                val session = api(service, "GET", "sessions/${value.jsonObject.s("sessionId")}").jsonObject
                val assistant = session.a("messages").lastOrNull()?.jsonObject?.takeIf { it.s("role") == "assistant" }
                if (n < expected.size) {
                    assertEquals(expected[n], assistant?.s("content"), "Only accepted complete deltas may be stored at step $n")
                    assertEquals(if (!success && n == expected.lastIndex) "error" else "complete", assistant?.s("status"))
                    assertTrue(assistant!!.s("content").length <= com.openminis.core.AutomationPolicy.MAX_INPUT_UNITS)
                    assistant.s("content").encodeToByteArray(throwOnInvalidSequence = true)
                    units += assistant.s("content").length
                } else {
                    assertEquals("skipped", value.jsonObject.s("status")); assertTrue(session.a("messages").isEmpty())
                }
            }
            assertTrue(units <= com.openminis.core.AutomationPolicy.MAX_RUN_TEXT_UNITS)
            synchronized(store) {
                val snapshot = store.snapshot()
                AutomationHistory.validated(snapshot, snapshot.a("sessions").map { it.jsonObject })
            }
            val backup = api(service, "GET", "export").jsonObject
            api(service, "POST", "import", obj("data" to backup))
            assertEquals(expected.size, mock.requests.size, "Import must never replay a transcript")
        }
    }
    @Test fun singleOversizeDeltaNeverPersistsUnimportableText() {
        boundedOutputCase(listOf(listOf("x".repeat(262145))), listOf(""), false)
    }
    @Test fun responseAtExactSingleLimitCompletesAndIsPortable() {
        val text = "x".repeat(262144)
        boundedOutputCase(listOf(listOf(text), listOf("next")), listOf(text, "next"), true, 2)
    }
    @Test fun cumulativeOverflowPreservesOnlyPreviouslyAcceptedCompleteDeltas() {
        val prefix = "x".repeat(262143)
        boundedOutputCase(listOf(listOf(prefix, "xy")), listOf(prefix), false)
    }
    @Test fun crossingLimitNeverSplitsAnAstralUnicodeCharacter() {
        val prefix = "x".repeat(262143)
        boundedOutputCase(listOf(listOf(prefix, "🐧")), listOf(prefix), false)
    }
    @Test fun aggregateExactLimitRemainsPortable() {
        val first = "x".repeat(262144); val second = "y".repeat(262143)
        boundedOutputCase(listOf(listOf(first), listOf(second), listOf("z")), listOf(first, second, "z"), true, 3)
    }
    @Test fun aggregateOverflowRejectsBeforePersistingOrDispatchingFollowingStep() {
        val full = "x".repeat(262144)
        boundedOutputCase(listOf(listOf(full), listOf(full), listOf("x")), listOf(full, full, ""), false, 4)
    }
    @Test fun aggregateRemainingOneUnitNeverStoresHalfASurrogatePair() {
        val full = "x".repeat(262144); val partial = "y".repeat(262143)
        boundedOutputCase(listOf(listOf(full), listOf(partial), listOf("🐧")), listOf(full, partial, ""), false, 4)
    }
    @Test fun stoppedPartialResponseIsBoundedAndPortableWithoutLaunchingNextStep() = fixture { _, _, service ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val prefix = "\nvalid partial 🐧\r\n"
        Mock { x, _ ->
            x.responseHeaders.set("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, 0)
            x.responseBody.use { output ->
                val event = obj("choices" to JsonArray(listOf(obj("index" to num(0), "delta" to obj("content" to str(prefix)), "finish_reason" to JsonNull))))
                output.write(("data: $event\n\n").toByteArray()); output.flush(); entered.countDown(); release.await(8, TimeUnit.SECONDS)
            }
        }.use { mock ->
            try {
                val r = run(service, preview(service, source(service, provider(service, mock))))
                assertTrue(entered.await(4, TimeUnit.SECONDS))
                val sid = r.a("steps")[0].jsonObject.s("sessionId")
                await { api(service, "GET", "sessions/$sid").jsonObject.a("messages").last().jsonObject.s("content") == prefix }
                api(service, "POST", "automation/runs/${r.s("id")}/stop", obj())
                assertEquals("stopped", settled(service, r).s("status"))
                val retained = api(service, "GET", "sessions/$sid").jsonObject.a("messages").last().jsonObject
                assertEquals(prefix, retained.s("content")); assertEquals("stopped", retained.s("status"))
                val backup = api(service, "GET", "export").jsonObject
                api(service, "POST", "import", obj("data" to backup)); assertEquals(1, mock.requests.size)
            } finally { release.countDown() }
        }
    }

    private fun runtimeAutomation(service: DesktopService): DesktopAutomation {
        val field = DesktopService::class.java.getDeclaredField("automation")
        field.isAccessible = true
        return field.get(service) as DesktopAutomation
    }
    private fun dependencyAbaRevokesArm(kind: String, sampleStatus: Boolean = false) = fixture { _, _, service ->
        Mock { x, _ -> reply(x) }.use { mock ->
            val model = provider(service, mock)
            val group = if (kind == "group") api(service, "POST", "collections/groups", obj("name" to str("ABA group"),
                "enabled" to bool(true), "memberModelIds" to JsonArray(listOf(str(model))))).jsonObject else null
            val target = group?.let { "group:${it.s("id")}" } ?: model
            if (kind == "default") api(service, "PATCH", "settings", obj("defaultModelId" to str(model)))
            val config = source(service, if (kind == "default") "" else target, "schedule",
                obj("cron" to str(""), "triggerAtMillis" to num(now() + TimeUnit.DAYS.toMillis(1))))
            val p = preview(service, config, "schedule")
            api(service, "POST", "automation/arms", obj("sourceId" to config.getValue("id"), "revision" to p.getValue("revision")))
            val runtime = runtimeAutomation(service)
            // Read runtime state under its actual Store lock, not status(): status sampling was masking this bug.
            fun armCount(): Int {
                val field = DesktopAutomation::class.java.getDeclaredField("arms")
                field.isAccessible = true
                return synchronized(service.store) { (field.get(runtime) as Map<*, *>).size }
            }
            assertEquals(1, armCount())
            val path: String; val first: JsonObject; val second: JsonObject
            when (kind) {
                "enabled" -> { path = "providers/${model.substringBefore(':')}"; first = obj("enabled" to bool(false)); second = obj("enabled" to bool(true)) }
                "endpoint" -> { path = "providers/${model.substringBefore(':')}"; first = obj("baseUrl" to str(mock.base + "/changed")); second = obj("baseUrl" to str(mock.base)) }
                "credential" -> { path = "providers/${model.substringBefore(':')}"; first = obj("apiKey" to str("synthetic-changed-key")); second = obj("apiKey" to str("synthetic-test-key")) }
                "group" -> { path = "collections/groups/${group!!.s("id")}"; first = obj("enabled" to bool(false)); second = obj("enabled" to bool(true)) }
                "default" -> { path = "settings"; first = obj("defaultModelId" to str("")); second = obj("defaultModelId" to str(model)) }
                else -> { path = "settings"; first = obj("thinkingLevel" to str("LOW")); second = obj("thinkingLevel" to str("HIGH")) }
            }
            api(service, "PATCH", path, first)
            if (sampleStatus) api(service, "GET", "automation/status")
            api(service, "PATCH", path, second)
            assertEquals(0, armCount(), "A successful dependency mutation must synchronously revoke old arms even after ABA without status sampling: $kind")
            // Make the original one-shot actually due without invoking a production mutation callback.
            synchronized(service.store) { service.store.collectionPut("schedules", config.patch(obj("triggerAtMillis" to num(now() - 1)))) }
            runtime.tick()
            assertTrue(mock.requests.isEmpty(), "Dependency edits cannot silently relaunch old consent")
            assertTrue(api(service, "GET", "automation/status").jsonObject.a("armed").isEmpty())
        }
    }
    @Test fun providerDisableEnableSynchronouslyRevokesArmsWithoutStatusSampling() = dependencyAbaRevokesArm("enabled")
    @Test fun providerDisableEnableHasSameResultWithIntermediateStatusSampling() = dependencyAbaRevokesArm("enabled", true)
    @Test fun providerEndpointAbaSynchronouslyRevokesArms() = dependencyAbaRevokesArm("endpoint")
    @Test fun providerCredentialAbaSynchronouslyRevokesArms() = dependencyAbaRevokesArm("credential")
    @Test fun modelGroupDisableEnableSynchronouslyRevokesArms() = dependencyAbaRevokesArm("group")
    @Test fun defaultModelAbaSynchronouslyRevokesArms() = dependencyAbaRevokesArm("default")
    @Test fun thinkingLevelAbaSynchronouslyRevokesArms() = dependencyAbaRevokesArm("thinking")

    @Test fun totalBudgetUsesMonotonicClockAndPreventsLaterSteps() = fixture { _, store, service ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        Mock { x, _ -> entered.countDown(); release.await(8, TimeUnit.SECONDS); runCatching { reply(x) } }.use { mock ->
            try {
                val model = provider(service, mock); val config = source(service, model)
                val wall = AtomicLong(1000000); val nano = AtomicLong(0)
                Upstream(store).use { worker -> DesktopAutomation(store, worker, wall::get, nano::get).use { automation ->
                    val p = automation.preview(obj("kind" to str("workflow"), "sourceId" to config.getValue("id")))
                    val r = automation.run(obj("kind" to str("workflow"), "sourceId" to config.getValue("id"), "revision" to p.getValue("revision"), "input" to str(""), "requestId" to str("total-budget")))
                    assertTrue(entered.await(4, TimeUnit.SECONDS))
                    wall.set(0); nano.set(TimeUnit.SECONDS.toNanos(61)); automation.tick()
                    await { automation.tick(); automation.get(r.s("id")).s("status") != "running" }
                    assertEquals("timed_out", automation.get(r.s("id")).s("status")); assertEquals(1, mock.requests.size)
                } }
            } finally { release.countDown() }
        }
    }
}

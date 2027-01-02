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

/** Real loopback HTTP + real Store/filesystem. No provider credentials or paid network. */
class ToolServiceTest {
    private val token = "controlled-tools-local-test-token-123456"
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private data class Call(val id: String, val name: String = "file_read", val path: String = "note.txt", val arguments: JsonObject? = null)
    private class Mock(val handler: (HttpExchange, JsonObject, Int) -> Unit): AutoCloseable {
        val requests = CopyOnWriteArrayList<JsonObject>()
        private val workers = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8)
        val port get() = server.address.port
        init {
            server.executor = workers
            server.createContext("/") { x ->
                try {
                    val body = codec.parseToJsonElement(x.requestBody.readAllBytes().toString(Charsets.UTF_8)).jsonObject
                    requests += body
                    handler(x, body, requests.size)
                } finally { x.close() }
            }
            server.start()
        }
        override fun close() { server.stop(0); workers.shutdownNow(); workers.awaitTermination(3, TimeUnit.SECONDS) }
    }
    private fun api(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonElement {
        val builder = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path"))
            .timeout(Duration.ofSeconds(8)).header("Authorization", "Bearer $token")
        val response = client.send(builder.method(method, body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) }
            ?: HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        return codec.parseToJsonElement(response.body())
    }
    private fun get(service: DesktopService, sid: String) = api(service, "GET", "sessions/$sid").jsonObject
    private fun last(session: JsonObject) = session.a("messages").last().jsonObject
    private fun await(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) { if (condition()) return; Thread.sleep(10) }
        fail(message)
    }
    private fun done(service: DesktopService, sid: String): JsonObject {
        await("Tool run did not finish") { !get(service, sid).b("running") }
        return get(service, sid)
    }
    private fun pending(service: DesktopService, sid: String, prior: Int = 0): JsonObject {
        var record: JsonObject? = null
        await("No pending tool approval") {
            val message = last(get(service, sid))
            record = message.a("toolInvocations").drop(prior).map { it.jsonObject }.firstOrNull { it.s("status") == "pending" }
            if (message.s("status") == "error") fail("Run failed before approval: ${message.s("error")}")
            record != null
        }
        return record!!
    }
    private fun decide(service: DesktopService, sid: String, approval: JsonObject, decision: String = "approve", expected: Int = 200) =
        api(service, "POST", "sessions/$sid/tool-approvals/${approval.s("id")}/decision",
            obj("decision" to str(decision), "runId" to str(approval.s("runId"))), expected)
    private fun provider(service: DesktopService, mock: Mock, type: String = "openAI", model: String = "tool-model") =
        api(service, "POST", "providers", obj("name" to str("Local tool fixture"), "type" to str(type),
            "baseUrl" to str("http://localhost:${mock.port}/v1"), "apiKey" to str("synthetic-local-fixture-key"),
            "models" to JsonArray(listOf(obj("id" to str(model)))))).jsonObject.s("id") + ":" + model
    private fun session(service: DesktopService, target: String, project: String) = api(service, "POST", "sessions",
        obj("modelId" to str(target), "projectId" to str(project))).jsonObject.s("id")
    private fun project(service: DesktopService, path: Path) = api(service, "POST", "projects",
        obj("name" to str("Controlled project"), "directory" to str(path.toString()))).jsonObject.s("id")
    private fun send(service: DesktopService, sid: String, body: JsonObject = obj("toolMode" to str("read_only")), expected: Int = 200) =
        api(service, "POST", "sessions/$sid/messages", obj("content" to str("Read only after I approve")).patch(body), expected)
    private fun secure(root: Path) = Files.newDirectoryStream(root).use { it is SecureDirectoryStream<*> } &&
        Files.readAttributes(root, java.nio.file.attribute.BasicFileAttributes::class.java).fileKey() != null
    private fun fixture(block: (Path, Path, Store, DesktopService) -> Unit) {
        val home = Files.createTempDirectory("tool-service-").toRealPath()
        try {
            val root = Files.createDirectory(home.resolve("project")); val store = Store(home.resolve("data"))
            DesktopService(store, token).use { service -> service.start(); block(home, root, store, service) }
        } finally { Files.walk(home).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
    }
    private fun available(service: DesktopService, root: Path, sid: String): Boolean {
        if (secure(root)) return true
        send(service, sid, expected = 503)
        assertTrue(get(service, sid).a("messages").isEmpty())
        println("SecureDirectoryStream/fileKey unavailable; fail-closed admission verified, execution scenario not exercised")
        return false
    }
    private fun sse(x: HttpExchange, events: List<String>) {
        val bytes = events.joinToString("") { "data: $it\n\n" }.toByteArray(Charsets.UTF_8)
        x.responseHeaders.set("Content-Type", "text/event-stream")
        x.sendResponseHeaders(200, bytes.size.toLong()); x.responseBody.use { it.write(bytes) }
    }
    private fun toolEvents(type: String, calls: List<Call>, finish: String? = null): List<String> = when (type) {
        "anthropic" -> calls.mapIndexed { index, c -> obj("type" to str("content_block_start"), "index" to num(index),
            "content_block" to obj("type" to str("tool_use"), "id" to str(c.id), "name" to str(c.name),
                "input" to (c.arguments ?: obj("path" to str(c.path))))).toString() } +
            listOf(obj("type" to str("message_delta"), "delta" to obj("stop_reason" to str(finish ?: "tool_use"))).toString(), "{\"type\":\"message_stop\"}")
        "gemini" -> listOf(obj("candidates" to JsonArray(listOf(obj("index" to num(0), "content" to obj("parts" to JsonArray(calls.map { c ->
            obj("functionCall" to obj("id" to str(c.id), "name" to str(c.name), "args" to (c.arguments ?: obj("path" to str(c.path)))),
                "thoughtSignature" to str("opaque-local-signature"))
        })), "finishReason" to str(finish ?: "STOP"))))).toString())
        else -> listOf(obj("choices" to JsonArray(listOf(obj("index" to num(0), "delta" to obj("tool_calls" to JsonArray(calls.mapIndexed { index, c ->
            obj("index" to num(index), "id" to str(c.id), "type" to str("function"), "function" to obj("name" to str(c.name),
                "arguments" to str((c.arguments ?: obj("path" to str(c.path))).toString())))
        })))))).toString(), obj("choices" to JsonArray(listOf(obj("index" to num(0), "delta" to obj(), "finish_reason" to str(finish ?: "tool_calls"))))).toString(), "[DONE]")
    }
    private fun textEvents(type: String, text: String = "Approved result received"): List<String> = when (type) {
        "anthropic" -> listOf(obj("type" to str("content_block_delta"), "index" to num(0), "delta" to obj("type" to str("text_delta"), "text" to str(text))).toString(),
            "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}", "{\"type\":\"message_stop\"}")
        "gemini" -> listOf(buildJsonObject {
            putJsonArray("candidates") { add(buildJsonObject {
                put("index", 0)
                putJsonObject("content") { putJsonArray("parts") { add(buildJsonObject { put("text", text) }) } }
                put("finishReason", "STOP")
            }) }
        }.toString())
        else -> listOf(obj("choices" to JsonArray(listOf(obj("index" to num(0), "delta" to obj("content" to str(text)), "finish_reason" to str("stop"))))).toString(), "[DONE]")
    }
    private fun results(body: JsonObject, type: String): List<String> = when (type) {
        "anthropic" -> body.a("messages").flatMap { it.jsonObject.a("content") }.map { it.jsonObject }
            .filter { it.s("type") == "tool_result" }.map { it.s("content") }
        "gemini" -> body.a("contents").flatMap { it.jsonObject.a("parts") }.mapNotNull { (it.jsonObject["functionResponse"] as? JsonObject)?.get("response") as? JsonObject }.map { it.s("result") }
        else -> body.a("messages").map { it.jsonObject }.filter { it.s("role") == "tool" }.map { it.s("content") }
    }

    @Test fun threeNativeProtocolsReadAndListOnlyAfterApprovalAndReplayPairedHistory() {
        for (type in listOf("openAI", "anthropic", "gemini")) fixture { _, root, _, service ->
            Mock { x, _, hit -> sse(x, if (hit == 1) toolEvents(type, listOf(Call("read"), Call("list", "file_list", ""))) else textEvents(type)) }.use { mock ->
                val sid = session(service, provider(service, mock, type), project(service, root))
                if (!available(service, root, sid)) return@use
                send(service, sid)
                val read = pending(service, sid)
                assertFalse(Files.exists(root.resolve("note.txt")))
                assertEquals(1, mock.requests.size)
                val exact = "\nVisible <script>not-executed</script> 中文\n"
                Files.writeString(root.resolve("note.txt"), exact)
                decide(service, sid, read)
                val list = pending(service, sid, 1)
                Files.writeString(root.resolve("added-after-list-pending"), "later")
                assertEquals(1, mock.requests.size)
                decide(service, sid, list)
                val completed = last(done(service, sid))
                assertEquals("complete", completed.s("status"))
                assertEquals(listOf("complete", "complete"), completed.a("toolInvocations").map { it.jsonObject.s("status") })
                assertEquals(exact, completed.a("toolInvocations")[0].jsonObject["result"]!!.jsonObject.s("content"))
                val sent = results(mock.requests[1], type)
                assertEquals(2, sent.size)
                assertEquals(exact, codec.parseToJsonElement(sent[0]).jsonObject.s("content"))
                assertTrue(sent[1].contains("added-after-list-pending"))
                assertEquals(4, completed.a("toolTranscript").size)
                send(service, sid, obj())
                assertEquals("complete", last(done(service, sid)).s("status"))
                assertFalse("tools" in mock.requests[2])
                assertEquals(sent, results(mock.requests[2], type))
                if (type == "gemini") assertTrue(mock.requests[2].toString().contains("opaque-local-signature"))
                // Real generated histories, not just fabricated backup fixtures, must round trip.
                val exported = api(service, "GET", "export").jsonObject
                val portable = exported["state"]!!.jsonObject.a("sessions").single { it.jsonObject.s("id") == sid }.jsonObject
                    .a("messages").map { it.jsonObject }.single { "toolTranscript" in it }
                assertEquals(completed["toolTranscript"], portable["toolTranscript"])
                assertEquals(exact, portable.a("toolInvocations")[0].jsonObject["result"]!!.jsonObject.s("content"))
                assertTrue(portable.a("toolInvocations").all { it.jsonObject.s("directory").isEmpty() && it.jsonObject.s("runId").isEmpty() })
                api(service, "POST", "import", obj("data" to exported))
                val importedSession = api(service, "GET", "state").jsonObject.a("sessions").map { it.jsonObject }
                    .single { it.s("id") != sid && it.a("messages").any { message -> "toolTranscript" in message.jsonObject } }
                val importedMessage = importedSession.a("messages").map { it.jsonObject }.single { "toolTranscript" in it }
                assertEquals(completed["toolTranscript"], importedMessage["toolTranscript"])
                val old = completed.a("toolInvocations")[0].jsonObject
                val restored = importedMessage.a("toolInvocations")[0].jsonObject
                assertNotEquals(old.s("id"), restored.s("id"))
                decide(service, importedSession.s("id"), restored.patch(obj("runId" to str(old.s("runId")))), expected = 409)
                assertEquals(3, mock.requests.size, "Import or stale decision triggered a request")
                val restoredTarget = provider(service, mock, type)
                send(service, importedSession.s("id"), obj("modelId" to str(restoredTarget)))
                assertEquals("complete", last(done(service, importedSession.s("id"))).s("status"))
                assertFalse("tools" in mock.requests[3])
                assertEquals(sent, results(mock.requests[3], type))
            }
        }
    }

    @Test fun denyReturnsExplicitErrorWithoutReadingOrLeakingFileContent() = fixture { _, root, _, service ->
        val secret = "LOCAL_FILE_ONLY_NOT_APPROVED"
        Files.writeString(root.resolve("note.txt"), secret)
        Mock { x, _, hit -> sse(x, if (hit == 1) toolEvents("openAI", listOf(Call("denied"))) else textEvents("openAI")) }.use { mock ->
            val sid = session(service, provider(service, mock), project(service, root))
            if (!available(service, root, sid)) return@use
            send(service, sid); val approval = pending(service, sid); decide(service, sid, approval, "deny")
            val finished = last(done(service, sid))
            assertEquals("denied", finished.a("toolInvocations").single().jsonObject.s("status"))
            assertTrue(results(mock.requests[1], "openAI").single().contains("no file was accessed"))
            assertFalse(finished.toString().contains(secret)); assertFalse(mock.requests.any { it.toString().contains(secret) })
            decide(service, sid, approval, expected = 409)
        }
    }

    @Test fun decisionsRejectExtraFieldsWrongIdentitiesDuplicatesAndExpiredApprovals() = fixture { _, root, store, service ->
        Mock { x, _, hit -> sse(x, if (hit == 1) toolEvents("openAI", listOf(Call("decision"))) else textEvents("openAI")) }.use { mock ->
            val target = provider(service, mock); val pid = project(service, root); val sid = session(service, target, pid)
            if (!available(service, root, sid)) return@use
            Files.writeString(root.resolve("note.txt"), "permitted only after exact decision")
            send(service, sid); val approval = pending(service, sid)
            val path = "sessions/$sid/tool-approvals/${approval.s("id")}/decision"
            for (body in listOf(obj(), obj("decision" to str("approve")), obj("runId" to str(approval.s("runId")), "decision" to bool(true)),
                obj("decision" to str("approve"), "runId" to str(approval.s("runId")), "arguments" to obj("path" to str("other"))))) api(service, "POST", path, body, 400)
            decide(service, sid, approval.patch(obj("runId" to str("wrong"))), expected = 409)
            decide(service, session(service, target, pid), approval, expected = 409)
            synchronized(store) {
                val current = store.find("sessions", sid)
                store.put("sessions", current.patch(obj("messages" to JsonArray(current.a("messages").map { e ->
                    val m = e.jsonObject
                    if (m.s("role") != "assistant") m else m.patch(obj("toolInvocations" to JsonArray(m.a("toolInvocations").map { value -> value.jsonObject.patch(obj("expiresAt" to num(0))) })))
                }))))
            }
            decide(service, sid, approval, expected = 409)
            assertEquals(1, mock.requests.size)
            api(service, "POST", "sessions/$sid/stop", obj())
            assertEquals("stopped", last(done(service, sid)).s("status"))
            decide(service, sid, approval, expected = 409)
        }
    }

    @Test fun stopCancelsPendingAndNoSubsequentUpstreamRoundOrApprovalCanStart() = fixture { _, root, _, service ->
        Mock { x, _, _ -> sse(x, toolEvents("openAI", listOf(Call("stop")))) }.use { mock ->
            val sid = session(service, provider(service, mock), project(service, root))
            if (!available(service, root, sid)) return@use
            send(service, sid); val approval = pending(service, sid)
            api(service, "POST", "sessions/$sid/stop", obj())
            decide(service, sid, approval, expected = 409)
            val finished = last(done(service, sid))
            assertEquals("stopped", finished.s("status")); assertEquals("cancelled", finished.a("toolInvocations").single().jsonObject.s("status"))
            assertEquals(1, mock.requests.size); assertFalse(Files.exists(root.resolve("note.txt")))
        }
    }

    @Test fun restartMarksDurablePendingInterruptedAndDoesNotRestoreAuthority() = fixture { home, root, store, service ->
        Mock { x, _, _ -> sse(x, toolEvents("openAI", listOf(Call("restart")))) }.use { mock ->
            val sid = session(service, provider(service, mock), project(service, root))
            if (!available(service, root, sid)) return@use
            send(service, sid); val approval = pending(service, sid)
            val crash = home.resolve("crash-copy"); Files.createDirectories(crash)
            synchronized(store) { for (name in listOf("workspace.json", "credentials.json")) if (Files.exists(store.directory.resolve(name))) Files.copy(store.directory.resolve(name), crash.resolve(name)) }
            DesktopService(Store(crash), token).use { recovered ->
                recovered.start(); val message = last(get(recovered, sid))
                assertEquals("interrupted", message.s("status")); assertEquals("interrupted", message.a("toolInvocations").single().jsonObject.s("status"))
                assertFalse(get(recovered, sid).b("running")); decide(recovered, sid, approval, expected = 409)
                assertEquals(1, mock.requests.size)
            }
            api(service, "POST", "sessions/$sid/stop", obj()); done(service, sid)
        }
    }

    @Test fun defaultModeRemainsTextOnlyAndInvalidOptInsRejectBeforeSaving() = fixture { _, root, store, service ->
        Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { mock ->
            val sid = session(service, provider(service, mock), project(service, root))
            for (mode in listOf(JsonNull, bool(true), num(1), str("all"), obj())) {
                val before = store.snapshot(); send(service, sid, obj("toolMode" to mode), 400); assertEquals(before, store.snapshot())
            }
            send(service, sid, obj()); assertEquals("complete", last(done(service, sid)).s("status")); assertFalse("tools" in mock.requests.single())
            val noDirectory = session(service, mock.requests.single().s("model"), store.array("projects").first().s("id"))
            send(service, noDirectory, expected = 400); assertTrue(get(service, noDirectory).a("messages").isEmpty())
        }
    }

    @Test fun textOnlyAndChildRunsCannotExecuteProviderRequestedTools() = fixture { _, root, _, service ->
        Mock { x, _, _ -> sse(x, toolEvents("openAI", listOf(Call("forbidden")))) }.use { mock ->
            val sid = session(service, provider(service, mock), project(service, root))
            send(service, sid, obj()); val finished = last(done(service, sid))
            assertEquals("error", finished.s("status")); assertTrue(finished.a("toolInvocations").isEmpty())
            val role = api(service, "POST", "collections/agents", obj("name" to str("Text child"))).jsonObject.s("id")
            api(service, "POST", "sessions/$sid/subagent-runs",
                obj("agentId" to str(role), "task" to str("Text only"), "requestId" to str("child-read_only"), "toolMode" to str("read_only")), 400)
            // Explicit off is the same default text-only request, not a read capability.
            val childRun = api(service, "POST", "sessions/$sid/subagent-runs", obj("agentId" to str(role),
                "task" to str("Text only"), "requestId" to str("child-off"), "toolMode" to str("off"))).jsonObject
            assertEquals("text-only", childRun.s("capability"))
            val childMessage = last(done(service, childRun.s("childSessionId")))
            assertEquals("error", childMessage.s("status")); assertTrue(childMessage.a("toolInvocations").isEmpty())
            assertFalse(Files.exists(root.resolve("note.txt"))); assertEquals(2, mock.requests.size)
            assertTrue(mock.requests.all { "tools" !in it })
        }
    }

    @Test fun unsupportedToolsBadArgumentsAndMixedBatchesNeverReachApproval() {
        val batches = listOf(listOf(Call("bad", "file_write")), listOf(Call("bad", path = "../outside")),
            listOf(Call("bad", arguments = obj("path" to str("note.txt"), "extra" to bool(true)))),
            listOf(Call("okay"), Call("bad", "shell", "command")))
        for (batch in batches) fixture { _, root, _, service ->
            Mock { x, _, _ -> sse(x, toolEvents("openAI", batch)) }.use { mock ->
                val sid = session(service, provider(service, mock), project(service, root))
                if (!available(service, root, sid)) return@use
                send(service, sid); val finished = last(done(service, sid))
                assertEquals("error", finished.s("status")); assertTrue(finished.a("toolInvocations").isEmpty()); assertEquals(1, mock.requests.size)
            }
        }
    }

    @Test fun changedRootInvalidatesPendingApprovalInsteadOfReadingTheReplacement() = fixture { home, root, _, service ->
        Mock { x, _, _ -> sse(x, toolEvents("openAI", listOf(Call("root")))) }.use { mock ->
            val pid = project(service, root); val sid = session(service, provider(service, mock), pid)
            if (!available(service, root, sid)) return@use
            send(service, sid); val approval = pending(service, sid)
            val replacement = Files.createDirectory(home.resolve("replacement")); Files.writeString(replacement.resolve("note.txt"), "replacement must not be read")
            api(service, "PATCH", "projects/$pid", obj("directory" to str(replacement.toString())))
            decide(service, sid, approval, expected = 409); assertEquals(1, mock.requests.size)
            api(service, "POST", "sessions/$sid/stop", obj()); done(service, sid)
        }
    }

    @Test fun deletedDirectoryFailsAdmissionBeforeMessageOrUpstreamRequest() = fixture { _, root, store, service ->
        Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { mock ->
            val sid = session(service, provider(service, mock), project(service, root)); Files.delete(root)
            val before = store.snapshot(); send(service, sid, expected = 403)
            assertEquals(before, store.snapshot()); assertTrue(mock.requests.isEmpty())
        }
    }

    @Test fun truncatedHalfArgumentsWrongFinishAndCandidateMismatchNeverCreateApproval() {
        val good = toolEvents("openAI", listOf(Call("fragment")))
        val fragments = listOf(
            listOf("{\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"half\",\"function\":{\"name\":\"file_read\",\"arguments\":\"{\"}}]}}]}", "[DONE]"),
            listOf(good[0], "[DONE]"), toolEvents("openAI", listOf(Call("length")), "length"),
            toolEvents("openAI", listOf(Call("mismatch")), "stop"),
            listOf(good[0].replace("\"index\":0,\"delta\"", "\"index\":1,\"delta\""), "[DONE]"))
        for (events in fragments) fixture { _, root, _, service ->
            Mock { x, _, _ -> sse(x, events) }.use { mock ->
                val sid = session(service, provider(service, mock), project(service, root))
                if (!available(service, root, sid)) return@use
                send(service, sid); val finished = last(done(service, sid))
                assertEquals("error", finished.s("status")); assertTrue(finished.a("toolInvocations").isEmpty()); assertEquals(1, mock.requests.size)
            }
        }
    }

    @Test fun malformedObservedFirstToolCannotReplayToAnAlwaysFallbackProvider() = fixture { _, root, _, service ->
        Mock { x, _, _ -> sse(x, listOf("{\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":\"invalid\"}]}}]}")) }.use { bad ->
            Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { fallback ->
                val first = provider(service, bad); val second = provider(service, fallback)
                val group = api(service, "POST", "collections/groups", obj("name" to str("No tool replay"), "fallbackStrategy" to str("always"),
                    "memberModelIds" to JsonArray(listOf(str(first), str(second))))).jsonObject.s("id")
                val sid = session(service, "group:$group", project(service, root))
                if (!available(service, root, sid)) return@use
                send(service, sid); val finished = last(done(service, sid))
                assertEquals("error", finished.s("status")); assertEquals(1, finished.a("attempts").size); assertTrue(fallback.requests.isEmpty())
            }
        }
    }

    @Test fun orphanAnthropicInputDeltasCannotReplayToAnAlwaysFallbackProvider() {
        val events = listOf(
            """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{"}}""",
            """{"type":"content_block_delta","delta":{"type":"input_json_delta","partial_json":"{"}}""",
            """{"type":"content_block_delta","index":"invalid","delta":{"type":"input_json_delta","partial_json":"{"}}""",
        )
        for (event in events) fixture { _, root, _, service ->
            val marker = "ORPHAN_DELTA_MUST_NOT_READ_OR_REPLAY"
            Files.writeString(root.resolve("note.txt"), marker)
            Mock { x, _, _ -> sse(x, listOf(event)) }.use { bad ->
                Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use fallbackUse@ { fallback ->
                    val first = provider(service, bad, "anthropic"); val second = provider(service, fallback)
                    val group = api(service, "POST", "collections/groups", obj("name" to str("No orphan tool replay"),
                        "fallbackStrategy" to str("always"), "memberModelIds" to JsonArray(listOf(str(first), str(second))))).jsonObject.s("id")
                    val sid = session(service, "group:$group", project(service, root))
                    if (!available(service, root, sid)) return@fallbackUse
                    send(service, sid)
                    val finished = last(done(service, sid))
                    assertEquals("error", finished.s("status"))
                    assertEquals(1, finished.a("attempts").size)
                    assertEquals(1, bad.requests.size)
                    assertTrue(fallback.requests.isEmpty(), "Observed native tool data was replayed")
                    assertTrue(finished.a("toolInvocations").isEmpty())
                    assertTrue(finished.a("toolTranscript").isEmpty())
                    assertFalse(get(service, sid).toString().contains(marker))
                    assertFalse(bad.requests.any { it.toString().contains(marker) })
                }
            }
        }
    }

    @Test fun completeToolResponseCannotFallbackWhenItsNextModelRoundFails() = fixture { _, root, _, service ->
        Mock { x, _, hit -> if (hit == 1) sse(x, toolEvents("openAI", listOf(Call("observed")))) else x.sendResponseHeaders(503, -1) }.use { bad ->
            Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { fallback ->
                val first = provider(service, bad); val second = provider(service, fallback)
                val group = api(service, "POST", "collections/groups", obj("name" to str("No result replay"), "fallbackStrategy" to str("always"),
                    "memberModelIds" to JsonArray(listOf(str(first), str(second))))).jsonObject.s("id")
                val sid = session(service, "group:$group", project(service, root))
                if (!available(service, root, sid)) return@use
                send(service, sid); decide(service, sid, pending(service, sid), "deny")
                assertEquals("error", last(done(service, sid)).s("status")); assertEquals(2, bad.requests.size); assertTrue(fallback.requests.isEmpty())
            }
        }
    }

    @Test fun fourToolRoundsAndEightCallsAreAllowedButNextBatchFailsBeforeApproval() {
        for (mode in listOf("round-limit", "call-limit", "exact")) fixture { _, root, _, service ->
            Mock { x, _, hit ->
                val calls = if (mode == "call-limit") (0 until if (hit == 1) 8 else 1).map { Call("call-$hit-$it", "file_list", "") }
                    else listOf(Call("round-$hit-a", "file_list", ""), Call("round-$hit-b", "file_list", ""))
                sse(x, if (mode == "exact" && hit == 5) textEvents("openAI") else toolEvents("openAI", calls))
            }.use { mock ->
                val sid = session(service, provider(service, mock), project(service, root))
                if (!available(service, root, sid)) return@use
                send(service, sid)
                repeat(8) { index -> decide(service, sid, pending(service, sid, index), "deny") }
                val finished = last(done(service, sid))
                assertEquals(if (mode == "exact") "complete" else "error", finished.s("status"))
                assertEquals(8, finished.a("toolInvocations").size)
                assertEquals(if (mode == "call-limit") 2 else 5, mock.requests.size)
            }
        }
    }

    @Test fun anthropicClassicAndAdaptiveToolsAndLaterHistoryNeverRequestPrivateThinking() {
        for (model in listOf("claude-sonnet-4-5", "claude-sonnet-4-6")) for (thinking in listOf("OFF", "HIGH")) fixture { _, root, _, service ->
            Mock { x, _, hit -> sse(x, if (hit == 1) toolEvents("anthropic", listOf(Call("claude"))) else textEvents("anthropic")) }.use { mock ->
                val sid = session(service, provider(service, mock, "anthropic", model), project(service, root))
                if (!available(service, root, sid)) return@use
                api(service, "PATCH", "settings", obj("thinkingLevel" to str(thinking)))
                send(service, sid); decide(service, sid, pending(service, sid), "deny"); done(service, sid)
                send(service, sid, obj()); assertEquals("complete", last(done(service, sid)).s("status"))
                assertEquals(3, mock.requests.size)
                mock.requests.forEach { assertFalse("thinking" in it); assertFalse("output_config" in it); assertEquals(4096, it["max_tokens"]!!.jsonPrimitive.int) }
                assertEquals(1, results(mock.requests[2], "anthropic").size)
            }
        }
    }

    @Test fun generatedLongUnicodeAnswerAndLargeGeminiSignatureExportAfterApprovedRead() {
        for (type in listOf("openAI", "gemini")) fixture { _, root, _, service ->
            val text = if (type == "openAI") "中".repeat(1398102) else "Finished with opaque signature"
            val signature = "x".repeat(1024 * 1024 + 1)
            val events = if (type == "gemini") listOf(obj("candidates" to JsonArray(listOf(obj("index" to num(0),
                "content" to obj("parts" to JsonArray(listOf(obj("functionCall" to obj("id" to str("wide"), "name" to str("file_read"),
                    "args" to obj("path" to str("note.txt"))), "thoughtSignature" to str(signature))))),
                "finishReason" to str("STOP"))))).toString()) else toolEvents(type, listOf(Call("unicode")))
            Mock { x, _, hit ->
                val frames = if (hit == 1) events else text.chunked(200000).flatMap { textEvents(type, it).filter { frame -> frame != "[DONE]" } } + "[DONE]"
                sse(x, frames)
            }.use { mock ->
                val sid = session(service, provider(service, mock, type), project(service, root))
                if (!available(service, root, sid)) return@use
                Files.writeString(root.resolve("note.txt"), "\r\nExact approved data\r\n")
                send(service, sid); decide(service, sid, pending(service, sid))
                val completed = last(done(service, sid))
                assertEquals("complete", completed.s("status"))
                assertEquals(text, completed.s("content"))
                assertEquals("complete", completed.a("toolInvocations").single().jsonObject.s("status"))
                val portable = api(service, "GET", "export").jsonObject["state"]!!.jsonObject.a("sessions").single { it.jsonObject.s("id") == sid }.jsonObject
                    .a("messages").last().jsonObject
                assertEquals(completed["toolTranscript"], portable["toolTranscript"])
                if (type == "gemini") assertEquals(signature, portable.a("toolTranscript")[0].jsonObject.a("tool_calls").single().jsonObject
                    ["provider_metadata"]!!.jsonObject.s("thoughtSignature"))
                assertEquals(2, mock.requests.size)
            }
        }
    }

    @Test fun unexpectedAnthropicThinkingEventsFailClosedWithNoApprovalOrRetainedPrivateBlock() {
        val events = listOf("{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\"}}",
            "{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"redacted_thinking\"}}",
            "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"signature_delta\"}}")
        for (event in events) fixture { _, root, _, service ->
            Mock { x, _, _ -> sse(x, listOf(event) + toolEvents("anthropic", listOf(Call("not-approved")))) }.use { mock ->
                val sid = session(service, provider(service, mock, "anthropic", "claude-sonnet-4-6"), project(service, root))
                if (!available(service, root, sid)) return@use
                send(service, sid); val finished = last(done(service, sid))
                assertEquals("error", finished.s("status")); assertTrue(finished.a("toolInvocations").isEmpty()); assertEquals("", finished.s("content"))
                assertTrue(finished.a("toolTranscript").isEmpty()); assertEquals(1, mock.requests.size)
            }
        }
    }
}

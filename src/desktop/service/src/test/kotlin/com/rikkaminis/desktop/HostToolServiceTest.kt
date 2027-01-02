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
import org.junit.Assume.assumeTrue
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** Real loopback HTTP + real Store/filesystem. No provider credentials or paid network. */
class HostToolServiceTest {
    private val token = "controlled-tools-local-test-token-123456"
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private data class Call(val id: String, val name: String = "file_read", val path: String = "note.txt", val arguments: JsonObject? = null)
    private class Mock(val handler: (HttpExchange, JsonObject, Int) -> Unit): AutoCloseable {
        val requests = CopyOnWriteArrayList<JsonObject>()
        val failure = AtomicReference<Throwable?>()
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
                } catch (t: Throwable) { failure.compareAndSet(null, t) } finally { x.close() }
            }
            server.start()
        }
        override fun close() { server.stop(0); workers.shutdownNow(); workers.awaitTermination(3, TimeUnit.SECONDS); failure.get()?.let { throw AssertionError("Mock HTTP handler failed", it) } }
    }
    private fun api(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonElement {
        val builder = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path"))
            .timeout(Duration.ofSeconds(4)).header("Authorization", "Bearer $token")
        val response = client.send(builder.method(method, body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) }
            ?: HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        return codec.parseToJsonElement(response.body())
    }
    private fun get(service: DesktopService, sid: String) = api(service, "GET", "sessions/$sid").jsonObject
    private fun last(session: JsonObject) = session.a("messages").last().jsonObject
    private fun await(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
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
        val home = Files.createTempDirectory("host-tool-http-").toRealPath()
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

    private fun scopes(write: Boolean = true, command: Boolean = true, read: Boolean = true) = obj(
        "toolMode" to str("approved"), "workspaceTools" to bool(read), "writeTools" to bool(write), "commandTools" to bool(command))
    private fun write(id: String, text: String, hash: String = "", path: String = "note.txt") =
        Call(id, "file_write", arguments = obj("path" to str(path), "content" to str(text), "expectedSha256" to str(hash)))
    private fun command(id: String, text: String, timeout: Int = 3) = Call(id, "shell_execute", arguments =
        obj("command" to str(text), "timeoutSeconds" to num(timeout)))
    private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun records(message: JsonObject) = message.a("toolInvocations").map { it.jsonObject }
    private fun stop(service: DesktopService, sid: String) { api(service, "POST", "sessions/$sid/stop", obj()); done(service, sid) }
    private fun requireSecure(root: Path) {
        assumeTrue("SecureDirectoryStream AND stable fileKey are required; Windows is not presumed supported", secure(root))
    }
    /** Assert the entire native definition envelope BEFORE the mock emits a call. */
    private fun definitions(body: JsonObject, type: String, write: Boolean, command: Boolean, read: Boolean) {
        val names = (if (read) listOf("file_list", "file_read") else emptyList()) +
            (if (write) listOf("file_write") else emptyList()) + (if (command) listOf("shell_execute") else emptyList())
        val defs = when (type) {
            "anthropic" -> body.a("tools").map { it.jsonObject }
            "gemini" -> body.a("tools").single().jsonObject.a("functionDeclarations").map { it.jsonObject }
            else -> body.a("tools").map { assertEquals("function", it.jsonObject.s("type")); it.jsonObject["function"]!!.jsonObject }
        }
        assertEquals(names.toSet(), defs.map { it.s("name") }.toSet())
        assertEquals(names.size, defs.size, "No duplicate or additional scope definitions")
        for (f in defs) {
            val schema = f[if (type == "anthropic") "input_schema" else "parameters"]!!.jsonObject
            assertEquals("object", schema.s("type")); assertEquals(false, schema["additionalProperties"]!!.jsonPrimitive.boolean)
            val properties = schema["properties"]!!.jsonObject
            val expected = when (f.s("name")) {
                "file_write" -> setOf("path", "content", "expectedSha256")
                "shell_execute" -> setOf("command", "timeoutSeconds")
                else -> setOf("path")
            }
            assertEquals(expected, properties.keys)
            assertEquals(expected, schema.a("required").map { it.jsonPrimitive.content }.toSet())
            properties.forEach { (key, value) -> assertEquals(if (key == "timeoutSeconds") "integer" else "string", value.jsonObject.s("type")) }
            if (f.s("name") == "shell_execute") {
                assertEquals(1, properties["timeoutSeconds"]!!.jsonObject["minimum"]!!.jsonPrimitive.int)
                assertEquals(120, properties["timeoutSeconds"]!!.jsonObject["maximum"]!!.jsonPrimitive.int)
                assertTrue(f.s("description").contains("NOT a sandbox"))
            }
            if (type == "openAI") assertTrue(f.b("strict"))
        }
    }

    @Test fun threeProtocolsCreateReadHashReplaceAndShellRequireFourDistinctApprovals() {
        for (type in listOf("openAI", "anthropic", "gemini")) fixture { _, root, _, service ->
            requireSecure(root)
            val original = "first \"quoted\" 中文\n"; val replacement = "second \\ line\t中文\n"
            val calls = listOf(write("create", original), Call("read"), write("replace", replacement, hash(original)),
                command("shell", "printf 'approved-output'; printf 'approved-error' >&2; printf done > shell-marker"))
            Mock { x, body, hit ->
                definitions(body, type, true, true, true)
                if (hit > 1) assertEquals(hit - 1, results(body, type).size)
                sse(x, if (hit <= calls.size) toolEvents(type, listOf(calls[hit - 1])) else textEvents(type))
            }.use { mock ->
                val sid = session(service, provider(service, mock, type), project(service, root))
                send(service, sid, scopes())
                val approvals = mutableListOf<JsonObject>()
                for ((index, call) in calls.withIndex()) {
                    val a = pending(service, sid, index); approvals += a
                    assertEquals(call.name, a.s("name")); assertEquals(call.arguments ?: obj("path" to str(call.path)), a["arguments"])
                    assertEquals(root.toString(), a.s("directory")); assertEquals(index + 1, mock.requests.size)
                    when (index) {
                        0 -> assertFalse(Files.exists(root.resolve("note.txt")))
                        1, 2 -> assertEquals(original, Files.readString(root.resolve("note.txt")))
                        3 -> { assertEquals(replacement, Files.readString(root.resolve("note.txt"))); assertFalse(Files.exists(root.resolve("shell-marker"))) }
                    }
                    decide(service, sid, a)
                    decide(service, sid, a, expected = 409)
                }
                val finished = last(done(service, sid)); val r = records(finished)
                assertEquals("complete", finished.s("status")); assertEquals(List(4) { "complete" }, r.map { it.s("status") })
                assertEquals(4, approvals.map { it.s("id") }.toSet().size)
                assertEquals(1, approvals.map { it.s("runId") }.toSet().size)
                assertEquals(hash(original), r[1]["result"]!!.jsonObject.s("sha256"))
                assertEquals(hash(replacement), r[2]["result"]!!.jsonObject.s("sha256"))
                assertEquals("approved-output", r[3]["result"]!!.jsonObject.s("stdout"))
                assertEquals("approved-error", r[3]["result"]!!.jsonObject.s("stderr"))
                assertEquals("done", Files.readString(root.resolve("shell-marker")))
                assertEquals(5, mock.requests.size)
            }
        }
    }

    @Test fun writeOnlyAndCommandOnlyAdvertiseExactlySelectedScopeWithoutWorkspaceReads() {
        for (type in listOf("openAI", "anthropic", "gemini")) for (writeOnly in listOf(true, false)) fixture { _, root, _, service ->
            requireSecure(root)
            val call = if (writeOnly) write("only-write", "scoped") else command("only-command", "printf scoped")
            Mock { x, body, hit ->
                definitions(body, type, writeOnly, !writeOnly, false)
                sse(x, if (hit == 1) toolEvents(type, listOf(call)) else textEvents(type))
            }.use { mock ->
                val sid = session(service, provider(service, mock, type), project(service, root))
                send(service, sid, scopes(writeOnly, !writeOnly, false)); val a = pending(service, sid)
                assertEquals(call.name, a.s("name")); decide(service, sid, a)
                val finished = last(done(service, sid)); assertEquals("complete", finished.s("status"))
                assertEquals("complete", records(finished).single().s("status")); assertEquals(2, mock.requests.size)
            }
        }
    }

    @Test fun ordinaryReadOnlyAndChildRequestsRejectAnySmuggledHostScopeBeforePersistence() = fixture { _, root, store, service ->
        Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { mock ->
            val sid = session(service, provider(service, mock), project(service, root))
            for (mode in listOf<String?>(null, "off", "read_only")) for (key in listOf("writeTools", "commandTools")) for (value in listOf(false, true)) {
                val body = obj(key to bool(value)).patch(mode?.let { obj("toolMode" to str(it)) } ?: obj())
                val before = synchronized(store) { store.snapshot() }; send(service, sid, body, 400)
                assertEquals(before, synchronized(store) { store.snapshot() })
            }
            val role = api(service, "POST", "collections/agents", obj("name" to str("Text child"))).jsonObject.s("id")
            for (key in listOf("writeTools", "commandTools", "workspaceTools")) {
                val before = synchronized(store) { store.snapshot() }
                api(service, "POST", "sessions/$sid/subagent-runs", obj("agentId" to str(role), "task" to str("No host scope"),
                    "requestId" to str("smuggle-$key"), key to bool(true)), 400)
                assertEquals(before, synchronized(store) { store.snapshot() })
            }
            assertTrue(mock.requests.isEmpty()); assertTrue(get(service, sid).a("messages").isEmpty())
        }
    }

    @Test fun malformedOrUnselectedHostCallRejectsEntireBatchBeforeAnyApprovalOrEffect() {
        val batches = listOf(listOf(write("good", "must-not-write"), command("bad", "echo bad", 0)),
            listOf(write("good", "must-not-write"), write("bad", "x", path = "../escape")),
            listOf(write("good", "must-not-write"), command("extra", "printf forbidden")))
        for ((index, batch) in batches.withIndex()) fixture { _, root, _, service ->
            requireSecure(root)
            Mock { x, body, _ ->
                definitions(body, "openAI", true, index != 2, false); sse(x, toolEvents("openAI", batch))
            }.use { mock ->
                val sid = session(service, provider(service, mock), project(service, root))
                send(service, sid, scopes(true, index != 2, false)); val finished = last(done(service, sid))
                assertEquals("error", finished.s("status")); assertTrue(records(finished).isEmpty())
                assertFalse(Files.exists(root.resolve("note.txt"))); assertEquals(1, mock.requests.size)
            }
        }
    }

    @Test fun deniedCreateAndShellNeverExecuteAndDecisionsCannotReplay() = fixture { _, root, _, service ->
        requireSecure(root)
        Mock { x, body, hit ->
            definitions(body, "openAI", true, true, false)
            sse(x, if (hit == 1) toolEvents("openAI", listOf(write("denied-write", "never"), command("denied-shell", "printf never > shell-marker"))) else textEvents("openAI"))
        }.use { mock ->
            val sid = session(service, provider(service, mock), project(service, root)); send(service, sid, scopes(read = false))
            for (i in 0..1) { val a = pending(service, sid, i); decide(service, sid, a, "deny"); decide(service, sid, a, expected = 409) }
            val finished = last(done(service, sid)); assertEquals("complete", finished.s("status"))
            assertEquals(listOf("denied", "denied"), records(finished).map { it.s("status") })
            assertFalse(Files.exists(root.resolve("note.txt"))); assertFalse(Files.exists(root.resolve("shell-marker")))
            assertEquals(2, results(mock.requests[1], "openAI").size)
            assertTrue(results(mock.requests[1], "openAI").all { it.contains("no write or command was executed") })
        }
    }

    @Test fun expiredCrossSessionWrongRunAndStoppedWriteCannotExecute() = fixture { _, root, store, service ->
        requireSecure(root)
        Mock { x, body, _ -> definitions(body, "openAI", true, false, false); sse(x, toolEvents("openAI", listOf(write("stale", "never")))) }.use { mock ->
            val pid = project(service, root); val target = provider(service, mock); val sid = session(service, target, pid)
            val other = session(service, target, pid); send(service, sid, scopes(true, false, false)); val a = pending(service, sid)
            decide(service, other, a, expected = 409)
            decide(service, sid, a.patch(obj("runId" to str("wrong-run"))), expected = 409)
            synchronized(store) {
                val current = store.find("sessions", sid)
                store.put("sessions", current.patch(obj("messages" to JsonArray(current.a("messages").map { e ->
                    val m = e.jsonObject
                    if (m.s("role") != "assistant") m else m.patch(obj("toolInvocations" to JsonArray(records(m).map { it.patch(obj("expiresAt" to num(0))) })))
                }))))
            }
            decide(service, sid, a, expected = 409); assertFalse(Files.exists(root.resolve("note.txt")))
            stop(service, sid); decide(service, sid, a, expected = 409)
            assertEquals("cancelled", records(last(get(service, sid))).single().s("status")); assertEquals(1, mock.requests.size)
        }
    }

    @Test fun changedProjectAndReplacedRootIdentityInvalidatePendingHostWrite() {
        for (changeProject in listOf(true, false)) fixture { home, root, _, service ->
            requireSecure(root)
            Mock { x, body, _ -> definitions(body, "openAI", true, false, false); sse(x, toolEvents("openAI", listOf(write("bound", "never")))) }.use { mock ->
                val pid = project(service, root); val sid = session(service, provider(service, mock), pid)
                send(service, sid, scopes(true, false, false)); val a = pending(service, sid)
                val moved = home.resolve("old-root")
                if (changeProject) {
                    val replacement = Files.createDirectory(home.resolve("replacement"))
                    api(service, "PATCH", "projects/$pid", obj("directory" to str(replacement.toString())))
                } else { Files.move(root, moved); Files.createDirectory(root) }
                decide(service, sid, a, expected = 409)
                assertFalse(Files.exists(root.resolve("note.txt"))); if (!changeProject) assertFalse(Files.exists(moved.resolve("note.txt")))
                assertEquals(1, mock.requests.size); stop(service, sid)
            }
        }
    }

    /** Deliberately split native argument fragments and UTF-8 transport reads independently. */
    private fun fragmentedEvents(type: String, call: Call): List<String> {
        val raw = call.arguments!!.toString(); val pieces = raw.chunked(211)
        return when (type) {
            "openAI" -> pieces.mapIndexed { index, part ->
                val function = obj("arguments" to str(part)).patch(if (index == 0) obj("name" to str(call.name)) else obj())
                val fragment = obj("index" to num(0), "function" to function)
                    .patch(if (index == 0) obj("id" to str(call.id), "type" to str("function")) else obj())
                val delta = obj("tool_calls" to JsonArray(listOf(fragment)))
                obj("choices" to JsonArray(listOf(obj("index" to num(0), "delta" to delta)))).toString()
            } + toolEvents(type, listOf(call)).drop(1)
            "anthropic" -> listOf(obj("type" to str("content_block_start"), "index" to num(0), "content_block" to
                obj("type" to str("tool_use"), "id" to str(call.id), "name" to str(call.name), "input" to obj())).toString()) +
                pieces.map { obj("type" to str("content_block_delta"), "index" to num(0), "delta" to
                    obj("type" to str("input_json_delta"), "partial_json" to str(it))).toString() } +
                listOf("{\"type\":\"content_block_stop\",\"index\":0}", "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"}}", "{\"type\":\"message_stop\"}")
            else -> toolEvents(type, listOf(call))
        }
    }
    private fun fragmentedSse(x: HttpExchange, events: List<String>) {
        val bytes = events.joinToString("") { "data: $it\n\n" }.toByteArray(Charsets.UTF_8)
        x.responseHeaders.set("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, 0)
        x.responseBody.use { output ->
            var offset = 0
            while (offset < bytes.size) { val count = minOf(137, bytes.size - offset); output.write(bytes, offset, count); offset += count }
        }
    }

    @Test fun escaped32KiBWriteAnd16KiBCommandStreamExactlyAndBackupRoundTripsWithoutAuthority() {
        for (type in listOf("openAI", "anthropic", "gemini")) fixture { _, root, _, service ->
            requireSecure(root)
            val text = "\t\\\"\n".repeat(8192)
            assertEquals(32768, text.toByteArray(Charsets.UTF_8).size)
            val prefix = "printf boundary; #"; val shell = prefix + "\\\"\t".repeat(6000).take(16384 - prefix.length)
            assertEquals(16384, shell.toByteArray(Charsets.UTF_8).size)
            val calls = listOf(write("large-write", text), command("large-command", shell))
            Mock { x, body, hit ->
                if (hit <= 3) definitions(body, type, true, true, false) else assertFalse("tools" in body)
                if (hit <= 2) fragmentedSse(x, fragmentedEvents(type, calls[hit - 1])) else sse(x, textEvents(type))
            }.use { mock ->
                val sid = session(service, provider(service, mock, type), project(service, root)); send(service, sid, scopes(read = false))
                for (i in calls.indices) {
                    val a = pending(service, sid, i); assertEquals(calls[i].arguments, a["arguments"])
                    if (i == 0) assertFalse(Files.exists(root.resolve("note.txt")))
                    decide(service, sid, a)
                }
                val completed = last(done(service, sid)); assertEquals("complete", completed.s("status"))
                assertEquals(text, Files.readString(root.resolve("note.txt")))
                assertEquals("boundary", records(completed)[1]["result"]!!.jsonObject.s("stdout"))
                val exported = api(service, "GET", "export").jsonObject
                val portable = exported["state"]!!.jsonObject.a("sessions").single { it.jsonObject.s("id") == sid }.jsonObject
                    .a("messages").map { it.jsonObject }.single { "toolTranscript" in it }
                assertEquals(completed["toolTranscript"], portable["toolTranscript"])
                assertEquals(text, records(portable)[0]["arguments"]!!.jsonObject.s("content"))
                assertEquals(shell, records(portable)[1]["arguments"]!!.jsonObject.s("command"))
                assertTrue(records(portable).all { it.s("runId").isEmpty() && it.s("directory").isEmpty() })
                api(service, "POST", "import", obj("data" to exported))
                val imported = api(service, "GET", "state").jsonObject.a("sessions").map { it.jsonObject }
                    .single { it.s("id") != sid && it.a("messages").any { m -> "toolTranscript" in m.jsonObject } }
                val restored = imported.a("messages").map { it.jsonObject }.single { "toolTranscript" in it }
                assertEquals(completed["toolTranscript"], restored["toolTranscript"])
                assertNotEquals(records(completed)[0].s("id"), records(restored)[0].s("id"))
                decide(service, imported.s("id"), records(restored)[0].patch(obj("runId" to str(records(completed)[0].s("runId")))), expected = 409)
                assertEquals(3, mock.requests.size)
                val target = provider(service, mock, type)
                send(service, imported.s("id"), obj("modelId" to str(target)))
                assertEquals("complete", last(done(service, imported.s("id"))).s("status"))
                assertEquals(results(mock.requests[2], type), results(mock.requests[3], type))
            }
        }
    }

    @Test fun restartAndImportOfPendingWriteNeverRestoreExecutableApproval() = fixture { home, root, store, service ->
        requireSecure(root)
        Mock { x, body, _ -> definitions(body, "openAI", true, false, false); sse(x, toolEvents("openAI", listOf(write("pending-backup", "never")))) }.use { mock ->
            val sid = session(service, provider(service, mock), project(service, root)); send(service, sid, scopes(true, false, false))
            val approval = pending(service, sid)
            val crash = Files.createDirectory(home.resolve("crash-copy"))
            synchronized(store) {
                for (name in listOf("workspace.json", "credentials.json")) if (Files.exists(store.directory.resolve(name)))
                    Files.copy(store.directory.resolve(name), crash.resolve(name))
            }
            DesktopService(Store(crash), token).use { recovered ->
                recovered.start(); val message = last(get(recovered, sid))
                assertEquals("interrupted", message.s("status")); assertEquals("interrupted", records(message).single().s("status"))
                assertFalse(get(recovered, sid).b("running")); decide(recovered, sid, approval, expected = 409)
            }
            val exported = api(service, "GET", "export").jsonObject
            api(service, "POST", "import", obj("data" to exported))
            val imported = api(service, "GET", "state").jsonObject.a("sessions").map { it.jsonObject }
                .single { it.s("id") != sid && it.a("messages").any { m -> m.jsonObject.a("toolInvocations").isNotEmpty() } }
            val restored = records(last(imported)).single()
            assertEquals("interrupted", restored.s("status")); assertTrue(restored.s("runId").isEmpty())
            decide(service, imported.s("id"), restored.patch(obj("runId" to str(approval.s("runId")))), expected = 409)
            assertFalse(Files.exists(root.resolve("note.txt"))); assertEquals(1, mock.requests.size); stop(service, sid)
        }
    }

    @Test fun malformedOuterRoutingIndexLocksAlwaysFallbackBeforeHostCommandApproval() {
        for (type in listOf("openAI", "gemini")) for (index in listOf<JsonElement?>(
            str("0"), str("invalid"), JsonNull, bool(true), num(1.5), obj(), JsonArray(emptyList()), null)) {
            fixture { _, root, _, service ->
                requireSecure(root)
                val call = command("routing-call", "printf forbidden > routing-side-effect.txt")
                val native = codec.parseToJsonElement(toolEvents(type, listOf(call)).first()).jsonObject
                val key = if (type == "gemini") "candidates" else "choices"
                val original = native.getValue(key).jsonArray.single().jsonObject
                val candidate = JsonObject(original.filterKeys { it != "index" } +
                    if (index == null) emptyMap() else mapOf("index" to index))
                val candidates = if (index == null) JsonArray(listOf(candidate, obj("index" to num(1))))
                    else JsonArray(listOf(candidate))
                val event = obj(key to candidates).toString()
                Mock { x, body, _ ->
                    definitions(body, type, write = false, command = true, read = false)
                    sse(x, listOf(event))
                }.use { bad ->
                    Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { fallback ->
                        val first = provider(service, bad, type); val second = provider(service, fallback)
                        val group = api(service, "POST", "collections/groups", obj("name" to str("No malformed host replay"),
                            "fallbackStrategy" to str("always"), "memberModelIds" to JsonArray(listOf(str(first), str(second)))))
                            .jsonObject.s("id")
                        val sid = session(service, "group:$group", project(service, root))
                        send(service, sid, scopes(write = false, command = true, read = false))
                        val finished = last(done(service, sid))
                        assertEquals("error", finished.s("status"), "$type must reject malformed outer index $index")
                        assertEquals(1, finished.a("attempts").size)
                        assertEquals(1, bad.requests.size)
                        assertTrue(fallback.requests.isEmpty(), "$type replayed observed host data to fallback")
                        assertTrue(finished.a("toolInvocations").isEmpty())
                        assertTrue(finished.a("toolTranscript").isEmpty())
                        assertFalse(Files.exists(root.resolve("routing-side-effect.txt")))
                    }
                }
            }
        }
    }

    @Test fun approvedHostEffectThenUpstreamFailureNeverFallsBackToSecondModel() = fixture { _, root, _, service ->
        requireSecure(root)
        Mock { x, body, hit ->
            definitions(body, "openAI", true, false, false)
            if (hit == 1) sse(x, toolEvents("openAI", listOf(write("effect", "only-once"))))
            else { x.sendResponseHeaders(503, -1) }
        }.use { first -> Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { second ->
            val one = provider(service, first); val two = provider(service, second)
            val group = api(service, "POST", "collections/groups", obj("name" to str("No host replay"), "fallbackStrategy" to str("always"),
                "memberModelIds" to JsonArray(listOf(str(one), str(two))))).jsonObject.s("id")
            val sid = session(service, "group:$group", project(service, root)); send(service, sid, scopes(true, false, false))
            decide(service, sid, pending(service, sid)); val finished = last(done(service, sid))
            assertEquals("error", finished.s("status")); assertEquals("only-once", Files.readString(root.resolve("note.txt")))
            assertEquals("complete", records(finished).single().s("status"))
            assertEquals(1, finished.a("attempts").size); assertEquals(2, first.requests.size); assertTrue(second.requests.isEmpty())
        } }
    }

    @Test fun commandsBoundTimeoutPipeDrainBothOutputStreamsAndStdinEofWithoutHoldingStore() {
        val commands = listOf(
            "if read input; then printf unexpected; else printf stdin-eof; fi",
            "head -c 70000 /dev/zero | tr '\\000' A; head -c 70000 /dev/zero | tr '\\000' B >&2",
            "printf before-timeout; sleep 3",
            "sleep 2 & printf before-drain; exit 0")
        for ((index, shell) in commands.withIndex()) fixture { _, root, _, service ->
            requireSecure(root)
            assumeTrue("These shell assertions are POSIX-only", !System.getProperty("os.name").startsWith("Windows", true))
            Mock { x, body, hit ->
                definitions(body, "openAI", false, true, false)
                sse(x, if (hit == 1) toolEvents("openAI", listOf(command("bounded-$index", shell, if (index >= 2) 1 else 3))) else textEvents("openAI"))
            }.use { mock ->
                val sid = session(service, provider(service, mock), project(service, root)); send(service, sid, scopes(false, true, false))
                val a = pending(service, sid); val started = System.nanoTime(); decide(service, sid, a)
                if (index == 2) {
                    await("Command never entered running state") { records(last(get(service, sid))).single().s("status") == "running" }
                    val probeStart = System.nanoTime()
                    assertEquals("dark", api(service, "PATCH", "settings", obj("theme" to str("dark"))).jsonObject.s("theme"))
                    assertTrue(System.nanoTime() - probeStart < TimeUnit.MILLISECONDS.toNanos(800), "Active command held Store lock")
                    assertTrue(get(service, sid).b("running"), "Probe must run while command is active")
                }
                val finished = last(done(service, sid)); val result = records(finished).single()["result"]!!.jsonObject
                assertEquals("complete", finished.s("status")); assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(7))
                when (index) {
                    0 -> { assertEquals("stdin-eof", result.s("stdout")); assertFalse(result.b("timedOut")) }
                    1 -> {
                        assertEquals("A".repeat(65536), result.s("stdout")); assertEquals("B".repeat(65536), result.s("stderr"))
                        assertTrue(result.b("stdoutTruncated")); assertTrue(result.b("stderrTruncated")); assertTrue(result.b("truncated")); assertFalse(result.b("timedOut"))
                    }
                    2 -> { assertTrue(result.b("timedOut")); assertEquals("before-timeout", result.s("stdout")) }
                    3 -> { assertTrue(result.b("timedOut")); assertEquals("before-drain", result.s("stdout")) }
                }
                assertEquals(2, mock.requests.size)
            }
        }
    }

    @Test fun concurrentFileAppearanceOrChangedReadHashNeverOverwritesNewerContent() {
        for (replace in listOf(false, true)) fixture { _, root, _, service ->
            requireSecure(root)
            val old = "read-version"; val newer = "concurrent-version-must-survive"
            if (replace) Files.writeString(root.resolve("note.txt"), old)
            Mock { x, body, hit ->
                definitions(body, "openAI", true, false, false)
                sse(x, if (hit == 1) toolEvents("openAI", listOf(write("precondition", "must-not-replace", if (replace) hash(old) else ""))) else textEvents("openAI"))
            }.use { mock ->
                val sid = session(service, provider(service, mock), project(service, root))
                send(service, sid, scopes(true, false, false)); val a = pending(service, sid)
                Files.writeString(root.resolve("note.txt"), newer)
                decide(service, sid, a)
                val finished = last(done(service, sid)); val invocation = records(finished).single()
                assertEquals("complete", finished.s("status")); assertEquals("error", invocation.s("status"))
                assertEquals("Approved host tool failed; effects may already have occurred; inspect the project before retrying", invocation.s("error"))
                assertEquals(newer, Files.readString(root.resolve("note.txt")))
                assertEquals(setOf("error"), codec.parseToJsonElement(results(mock.requests[1], "openAI").single()).jsonObject.keys)
                assertEquals(2, mock.requests.size)
            }
        }
    }
}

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
class SubagentToolServiceTest {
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
    private fun available(service: DesktopService, root: Path, parent: String): Boolean {
        if (secure(root)) return true
        api(service, "POST", "sessions/$parent/subagent-tools/preview", selection(), 503)
        assertTrue(get(service, parent).a("messages").isEmpty())
        assertTrue(api(service, "GET", "state").jsonObject.a("agentRuns").isEmpty())
        println("Secure directory identity unavailable; child preview fail-closed verified; local execution NOT exercised")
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

    private fun selection(local: Boolean = true, refs: JsonArray = JsonArray(emptyList())) = obj(
        "toolMode" to str("read_only"), "workspaceTools" to bool(local), "mcpRefs" to refs)
    private fun preview(service: DesktopService, parent: String, options: JsonObject = selection()) =
        api(service, "POST", "sessions/$parent/subagent-tools/preview", options).jsonObject
    private fun role(service: DesktopService) = api(service, "POST", "collections/agents", obj(
        "name" to str("Explicit analyst"), "systemPrompt" to str("ROLE_ONLY"))).jsonObject.s("id")
    private fun launchBody(role: String, options: JsonObject = obj(), requestId: String = id()) = obj(
        "agentId" to str(role), "task" to str("TASK_ONLY"), "requestId" to str(requestId)).patch(options)
    private fun launch(service: DesktopService, parent: String, body: JsonObject, expected: Int = 200) =
        api(service, "POST", "sessions/$parent/subagent-runs", body, expected).jsonObject
    private fun reviewed(preview: JsonObject) = JsonObject(preview.filterKeys { it in com.openminis.core.ExplicitSubagentToolPolicy.FIELDS })

    @Test fun threeProtocolsChildToolsUseExistingLoopAndEachCallRequiresSeparateApproval() {
        for (type in listOf("openAI", "anthropic", "gemini")) fixture { _, root, _, service ->
            Mock { x, _, hit -> sse(x, if (hit == 1) toolEvents(type, listOf(Call("read"), Call("list", "file_list", ""))) else textEvents(type)) }.use { mock ->
                val parent = session(service, provider(service, mock, type), project(service, root)); val role = role(service)
                if (!available(service, root, parent)) return@use
                val scope = preview(service, parent)
                assertEquals(parent, scope.s("parentSessionId")); assertEquals(root.toString(), scope.s("directory"))
                assertEquals(setOf("file_list", "file_read"), scope.a("toolNames").map { it.jsonPrimitive.content }.toSet())
                assertTrue(mock.requests.isEmpty())
                val run = launch(service, parent, launchBody(role, reviewed(scope))); val child = run.s("childSessionId")
                assertEquals("read-only-tools", run.s("capability"))
                assertEquals("read_only", last(get(service, child)).s("toolMode"))
                val first = pending(service, child)
                assertEquals(1, mock.requests.size); assertFalse(Files.exists(root.resolve("note.txt")))
                Files.writeString(root.resolve("note.txt"), "APPROVED_EXACT_DATA")
                decide(service, parent, first, expected = 409)
                decide(service, child, first.patch(obj("runId" to str("different-run"))), expected = 409)
                decide(service, child, first)
                val second = pending(service, child, 1); assertEquals(1, mock.requests.size)
                decide(service, child, first, expected = 409)
                decide(service, child, second)
                val result = last(done(service, child))
                assertEquals("complete", result.s("status")); assertEquals(2, mock.requests.size)
                assertEquals(listOf("complete", "complete"), result.a("toolInvocations").map { it.jsonObject.s("status") })
                assertTrue(results(mock.requests[1], type).first().contains("APPROVED_EXACT_DATA"))
                assertTrue(get(service, parent).a("messages").isEmpty())
                assertFalse(api(service, "GET", "state").toString().contains("allowedNames"))
            }
        }
    }

    @Test fun denyHasZeroReadsAndNoContentLeakAndStopRevokesOnceOnlyApproval() = fixture { _, root, _, service ->
        Files.writeString(root.resolve("note.txt"), "NEVER_READ_SECRET")
        Mock { x, _, hit -> sse(x, if (hit % 2 == 1) toolEvents("openAI", listOf(Call("read"))) else textEvents("openAI")) }.use { mock ->
            val parent = session(service, provider(service, mock), project(service, root)); val role = role(service)
            if (!available(service, root, parent)) return@use
            val options = reviewed(preview(service, parent))
            val first = launch(service, parent, launchBody(role, options)); val child = first.s("childSessionId")
            decide(service, child, pending(service, child), "deny")
            assertEquals("denied", last(done(service, child)).a("toolInvocations").single().jsonObject.s("status"))
            assertTrue(results(mock.requests[1], "openAI").single().contains("no file was accessed"))
            assertFalse(mock.requests.any { it.toString().contains("NEVER_READ_SECRET") })
            val second = launch(service, parent, launchBody(role, options)); val sid = second.s("childSessionId")
            val approval = pending(service, sid)
            api(service, "POST", "subagent-runs/${second.s("id")}/stop", obj())
            decide(service, sid, approval, expected = 409)
            val stopped = last(done(service, sid)); assertEquals("stopped", stopped.s("status"))
            assertEquals("cancelled", stopped.a("toolInvocations").single().jsonObject.s("status")); assertEquals(3, mock.requests.size)
            assertFalse(stopped.toString().contains("NEVER_READ_SECRET"))
        }
    }

    @Test fun mixedHostBatchIsRejectedAsAWholeBeforeAnyApproval() = fixture { _, root, _, service ->
        Mock { x, _, _ -> sse(x, toolEvents("openAI", listOf(Call("read"), Call("host", "shell_execute", arguments = obj("command" to str("echo forbidden")))))) }.use { mock ->
            val parent = session(service, provider(service, mock), project(service, root))
            if (!available(service, root, parent)) return@use
            val run = launch(service, parent, launchBody(role(service), reviewed(preview(service, parent))))
            val result = last(done(service, run.s("childSessionId")))
            assertEquals("error", result.s("status")); assertTrue(result.a("toolInvocations").isEmpty()); assertEquals(1, mock.requests.size)
        }
    }

    @Test fun directoryIdentityAndParentDriftRejectBeforeCommitButUnknownResultRetryReturnsHistory() = fixture { home, root, store, service ->
        Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { mock ->
            val pid = project(service, root); val parent = session(service, provider(service, mock), pid); val role = role(service)
            if (!available(service, root, parent)) return@use
            val scope = reviewed(preview(service, parent)); val body = launchBody(role, scope)
            val before = store.snapshot()
            Files.move(root, home.resolve("old-project")); Files.createDirectory(root)
            launch(service, parent, body, 409); assertEquals(before, store.snapshot()); assertTrue(mock.requests.isEmpty())
            val fresh = reviewed(preview(service, parent)); val retry = launchBody(role, fresh)
            val accepted = launch(service, parent, retry); done(service, accepted.s("childSessionId"))
            val alternate = Files.createDirectory(home.resolve("alternate"))
            api(service, "PATCH", "projects/$pid", obj("directory" to str(alternate.toString())))
            assertEquals(accepted.s("id"), launch(service, parent, retry).s("id")); assertEquals(1, mock.requests.size)
            launch(service, parent, retry.patch(obj("workspaceTools" to bool(false))), 400)
            launch(service, parent, retry.patch(obj("scopeRevision" to str("0".repeat(64)))), 409)
            val otherParent = session(service, get(service, parent).s("modelId"), pid)
            launch(service, otherParent, launchBody(role, fresh), 409)
        }
    }

    @Test fun strictOptionsRejectFalseHostContextAndUnreviewedScopeWithoutGhosts() = fixture { _, root, store, service ->
        Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { mock ->
            val parent = session(service, provider(service, mock), project(service, root)); val role = role(service)
            val before = store.snapshot()
            for (extra in listOf(obj("writeTools" to bool(false)), obj("commandTools" to bool(false)), obj("contextRefs" to JsonArray(emptyList())),
                obj("attachments" to JsonArray(emptyList())), obj("approved" to bool(false)), obj("toolMode" to str("approved")),
                obj("toolMode" to str("read_only")), selection(), selection().patch(obj("scopeRevision" to str("0".repeat(64)), "mcpRefs" to JsonNull)))) {
                launch(service, parent, launchBody(role, extra), 400); assertEquals(before, store.snapshot())
            }
            api(service, "POST", "sessions/$parent/subagent-tools/preview", selection().patch(obj("scopeRevision" to str("0".repeat(64)))), 400)
            assertTrue(mock.requests.isEmpty())
        }
    }

    @Test fun mcpOnlyScopeDriftAndApprovalDenialNeverConnectBeforeConsent() = fixture { _, root, store, service ->
        Mock { x, _, _ -> x.sendResponseHeaders(500, -1) }.use { remote ->
            val server = api(service, "POST", "collections/mcp", obj("name" to str("Reviewed MCP"), "enabled" to bool(true),
                "transport" to str("streamable-http"), "url" to str("http://${InetAddress.getLoopbackAddress().hostAddress}:${remote.port}/mcp"))).jsonObject
            val refs = api(service, "POST", "mcp/resources/preview", obj("serverIds" to JsonArray(listOf(str(server.s("id")))))).jsonObject
                .a("servers").map { it.jsonObject }.map { obj("id" to str(it.s("id")), "revision" to str(it.s("revision"))) }
            val selected = selection(false, JsonArray(refs))
            Mock { x, _, hit -> sse(x, if (hit == 1) toolEvents("openAI", listOf(Call("mcp", "mcp_resources_list", arguments = obj("serverId" to str(server.s("id")))))) else textEvents("openAI")) }.use { mock ->
                val parent = session(service, provider(service, mock), project(service, root)); val role = role(service)
                val scope = reviewed(preview(service, parent, selected)); val before = store.snapshot()
                assertTrue(remote.requests.isEmpty()); assertTrue(mock.requests.isEmpty())
                api(service, "PATCH", "collections/mcp/${server.s("id")}", obj("name" to str("Changed")))
                val changed = store.snapshot(); launch(service, parent, launchBody(role, scope), 409); assertEquals(changed, store.snapshot())
                assertEquals(before.a("agentRuns"), store.snapshot().a("agentRuns")); assertTrue(remote.requests.isEmpty())
                val options = reviewed(preview(service, parent, selection(false, JsonArray(api(service, "POST", "mcp/resources/preview",
                    obj("serverIds" to JsonArray(listOf(str(server.s("id")))))).jsonObject.a("servers").map { it.jsonObject }.map {
                        obj("id" to str(it.s("id")), "revision" to str(it.s("revision"))) }))))
                val body = launchBody(role, options); val run = launch(service, parent, body); val child = run.s("childSessionId")
                val approval = pending(service, child); assertTrue(remote.requests.isEmpty())
                assertEquals(setOf("mcp_resources_list", "mcp_resource_read"), mock.requests.single().a("tools").map { it.jsonObject["function"]!!.jsonObject.s("name") }.toSet())
                decide(service, child, approval, "deny"); done(service, child)
                assertTrue(remote.requests.isEmpty()); assertTrue(results(mock.requests[1], "openAI").single().contains("no MCP server was accessed"))
                api(service, "PATCH", "collections/mcp/${server.s("id")}", obj("enabled" to bool(false)))
                assertEquals(run.s("id"), launch(service, parent, body).s("id")); assertEquals(2, mock.requests.size)
            }
        }
    }

    @Test fun pendingRestartAndCrossChildRunApprovalNeverRestoreAuthority() = fixture { home, root, store, service ->
        Mock { x, _, _ -> sse(x, toolEvents("openAI", listOf(Call("pending")))) }.use { mock ->
            val parent = session(service, provider(service, mock), project(service, root)); val role = role(service)
            if (!available(service, root, parent)) return@use
            val options = reviewed(preview(service, parent))
            val first = launch(service, parent, launchBody(role, options)); val firstChild = first.s("childSessionId")
            val approval = pending(service, firstChild)
            val second = launch(service, parent, launchBody(role, options)); val secondChild = second.s("childSessionId")
            val other = pending(service, secondChild)
            decide(service, secondChild, approval, expected = 409)
            decide(service, firstChild, approval.patch(obj("runId" to str(other.s("runId")))), expected = 409)
            val crash = Files.createDirectory(home.resolve("crash"))
            synchronized(store) { listOf("workspace.json", "credentials.json").forEach { name ->
                if (Files.exists(store.directory.resolve(name))) Files.copy(store.directory.resolve(name), crash.resolve(name))
            } }
            DesktopService(Store(crash), token).use { recovered ->
                recovered.start(); assertEquals("interrupted", last(get(recovered, firstChild)).s("status"))
                assertEquals("interrupted", last(get(recovered, firstChild)).a("toolInvocations").single().jsonObject.s("status"))
                decide(recovered, firstChild, approval, expected = 409)
                api(recovered, "POST", "sessions/$firstChild/messages", obj("content" to str("resume")), 409)
                assertEquals(2, mock.requests.size)
            }
            for (run in listOf(first, second)) { api(service, "POST", "subagent-runs/${run.s("id")}/stop", obj()); done(service, run.s("childSessionId")) }
        }
    }

    @Test fun pendingChildRechecksParentProjectAndDirectoryIdentityBeforeApproval() {
        for (change in listOf("parent", "directory")) fixture { home, root, _, service ->
            Mock { x, _, _ -> sse(x, toolEvents("openAI", listOf(Call("drift")))) }.use { mock ->
                val parent = session(service, provider(service, mock), project(service, root)); val role = role(service)
                if (!available(service, root, parent)) return@use
                val run = launch(service, parent, launchBody(role, reviewed(preview(service, parent)))); val child = run.s("childSessionId")
                val approval = pending(service, child)
                if (change == "parent") api(service, "PATCH", "sessions/$parent", obj("projectId" to str(project(service, Files.createDirectory(home.resolve("other"))))))
                else { Files.move(root, home.resolve("old-root")); Files.createDirectory(root); Files.writeString(root.resolve("note.txt"), "REPLACEMENT_MUST_NOT_READ") }
                decide(service, child, approval, expected = 409); assertEquals(1, mock.requests.size)
                api(service, "POST", "subagent-runs/${run.s("id")}/stop", obj()); done(service, child)
                assertFalse(mock.requests.any { it.toString().contains("REPLACEMENT_MUST_NOT_READ") })
            }
        }
    }

    @Test fun childBudgetPausesDuringHumanApprovalBeyondExecutionTimeout() = fixture { _, root, _, service ->
        Mock { x, _, hit -> sse(x, if (hit == 1) toolEvents("openAI", listOf(Call("wait", "file_list", ""))) else textEvents("openAI")) }.use { mock ->
            val parent = session(service, provider(service, mock), project(service, root)); val role = role(service)
            if (!available(service, root, parent)) return@use
            val run = launch(service, parent, launchBody(role, reviewed(preview(service, parent))).patch(obj("timeoutSeconds" to num(1))))
            val child = run.s("childSessionId"); val approval = pending(service, child)
            val before = api(service, "GET", "subagent-runs/${run.s("id")}").jsonObject["remainingMillis"]!!.jsonPrimitive.long
            Thread.sleep(1200)
            val after = api(service, "GET", "subagent-runs/${run.s("id")}").jsonObject
            assertEquals("running", after.s("status")); assertEquals(before, after["remainingMillis"]!!.jsonPrimitive.long)
            decide(service, child, approval, "deny"); assertEquals("complete", last(done(service, child)).s("status"))
        }
    }

    @Test fun defaultChildRemainsOnlyTaskAndRoleWithoutSoulParentHistoryOrTools() = fixture { _, root, store, service ->
        Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { mock ->
            val parent = session(service, provider(service, mock), project(service, root)); val role = role(service)
            api(service, "PATCH", "settings", obj("soul" to str("GLOBAL_SOUL_MUST_NOT_INHERIT")))
            synchronized(store) { store.put("sessions", store.find("sessions", parent).patch(obj("messages" to JsonArray(listOf(
                obj("id" to str(id()), "role" to str("user"), "content" to str("PARENT_PRIVATE_HISTORY"), "status" to str("complete"))))))); store.save() }
            val run = launch(service, parent, launchBody(role)); val child = run.s("childSessionId"); done(service, child)
            assertEquals("text-only", run.s("capability")); assertFalse("toolMode" in last(get(service, child)))
            assertEquals(listOf("ROLE_ONLY", "TASK_ONLY"), mock.requests.single().a("messages").map { it.jsonObject.s("content") })
            assertFalse("tools" in mock.requests.single()); assertFalse(mock.requests.single().toString().contains("PARENT_PRIVATE_HISTORY"))
            api(service, "POST", "sessions/$child/subagent-tools/preview", selection(), 409)
            api(service, "POST", "sessions/$child/messages", obj("content" to str("resume")), 409)
        }
    }
}

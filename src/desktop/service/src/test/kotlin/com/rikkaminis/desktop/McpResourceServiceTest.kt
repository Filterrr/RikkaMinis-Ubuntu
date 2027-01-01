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
class McpResourceServiceTest {
    private val token = "mcp-resource-local-test-token-123456"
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
    private fun fixture(block: (Store, DesktopService) -> Unit) {
        val home = Files.createTempDirectory("mcp-resource-service-").toRealPath()
        try {
            val store = Store(home.resolve("data"))
            DesktopService(store, token).use { service -> service.start(); block(store, service) }
        } finally { Files.walk(home).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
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


    private val listTool = "mcp_resources_list"
    private val readTool = "mcp_resource_read"
    private val exactText = "\nremote <script>not executed</script> 中文\r\nsecond line\n"
    private fun mcpUrl(mock: Mock): String {
        val host = InetAddress.getLoopbackAddress().hostAddress
        return "http://${if (':' in host) "[$host]" else host}:${mock.port}/mcp"
    }
    private fun configuration(service: DesktopService, mock: Mock, extra: JsonObject = obj()): JsonObject =
        api(service, "POST", "collections/mcp", obj("name" to str("Loopback resources"),
            "transport" to str("streamable-http"), "url" to str(mcpUrl(mock)), "enabled" to bool(true),
            "args" to JsonArray(emptyList())).patch(extra)).jsonObject
    private fun preview(service: DesktopService, id: String): JsonObject = api(service, "POST", "mcp/resources/preview",
        obj("serverIds" to JsonArray(listOf(str(id))))).jsonObject.a("servers").single().jsonObject
    private fun selection(binding: JsonObject): JsonObject = obj("toolMode" to str("read_only"), "workspaceTools" to bool(false),
        "mcpRefs" to JsonArray(listOf(obj("id" to str(binding.s("id")), "revision" to str(binding.s("revision"))))))
    private fun call(id: String, serverId: String, read: Boolean = false) = Call(id, if (read) readTool else listTool,
        arguments = if (read) obj("serverId" to str(serverId), "uri" to str("test://item")) else obj("serverId" to str(serverId)))
    private fun rpc(x: HttpExchange, body: JsonObject, result: JsonObject) {
        val bytes = obj("jsonrpc" to str("2.0"), "id" to body["id"]!!, "result" to result).toString().toByteArray(Charsets.UTF_8)
        x.responseHeaders.set("Content-Type", "application/json")
        x.sendResponseHeaders(200, bytes.size.toLong()); x.responseBody.use { it.write(bytes) }
    }
    private fun resourceReply(x: HttpExchange, body: JsonObject, version: String = "2025-03-26", opaqueServerId: String = "") {
        when (body.s("method")) {
            "initialize" -> rpc(x, body, obj("protocolVersion" to str(version), "capabilities" to obj("resources" to obj()),
                "serverInfo" to obj("name" to str("mock-resource-server"), "version" to str("1"))))
            "notifications/initialized" -> { assertFalse("id" in body); x.sendResponseHeaders(202, -1) }
            "resources/list" -> rpc(x, body, obj("resources" to JsonArray(listOf(obj("uri" to str("test://item"),
                "name" to str("item"), "description" to str("opaque serverId=$opaqueServerId"), "mimeType" to str("text/plain"))))))
            "resources/read" -> {
                assertEquals("test://item", body["params"]!!.jsonObject.s("uri"))
                rpc(x, body, obj("contents" to JsonArray(listOf(obj("uri" to str("test://item"),
                    "mimeType" to str("text/plain"), "text" to str(exactText + opaqueServerId))))))
            }
            else -> fail("Unexpected MCP method ${body.s("method")}")
        }
    }
    private fun methods(mock: Mock) = mock.requests.map { it.s("method") }
    private fun noAuthority(record: JsonObject) {
        assertEquals("", record.s("endpoint")); assertEquals("", record.s("runId")); assertEquals("", record.s("directory"))
        assertFalse(record.s("status") in setOf("pending", "approved", "running"))
    }

    @Test fun threeProtocolsMcpOnlyListReadApprovalExactTextHistoryAndPortableBackup() {
        for (type in listOf("openAI", "anthropic", "gemini")) fixture { _, service ->
            var serverId = ""
            Mock { x, body, _ -> resourceReply(x, body, if (type == "anthropic") "2025-06-18" else "2025-03-26", serverId) }.use { remote ->
                val row = configuration(service, remote); serverId = row.s("id")
                val binding = preview(service, serverId)
                assertEquals(setOf("id", "name", "url", "revision"), binding.keys)
                assertEquals(row.s("name"), binding.s("name")); assertEquals(mcpUrl(remote), binding.s("url"))
                assertTrue(binding.s("revision").isNotBlank()); assertEquals(binding, preview(service, serverId))
                assertTrue(remote.requests.isEmpty(), "Saving/previewing configuration must not connect")
                Mock { x, _, hit -> sse(x, if (hit == 1) toolEvents(type, listOf(call("list", serverId), call("read", serverId, true))) else textEvents(type)) }.use { model ->
                    // An explicit empty project proves this is MCP-only, not accidental workspace permission.
                    val sid = session(service, provider(service, model, type), "")
                    send(service, sid, selection(binding))
                    val first = pending(service, sid)
                    assertTrue(remote.requests.isEmpty(), "No initialize before the first approval")
                    assertEquals(listTool, first.s("name")); assertEquals(serverId, first.s("serverId"))
                    assertEquals(row.s("name"), first.s("serverName")); assertEquals(mcpUrl(remote), first.s("endpoint"))
                    assertEquals(obj("serverId" to str(serverId)), first["arguments"])
                    assertFalse(model.requests.single().toString().contains("file_read"))
                    assertTrue(model.requests.single().toString().contains(listTool)); assertTrue(model.requests.single().toString().contains(readTool))
                    decide(service, sid, first)
                    val second = pending(service, sid, 1)
                    assertEquals(listOf("initialize", "notifications/initialized", "resources/list"), methods(remote))
                    assertEquals(readTool, second.s("name")); assertEquals(mcpUrl(remote), second.s("endpoint"))
                    assertEquals(obj("serverId" to str(serverId), "uri" to str("test://item")), second["arguments"])
                    assertEquals(1, model.requests.size, "Resource results must wait for the whole approved batch")
                    decide(service, sid, second)
                    val completed = last(done(service, sid))
                    assertEquals("complete", completed.s("status"))
                    assertEquals(listOf("initialize", "notifications/initialized", "resources/list", "initialize", "notifications/initialized", "resources/read"), methods(remote))
                    assertEquals(listOf("complete", "complete"), completed.a("toolInvocations").map { it.jsonObject.s("status") })
                    val sent = results(model.requests[1], type)
                    assertEquals(2, sent.size)
                    val readResult = codec.parseToJsonElement(sent[1]).jsonObject
                    assertEquals(exactText + serverId, readResult.a("contents").single().jsonObject.s("text"))
                    assertEquals(readResult, completed.a("toolInvocations")[1].jsonObject["result"])
                    assertEquals(4, completed.a("toolTranscript").size)
                    send(service, sid, obj())
                    assertEquals("complete", last(done(service, sid)).s("status"))
                    assertFalse("tools" in model.requests[2]); assertEquals(sent, results(model.requests[2], type))
                    assertEquals(6, remote.requests.size, "The next text-only turn must not contact MCP")
                    if (type == "gemini") assertTrue(model.requests[2].toString().contains("opaque-local-signature"))

                    val exported = api(service, "GET", "export").jsonObject
                    val portable = exported["state"]!!.jsonObject.a("sessions").single { it.jsonObject.s("id") == sid }.jsonObject
                        .a("messages").map { it.jsonObject }.single { "toolTranscript" in it }
                    assertEquals(completed["toolTranscript"], portable["toolTranscript"])
                    portable.a("toolInvocations").forEach { value ->
                        val record = value.jsonObject; noAuthority(record)
                        assertEquals(serverId, record.s("serverId")); assertEquals(serverId, record["arguments"]!!.jsonObject.s("serverId"))
                    }
                    assertEquals(readResult, portable.a("toolInvocations")[1].jsonObject["result"])
                    api(service, "POST", "import", obj("data" to exported))
                    val state = api(service, "GET", "state").jsonObject
                    val imported = state.a("sessions").map { it.jsonObject }.single {
                        it.s("id") != sid && it.a("messages").any { message -> "toolTranscript" in message.jsonObject }
                    }
                    val importedMessage = imported.a("messages").map { it.jsonObject }.single { "toolTranscript" in it }
                    assertEquals(completed["toolTranscript"], importedMessage["toolTranscript"])
                    importedMessage.a("toolInvocations").forEach { value ->
                        noAuthority(value.jsonObject); assertEquals(serverId, value.jsonObject.s("serverId"))
                        assertEquals(serverId, value.jsonObject["arguments"]!!.jsonObject.s("serverId"))
                    }
                    assertEquals(readResult, importedMessage.a("toolInvocations")[1].jsonObject["result"])
                    val restoredRow = api(service, "GET", "collections/mcp").jsonArray.map { it.jsonObject }.single { it.s("id") != serverId }
                    assertFalse(restoredRow.b("enabled"), "Imported MCP config must be disabled")
                    assertNotEquals(serverId, restoredRow.s("id"), "History's opaque id must not become the new binding id")
                    val restoredApproval = importedMessage.a("toolInvocations")[0].jsonObject
                    decide(service, imported.s("id"), restoredApproval.patch(obj("runId" to str(first.s("runId")))), expected = 409)
                    assertEquals(6, remote.requests.size); assertEquals(3, model.requests.size)
                    val restoredTarget = provider(service, model, type)
                    send(service, imported.s("id"), obj("modelId" to str(restoredTarget)))
                    assertEquals("complete", last(done(service, imported.s("id"))).s("status"))
                    assertFalse("tools" in model.requests[3]); assertEquals(sent, results(model.requests[3], type))
                    assertEquals(6, remote.requests.size)
                }
            }
        }
    }

    @Test fun denyAndExactDecisionIdentityNeverGrantReusableAuthority() = fixture { _, service ->
        Mock { x, body, _ -> resourceReply(x, body) }.use { remote ->
            val binding = preview(service, configuration(service, remote).s("id"))
            Mock { x, _, hit -> sse(x, if (hit == 1) toolEvents("openAI", listOf(call("denied", binding.s("id")))) else textEvents("openAI")) }.use { model ->
                val target = provider(service, model); val sid = session(service, target, "")
                send(service, sid, selection(binding)); val approval = pending(service, sid)
                val path = "sessions/$sid/tool-approvals/${approval.s("id")}/decision"
                for (body in listOf(obj(), obj("decision" to str("approve")), obj("runId" to str(approval.s("runId"))),
                    obj("decision" to str("approve"), "runId" to str(approval.s("runId")), "serverId" to str(binding.s("id"))))) {
                    api(service, "POST", path, body, 400)
                }
                decide(service, sid, approval.patch(obj("runId" to str("wrong-run"))), expected = 409)
                decide(service, session(service, target, ""), approval, expected = 409)
                assertTrue(remote.requests.isEmpty())
                decide(service, sid, approval, "deny")
                val completed = last(done(service, sid))
                assertEquals("denied", completed.a("toolInvocations").single().jsonObject.s("status"))
                assertTrue(results(model.requests[1], "openAI").single().contains("no MCP server was accessed"))
                decide(service, sid, approval, expected = 409)
                assertTrue(remote.requests.isEmpty()); assertEquals(2, model.requests.size)
            }
        }
    }

    @Test fun admissionRejectsMissingConfirmationStaleUnknownAndOffRefsBeforeSaving() = fixture { store, service ->
        Mock { x, body, _ -> resourceReply(x, body) }.use { remote ->
            val row = configuration(service, remote); val binding = preview(service, row.s("id"))
            Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { model ->
                val sid = session(service, provider(service, model), "")
                fun refs(vararg values: JsonObject) = obj("mcpRefs" to JsonArray(values.toList()))
                val invalid = listOf(
                    selection(binding).patch(obj("toolMode" to str("off"))) to 400,
                    obj("mcpRefs" to selection(binding)["mcpRefs"]!!) to 400,
                    obj("toolMode" to str("read_only"), "workspaceTools" to bool(false)) to 400,
                    selection(binding).patch(refs()) to 400,
                    selection(binding).patch(refs(obj("id" to str(row.s("id"))))) to 400,
                    selection(binding).patch(refs(obj("id" to str(row.s("id")), "revision" to str("stale")))) to 400,
                    selection(binding).patch(refs(obj("id" to str(row.s("id")), "revision" to str("0".repeat(64))))) to 409,
                    selection(binding).patch(refs(obj("id" to str("unknown"), "revision" to str(binding.s("revision"))))) to 409,
                )
                for ((body, expected) in invalid) {
                    val before = store.snapshot(); send(service, sid, body, expected)
                    assertEquals(before, store.snapshot()); assertTrue(get(service, sid).a("messages").isEmpty())
                }
                assertTrue(remote.requests.isEmpty()); assertTrue(model.requests.isEmpty())
                send(service, sid, obj()); assertEquals("complete", last(done(service, sid)).s("status"))
                assertFalse("tools" in model.requests.single()); assertTrue(remote.requests.isEmpty())
            }
        }
    }

    @Test fun disabledStdioAndLegacySseConfigurationsCannotBePreviewedOrBound() = fixture { store, service ->
        Mock { x, body, _ -> resourceReply(x, body) }.use { remote ->
            Mock { x, _, _ -> sse(x, textEvents("openAI")) }.use { model ->
                val sid = session(service, provider(service, model), "")
                for (extra in listOf(obj("enabled" to bool(false)), obj("transport" to str("stdio"), "command" to str("must-not-launch")),
                    obj("transport" to str("sse")))) {
                    val row = configuration(service, remote, extra)
                    val before = store.snapshot()
                    api(service, "POST", "mcp/resources/preview", obj("serverIds" to JsonArray(listOf(str(row.s("id"))))), 400)
                    send(service, sid, selection(row.patch(obj("revision" to str("not-confirmed")))), 400)
                    assertEquals(before, store.snapshot())
                }
                assertTrue(remote.requests.isEmpty()); assertTrue(model.requests.isEmpty())
            }
        }
    }

    @Test fun malformedOrMixedModelBatchesFailBeforeFirstApprovalAndFirstNetworkCall() {
        for (case in listOf("unknown-server", "second-invalid", "extra-key", "missing-uri", "local-not-selected")) fixture { _, service ->
            Mock { x, body, _ -> resourceReply(x, body) }.use { remote ->
                val binding = preview(service, configuration(service, remote).s("id")); val id = binding.s("id")
                val batch = when (case) {
                    "unknown-server" -> listOf(call("bad", "unknown"))
                    "second-invalid" -> listOf(call("first-valid", id), call("second-invalid", "unknown", true))
                    "extra-key" -> listOf(Call("bad", readTool, arguments = obj("serverId" to str(id), "uri" to str("test://item"), "extra" to str("no"))))
                    "missing-uri" -> listOf(Call("bad", readTool, arguments = obj("serverId" to str(id))))
                    else -> listOf(Call("bad", "file_read", arguments = obj("path" to str("note.txt"))))
                }
                Mock { x, _, _ -> sse(x, toolEvents("openAI", batch)) }.use { model ->
                    val sid = session(service, provider(service, model), "")
                    send(service, sid, selection(binding)); val completed = last(done(service, sid))
                    assertEquals("error", completed.s("status"), case); assertTrue(completed.a("toolInvocations").isEmpty(), case)
                    assertTrue(remote.requests.isEmpty(), case); assertEquals(1, model.requests.size, case)
                }
            }
        }
    }

    @Test fun configChangeOrDeletionWhilePendingRejectsApprovalWithoutConnecting() {
        for (change in listOf("rename", "disable", "endpoint", "delete")) fixture { _, service ->
            Mock { x, body, _ -> resourceReply(x, body) }.use { remote ->
                val row = configuration(service, remote); val binding = preview(service, row.s("id"))
                Mock { x, _, _ -> sse(x, toolEvents("openAI", listOf(call("pending-change", row.s("id"))))) }.use { model ->
                    val sid = session(service, provider(service, model), "")
                    send(service, sid, selection(binding)); val approval = pending(service, sid)
                    val path = "collections/mcp/${row.s("id")}"
                    if (change == "delete") api(service, "DELETE", path) else api(service, "PATCH", path, when (change) {
                        "rename" -> obj("name" to str("Changed after confirmation"))
                        "disable" -> obj("enabled" to bool(false))
                        else -> obj("url" to str(mcpUrl(remote) + "/changed"))
                    })
                    // A changed frozen binding is a conflict; no replacement authorization is inferred.
                    decide(service, sid, approval, expected = 409)
                    assertTrue(remote.requests.isEmpty(), change); assertEquals(1, model.requests.size)
                    api(service, "POST", "sessions/$sid/stop", obj())
                    assertEquals("stopped", last(done(service, sid)).s("status"))
                    decide(service, sid, approval, expected = 409)
                    assertTrue(remote.requests.isEmpty(), change)
                }
            }
        }
    }

    @Test fun stopPendingApprovalAndNewRunCannotReuseTheOldIdentity() = fixture { _, service ->
        Mock { x, body, _ -> resourceReply(x, body) }.use { remote ->
            val binding = preview(service, configuration(service, remote).s("id"))
            Mock { x, _, hit -> sse(x, toolEvents("openAI", listOf(call("stop-$hit", binding.s("id"))))) }.use { model ->
                val sid = session(service, provider(service, model), "")
                send(service, sid, selection(binding)); val old = pending(service, sid)
                api(service, "POST", "sessions/$sid/stop", obj())
                val stopped = last(done(service, sid))
                assertEquals("stopped", stopped.s("status")); assertEquals("cancelled", stopped.a("toolInvocations").single().jsonObject.s("status"))
                decide(service, sid, old, expected = 409)
                send(service, sid, selection(binding)); val next = pending(service, sid)
                assertNotEquals(old.s("runId"), next.s("runId")); assertNotEquals(old.s("id"), next.s("id"))
                decide(service, sid, old, expected = 409)
                decide(service, sid, next.patch(obj("runId" to str(old.s("runId")))), expected = 409)
                api(service, "POST", "sessions/$sid/stop", obj()); done(service, sid)
                decide(service, sid, next, expected = 409)
                assertTrue(remote.requests.isEmpty()); assertEquals(2, model.requests.size)
            }
        }
    }

    @Test fun stopWhileInitializeIsBlockedReturnsPromptlyAndForbidsInitializedAndResourceRequest() = fixture { _, service ->
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val handlerFinished = CountDownLatch(1)
        Mock { x, body, _ ->
            if (body.s("method") == "initialize") {
                entered.countDown()
                try {
                    assertTrue(release.await(8, TimeUnit.SECONDS), "Test did not release initialize")
                    try { resourceReply(x, body) } catch (_: java.io.IOException) { /* Stop can close the socket. */ }
                } finally { handlerFinished.countDown() }
            } else resourceReply(x, body)
        }.use { remote ->
            try {
                val binding = preview(service, configuration(service, remote).s("id"))
                Mock { x, _, _ -> sse(x, toolEvents("openAI", listOf(call("blocked-init", binding.s("id"))))) }.use { model ->
                    val sid = session(service, provider(service, model), "")
                    send(service, sid, selection(binding)); val approval = pending(service, sid)
                    assertTrue(remote.requests.isEmpty()); decide(service, sid, approval)
                    assertTrue(entered.await(5, TimeUnit.SECONDS), "MCP initialize never reached mock")
                    assertEquals(listOf("initialize"), methods(remote))
                    val started = System.nanoTime()
                    api(service, "POST", "sessions/$sid/stop", obj())
                    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    assertTrue(elapsedMs < 2000, "Stop waited for blocked remote initialize: ${elapsedMs}ms")
                    decide(service, sid, approval, expected = 409)
                    val stopped = last(done(service, sid))
                    assertEquals("stopped", stopped.s("status")); assertEquals("cancelled", stopped.a("toolInvocations").single().jsonObject.s("status"))
                    release.countDown(); assertTrue(handlerFinished.await(3, TimeUnit.SECONDS))
                    // The worker is already terminal; release cannot admit its next HTTP submission.
                    assertEquals(listOf("initialize"), methods(remote)); assertEquals(1, model.requests.size)
                }
            } finally { release.countDown() }
        }
    }

    @Test fun resourceReadHistoryAcceptsTwoExactKeysButRejectsDuplicateAndExtraKeys() {
        fun transcript(arguments: String): JsonArray = JsonArray(listOf(
            obj("role" to str("assistant"), "content" to str(""), "tool_calls" to JsonArray(listOf(
                obj("id" to str("history-read"), "type" to str("function"), "function" to obj("name" to str(readTool), "arguments" to str(arguments)))))),
            obj("role" to str("tool"), "tool_call_id" to str("history-read"), "name" to str(readTool), "content" to str(obj("contents" to JsonArray(emptyList())).toString())),
            obj("role" to str("assistant"), "content" to str("Historical result"))))
        val good = transcript("""{"serverId":"opaque:old-id","uri":"test://item"}""")
        assertEquals(good, ToolHistory.validatedTranscript(good))
        for (raw in listOf(
            """{"serverId":"other","serverId":"opaque:old-id","uri":"test://item"}""",
            """{"serverId":"opaque:old-id","uri":"test://first","uri":"test://item"}""",
            """{"serverId":"opaque:old-id","uri":"test://item","extra":"not-authorized"}"""
        )) assertFailsWith<ApiError>("Malformed historical arguments were accepted: $raw") { ToolHistory.validatedTranscript(transcript(raw)) }
    }
}

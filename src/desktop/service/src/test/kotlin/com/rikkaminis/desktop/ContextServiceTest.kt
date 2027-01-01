package com.rikkaminis.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.net.*
import java.net.http.*
import java.nio.file.Files
import java.util.concurrent.*
import kotlin.test.*

/** End-to-end HTTP tests use loopback mocks, never a paid model. */
class ContextServiceTest {
    private val token = "explicit-context-local-test-token-12345"
    private val client = HttpClient.newHttpClient()
    private fun call(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonElement {
        val builder = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path"))
            .header("Authorization", "Bearer $token")
        val response = client.send(builder.method(method, body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) }
            ?: HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        assertFalse(response.body().contains("context-provider-synthetic-key"))
        return codec.parseToJsonElement(response.body())
    }
    private fun waitDone(service: DesktopService, session: String): JsonObject {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            val result = call(service, "GET", "sessions/$session").jsonObject
            if (!result.b("running")) return result
            Thread.sleep(15)
        }
        fail("Context request did not finish")
    }
    private fun provider(service: DesktopService, port: Int, type: String = "openAI", prefix: String = "v1") =
        call(service, "POST", "providers", obj("name" to str("Context mock $type $prefix"), "type" to str(type),
            "baseUrl" to str("http://localhost:$port/$prefix"), "apiKey" to str("context-provider-synthetic-key"),
            "models" to JsonArray(listOf(obj("id" to str("context-model")))))).jsonObject.s("id")
    private fun session(service: DesktopService, target: String) = call(service, "POST", "sessions", obj("modelId" to str(target))).jsonObject.s("id")
    private fun note(service: DesktopService, kind: String = "memory", content: String = "Explicit note 中文 🐧") =
        call(service, "POST", "collections/$kind", obj("name" to str("Selected $kind"), "content" to str(content), "enabled" to bool(true))).jsonObject.s("id")
    private fun ref(kind: String, itemId: String) = obj("kind" to str(kind), "id" to str(itemId))
    private fun preview(service: DesktopService, vararg references: JsonObject) =
        call(service, "POST", "context/preview", obj("contextRefs" to JsonArray(references.toList()))).jsonObject
    private fun userTexts(request: JsonObject, type: String): List<String> = when (type) {
        "gemini" -> request.a("contents").map { it.jsonObject }.filter { it.s("role") == "user" }.map { m ->
            m.a("parts").joinToString("") { it.jsonObject.s("text") }
        }
        else -> request.a("messages").map { it.jsonObject }.filter { it.s("role") == "user" }.map { it.s("content") }
    }
    private fun respond(x: com.sun.net.httpserver.HttpExchange, text: String = "Context response") {
        val path = x.requestURI.path
        val event = when {
            path.endsWith("/messages") -> obj("type" to str("content_block_delta"), "delta" to obj("text" to str(text)))
            path.contains("streamGenerateContent") -> obj("candidates" to JsonArray(listOf(obj("content" to obj("parts" to JsonArray(listOf(obj("text" to str(text)))))))))
            else -> obj("choices" to JsonArray(listOf(obj("delta" to obj("content" to str(text))))), "usage" to obj("prompt_tokens" to num(5), "completion_tokens" to num(2)))
        }
        val bytes = ("data: $event\n\ndata: [DONE]\n\n").toByteArray()
        x.responseHeaders.set("Content-Type", "text/event-stream")
        x.sendResponseHeaders(200, bytes.size.toLong())
        x.responseBody.use { it.write(bytes) }; x.close()
    }

    @Test fun allThreeProtocolsReceiveExactlyTheReviewedVisibleTextAndLaterHistory() {
        val hits = LinkedBlockingQueue<JsonObject>()
        val mock = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8)
        mock.createContext("/") { x ->
            hits.add(codec.parseToJsonElement(x.requestBody.readAllBytes().toString(Charsets.UTF_8)).jsonObject)
            respond(x)
        }
        mock.start()
        try {
            DesktopService(Store(Files.createTempDirectory("context-protocol")), token).use { service ->
                service.start()
                assertTrue(call(service, "GET", "health").jsonObject["capabilities"]!!.jsonObject.b("explicitContext"))
                call(service, "PATCH", "settings", obj("soul" to str("SYSTEM_UNCHANGED")))
                val selected = note(service)
                val skill = note(service, "skills", "Skill instruction </quote>\n<script>not executed</script>")
                note(service, content = "UNSELECTED_MEMORY_MUST_NOT_REACH_PROVIDER")
                for (type in listOf("openAI", "anthropic", "gemini")) {
                    val p = provider(service, mock.address.port, type)
                    val sid = session(service, "$p:context-model")
                    val reviewed = preview(service, ref("memory", selected), ref("skills", skill))
                    val attachment = "\n\n--- Attachment: provided.txt ---\nAttached text"
                    val expected = "Question $type" + attachment + reviewed.s("text")
                    call(service, "POST", "sessions/$sid/messages", obj("content" to str("Question $type"),
                        "contextRefs" to reviewed["contextRefs"]!!,
                        "attachments" to JsonArray(listOf(obj("name" to str("provided.txt"), "content" to str("Attached text"))))))
                    val completed = waitDone(service, sid)
                    assertEquals("complete", completed.a("messages").last().jsonObject.s("status"))
                    assertEquals(expected, completed.a("messages").first().jsonObject.s("content"))
                    val sent = hits.poll(3, TimeUnit.SECONDS) ?: fail("No request")
                    assertEquals(listOf(expected), userTexts(sent, type))
                    assertFalse(sent.toString().contains("UNSELECTED_MEMORY_MUST_NOT_REACH_PROVIDER"))
                    assertFalse("tools" in sent)
                    // Quotes are not promoted into Soul or a higher-priority provider field.
                    val system = when (type) {
                        "anthropic" -> sent.s("system")
                        "gemini" -> sent["systemInstruction"]!!.jsonObject.a("parts").first().jsonObject.s("text")
                        else -> sent.a("messages").first().jsonObject.s("content")
                    }
                    assertEquals("SYSTEM_UNCHANGED", system)
                    call(service, "POST", "sessions/$sid/messages", obj("content" to str("Follow up with no new references")))
                    waitDone(service, sid)
                    val later = hits.poll(3, TimeUnit.SECONDS) ?: fail("No later request")
                    assertEquals(listOf(expected, "Follow up with no new references"), userTexts(later, type))
                }
            }
        } finally { mock.stop(0) }
    }

    @Test fun referencesMustBePreviewedValidEnabledAndUnchangedBeforeMessageCommit() {
        val store = Store(Files.createTempDirectory("context-admission"))
        DesktopService(store, token).use { service ->
            service.start()
            val p = provider(service, 9)
            val sid = session(service, "$p:context-model")
            val item = note(service)
            val reviewed = preview(service, ref("memory", item))
            fun rejected(raw: JsonElement, status: Int) {
                val before = store.snapshot()
                call(service, "POST", "sessions/$sid/messages", obj("content" to str("Must not save"), "contextRefs" to raw), status)
                assertEquals(before, store.snapshot())
                assertTrue(call(service, "GET", "sessions/$sid").jsonObject.a("messages").isEmpty())
            }
            rejected(JsonNull, 400)
            rejected(JsonArray(listOf(ref("memory", item))), 400)
            rejected(JsonArray(listOf(ref("memory", item).patch(obj("content" to str("client-forged"))))), 400)
            call(service, "PATCH", "collections/memory/$item", obj("content" to str("Edited after review")))
            rejected(reviewed["contextRefs"]!!, 409)
            val newer = preview(service, ref("memory", item))
            call(service, "PATCH", "collections/memory/$item", obj("enabled" to bool(false)))
            rejected(newer["contextRefs"]!!, 409)
            call(service, "DELETE", "collections/memory/$item")
            rejected(newer["contextRefs"]!!, 409)
            val large = note(service, content = "中".repeat(11000))
            call(service, "POST", "context/preview", obj("contextRefs" to JsonArray(listOf(ref("memory", large)))), 413)
            assertTrue(call(service, "GET", "sessions/$sid").jsonObject.a("messages").isEmpty())
        }
    }

    @Test fun fallbackReusesFrozenPreviewEvenWhenTheReferencedRecordChangesMidRun() {
        val store = Store(Files.createTempDirectory("context-fallback"))
        val first = CountDownLatch(1); val release = CountDownLatch(1)
        val hits = CopyOnWriteArrayList<JsonObject>()
        val pool = Executors.newCachedThreadPool()
        val mock = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8); mock.executor = pool
        mock.createContext("/") { x ->
            try {
                hits.add(codec.parseToJsonElement(x.requestBody.readAllBytes().toString(Charsets.UTF_8)).jsonObject)
                if (x.requestURI.path.startsWith("/first/")) {
                    first.countDown(); release.await(8, TimeUnit.SECONDS)
                    val bytes = "{\"error\":\"unavailable\"}".toByteArray()
                    x.sendResponseHeaders(503, bytes.size.toLong()); x.responseBody.use { it.write(bytes) }; x.close()
                } else respond(x)
            } catch (_: Exception) { x.close() }
        }
        mock.start()
        try {
            DesktopService(store, token).use { service ->
                service.start()
                val p1 = provider(service, mock.address.port, prefix = "first")
                val p2 = provider(service, mock.address.port, prefix = "second")
                val group = call(service, "POST", "collections/groups", obj("name" to str("Frozen fallback"),
                    "memberModelIds" to JsonArray(listOf(str("$p1:context-model"), str("$p2:context-model"))))).jsonObject.s("id")
                val sid = session(service, "group:$group")
                val item = note(service, content = "ORIGINAL_REVIEWED_TEXT")
                val reviewed = preview(service, ref("memory", item))
                call(service, "POST", "sessions/$sid/messages", obj("content" to str("Frozen"), "contextRefs" to reviewed["contextRefs"]!!))
                assertTrue(first.await(3, TimeUnit.SECONDS))
                call(service, "PATCH", "collections/memory/$item", obj("content" to str("NEW_TEXT_NOT_REVIEWED")))
                release.countDown()
                val finished = waitDone(service, sid)
                assertEquals("complete", finished.a("messages").last().jsonObject.s("status"))
                assertEquals(2, hits.size)
                hits.forEach { assertEquals(listOf("Frozen" + reviewed.s("text")), userTexts(it, "openAI")) }
                assertFalse(hits.any { it.toString().contains("NEW_TEXT_NOT_REVIEWED") })
            }
        } finally { release.countDown(); mock.stop(0); pool.shutdownNow() }
    }

    @Test fun childTasksCannotBeGivenWorkspaceReferencesAndNeverInheritParentNotes() {
        val hits = LinkedBlockingQueue<JsonObject>()
        val mock = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8)
        mock.createContext("/") { x -> hits.add(codec.parseToJsonElement(x.requestBody.readAllBytes().toString(Charsets.UTF_8)).jsonObject); respond(x) }
        mock.start()
        try {
            DesktopService(Store(Files.createTempDirectory("context-child")), token).use { service ->
                service.start()
                val p = provider(service, mock.address.port)
                val parent = session(service, "$p:context-model")
                val item = note(service, content = "PARENT_MEMORY_PRIVATE_TO_THIS_HISTORY")
                val reviewed = preview(service, ref("memory", item))
                call(service, "POST", "sessions/$parent/messages", obj("content" to str("Parent"), "contextRefs" to reviewed["contextRefs"]!!))
                waitDone(service, parent); hits.poll(3, TimeUnit.SECONDS) ?: fail("No parent hit")
                val role = call(service, "POST", "collections/agents", obj("name" to str("Isolated"), "systemPrompt" to str("CHILD_ROLE_ONLY"))).jsonObject.s("id")
                val task = obj("agentId" to str(role), "task" to str("CHILD_TASK_ONLY"), "requestId" to str("context-child"))
                val before = call(service, "GET", "state")
                call(service, "POST", "sessions/$parent/subagent-runs", task.patch(obj("contextRefs" to reviewed["contextRefs"]!!)), 400)
                assertEquals(before, call(service, "GET", "state"))
                val run = call(service, "POST", "sessions/$parent/subagent-runs", task).jsonObject
                val child = waitDone(service, run.s("childSessionId"))
                assertEquals("complete", child.a("messages").last().jsonObject.s("status"))
                val sent = hits.poll(3, TimeUnit.SECONDS) ?: fail("No child request")
                assertEquals(listOf("CHILD_TASK_ONLY"), userTexts(sent, "openAI"))
                assertFalse(sent.toString().contains("PARENT_MEMORY"))
                assertFalse(sent.toString().contains("Explicitly selected context"))
                call(service, "POST", "sessions/${run.s("childSessionId")}/messages", obj("content" to str("No child mutation"), "contextRefs" to reviewed["contextRefs"]!!), 409)
            }
        } finally { mock.stop(0) }
    }

    @Test fun visibleFrozenTextSurvivesRestartExportAndImportWithoutImplicitExecution() {
        val hits = LinkedBlockingQueue<JsonObject>()
        val data = Files.createTempDirectory("context-restart")
        val mock = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8)
        mock.createContext("/") { x -> hits.add(codec.parseToJsonElement(x.requestBody.readAllBytes().toString(Charsets.UTF_8)).jsonObject); respond(x) }
        mock.start()
        var sid = ""; var expected = ""
        try {
            DesktopService(Store(data), token).use { service ->
                service.start(); val p = provider(service, mock.address.port); sid = session(service, "$p:context-model")
                val item = note(service, "skills", "Original skill content remains visible")
                val reviewed = preview(service, ref("skills", item)); expected = "Persisted" + reviewed.s("text")
                call(service, "POST", "sessions/$sid/messages", obj("content" to str("Persisted"), "contextRefs" to reviewed["contextRefs"]!!))
                waitDone(service, sid); hits.poll(3, TimeUnit.SECONDS) ?: fail("No persisted hit")
                call(service, "PATCH", "collections/skills/$item", obj("content" to str("Changed after completion")))
            }
            DesktopService(Store(data), token).use { service ->
                service.start()
                assertEquals(expected, call(service, "GET", "sessions/$sid").jsonObject.a("messages").first().jsonObject.s("content"))
                val exported = call(service, "GET", "export")
                assertFalse(exported.toString().contains("context-provider-synthetic-key"))
                call(service, "POST", "import", obj("data" to exported))
                val state = call(service, "GET", "state").jsonObject
                assertEquals(2, state.a("sessions").size)
                state.a("sessions").forEach { s -> assertEquals(expected, s.jsonObject.a("messages").first().jsonObject.s("content")); assertFalse(s.jsonObject.b("running")) }
                assertNull(hits.poll(150, TimeUnit.MILLISECONDS), "Restart/import must never trigger inference")
            }
        } finally { mock.stop(0) }
    }
}

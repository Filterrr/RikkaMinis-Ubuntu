package com.rikkaminis.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.net.*
import java.net.http.*
import java.nio.file.*
import java.util.concurrent.*
import kotlin.test.*

class ServiceTest {
    private val token = "local-test-token-long-enough-1234"
    private val client = HttpClient.newHttpClient()
    private fun call(service: DesktopService, method: String, path: String, body: JsonObject? = null, auth: String = token, expected: Int = 200): JsonElement {
        val builder = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path")).header("Authorization", "Bearer $auth")
        val response = client.send(builder.method(method, body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        assertFalse(response.body().contains("upstream-secret-value"), "Secret leaked through API")
        return codec.parseToJsonElement(response.body())
    }
    private fun awaitDone(service: DesktopService, session: String): JsonObject {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) {
            val result = call(service, "GET", "sessions/$session").jsonObject
            if (!result.b("running")) return result
            Thread.sleep(15)
        }
        fail("Stream did not finish")
    }
    @Test fun deletingProjectUnbindsSessionsAndPreservesFilesAcrossRestart() {
        val data = Files.createTempDirectory("rikka-delete-project-data")
        val root = Files.createTempDirectory("rikka-delete-project-files")
        var deleted = ""
        var retained = ""
        var conversation = ""
        var otherSession = ""
        var before = obj()
        DesktopService(Store(data), token).use { service ->
            service.start()
            retained = call(service, "GET", "state").jsonObject.a("projects").first().jsonObject.s("id")
            deleted = call(service, "POST", "projects", obj("name" to str("Remove grouping"), "directory" to str(root.toString()))).jsonObject.s("id")
            call(service, "POST", "file", obj("projectId" to str(deleted), "path" to str("keep.txt"), "content" to str("keep my file")))
            conversation = call(service, "POST", "sessions", obj("projectId" to str(deleted), "title" to str("Keep conversation"))).jsonObject.s("id")
            otherSession = call(service, "POST", "sessions", obj("projectId" to str(retained))).jsonObject.s("id")
            before = call(service, "GET", "sessions/$conversation").jsonObject
            call(service, "DELETE", "projects/$deleted")
            val after = call(service, "GET", "sessions/$conversation").jsonObject
            assertEquals(before.patch(obj("projectId" to JsonNull)), after, "Only the project association changes")
            assertEquals(retained, call(service, "GET", "sessions/$otherSession").jsonObject.s("projectId"))
            assertEquals("keep my file", Files.readString(root.resolve("keep.txt")))
            val state = call(service, "GET", "state")
            assertFalse(state.jsonObject.a("projects").any { it.jsonObject.s("id") == deleted })
            call(service, "DELETE", "projects/$deleted", expected = 404)
            assertEquals(state, call(service, "GET", "state"), "Failed deletion is inert")
        }
        DesktopService(Store(data), token).use { service ->
            service.start()
            assertEquals(before.patch(obj("projectId" to JsonNull)), call(service, "GET", "sessions/$conversation"))
            assertEquals("keep my file", Files.readString(root.resolve("keep.txt")))
            call(service, "DELETE", "projects/$retained")
            assertTrue(call(service, "GET", "state").jsonObject.a("projects").isEmpty())
            assertEquals(JsonNull, call(service, "GET", "sessions/$otherSession").jsonObject["projectId"])
            val unbound = call(service, "POST", "sessions", obj("title" to str("No project chat"))).jsonObject
            assertEquals("", unbound.s("projectId"))
            assertEquals(3, call(service, "GET", "state").jsonObject.a("sessions").size)
        }
    }
    @Test fun authenticatedCrudPersistenceAndFiles() {
        val data = Files.createTempDirectory("rikka-test-data")
        val root = Files.createTempDirectory("rikka-test-project")
        val outside = Files.createTempFile("rikka-outside", ".txt")
        Files.writeString(outside, "outside")
        var providerId = ""
        DesktopService(Store(data), token).use { service ->
            service.start()
            call(service, "GET", "state", auth = "wrong", expected = 401)
            val health = call(service, "GET", "health").jsonObject
            assertTrue(health.b("sharedCore"))
            val capabilities = health["capabilities"]!!.jsonObject
            assertTrue(capabilities.b("mcpResources")); assertFalse(capabilities.b("mcpRemoteTools"))
            assertEquals("unauthenticated-streamable-http-per-call-approval", capabilities.s("mcpResourceMode"))
            assertTrue(call(service, "GET", "state").jsonObject.a("providers").isEmpty())
            val project = call(service, "POST", "projects", obj("name" to str("Local"), "directory" to str(root.toString()))).jsonObject.s("id")
            call(service, "PATCH", "projects/$project", obj("name" to str("Renamed")))
            call(service, "POST", "file", obj("projectId" to str(project), "path" to str("hello.txt"), "content" to str("你好")))
            assertEquals("你好", call(service, "GET", "file?projectId=$project&path=hello.txt").jsonObject.s("content"))
            assertEquals(1, call(service, "GET", "files?projectId=$project").jsonObject.a("files").size)
            call(service, "GET", "file?projectId=$project&path=../outside", expected = 403)
            val windows = System.getProperty("os.name").lowercase().contains("win")
            // Windows runners do not grant symlink creation to unprivileged jobs.
            if (!windows) {
                Files.createSymbolicLink(root.resolve("escape"), outside)
                call(service, "GET", "file?projectId=$project&path=escape", expected = 403)
                call(service, "POST", "file", obj("projectId" to str(project), "path" to str("escape"), "content" to str("bad")), expected = 403)
                assertEquals("outside", Files.readString(outside))
            }
            val script = if (windows) "echo command-ok & echo error-ok 1>&2 & exit /b 7" else "printf command-ok; printf error-ok >&2; exit 7"
            val command = call(service, "POST", "terminal", obj("projectId" to str(project), "command" to str(script))).jsonObject
            assertEquals("command-ok", command.s("stdout").trim()); assertEquals("error-ok", command.s("stderr").trim()); assertEquals(7, command["exitCode"]!!.jsonPrimitive.int)
            val env = call(service, "POST", "terminal", obj("projectId" to str(project), "command" to str(if (windows) "set" else "env"))).jsonObject.s("stdout")
            assertFalse(env.contains("RIKKA_DESKTOP_TOKEN="))
            providerId = call(service, "POST", "providers", obj("name" to str("Mock"), "baseUrl" to str("http://localhost:9/v1"), "apiKey" to str("upstream-secret-value"))).jsonObject.s("id")
            assertTrue(call(service, "PATCH", "providers/$providerId", obj("apiKey" to str(""))).jsonObject.b("hasKey"))
            call(service, "PATCH", "settings", obj("theme" to str("dark")))
            val item = call(service, "POST", "collections/memory", obj("name" to str("remember"))).jsonObject.s("id")
            call(service, "PATCH", "collections/memory/$item", obj("content" to str("saved")))
            val exported = call(service, "GET", "export")
            assertFalse(exported.toString().contains(root.toString()))
            call(service, "POST", "import", obj("data" to exported))
            assertEquals(2, call(service, "GET", "state").jsonObject.a("providers").size)
            call(service, "DELETE", "collections/memory/$item")
        }
        DesktopService(Store(data), token).use { service ->
            service.start()
            assertEquals("dark", call(service, "GET", "state").jsonObject["settings"]!!.jsonObject.s("theme"))
            assertTrue(Store(data).key(providerId).isNotBlank())
            call(service, "PATCH", "providers/$providerId", obj("clearKey" to bool(true)))
            assertFalse(call(service, "GET", "state").jsonObject.a("providers").first().jsonObject.b("hasKey"))
            call(service, "DELETE", "providers/$providerId")
        }
    }
    @Test fun upstreamErrorsAreSanitizedAndNeverClaimSuccess() {
        val mock = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8)
        mock.createContext("/") { x ->
            x.requestBody.readAllBytes()
            val bytes = """{"error":{"message":"upstream-secret-value"}}""".toByteArray()
            x.sendResponseHeaders(401, bytes.size.toLong())
            x.responseBody.use { it.write(bytes) }; x.close()
        }
        mock.start()
        try {
            DesktopService(Store(Files.createTempDirectory("rikka-error")), token).use { service ->
                service.start()
                val provider = call(service, "POST", "providers", obj("name" to str("Failing"), "baseUrl" to str("http://localhost:${mock.address.port}/v1"), "apiKey" to str("upstream-secret-value"), "models" to JsonArray(listOf(obj("id" to str("mock")))))).jsonObject.s("id")
                call(service, "POST", "providers/$provider/test", expected = 502)
                val session = call(service, "POST", "sessions", obj("modelId" to str("$provider:mock"))).jsonObject.s("id")
                call(service, "POST", "sessions/$session/messages", obj("content" to str("fail honestly")))
                val message = awaitDone(service, session).a("messages").last().jsonObject
                assertEquals("error", message.s("status"))
                assertTrue(message.s("error").contains("401"))
            }
        } finally { mock.stop(0) }
    }
    @Test fun mockStreamsAllProvidersAndStops() {
        val mock = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8)
        val pool = Executors.newCachedThreadPool(); mock.executor = pool
        val firstChunk = CountDownLatch(1); val release = CountDownLatch(1)
        mock.createContext("/") { x ->
            try {
                val request = x.requestBody.readAllBytes().toString(Charsets.UTF_8)
                val path = x.requestURI.path
                if (x.requestMethod == "GET") {
                    val response = """{"data":[{"id":"mock-model"}]}""".toByteArray()
                    x.sendResponseHeaders(200, response.size.toLong()); x.responseBody.write(response)
                } else {
                    assertTrue(request.contains("stream") || path.contains("streamGenerateContent"))
                    x.responseHeaders.set("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, 0)
                    val event = when {
                        path.endsWith("/messages") -> """{"type":"content_block_delta","delta":{"text":"Hello"}}"""
                        path.contains("streamGenerateContent") -> """{"candidates":[{"content":{"parts":[{"text":"Hello"}]}}]}"""
                        else -> """{"choices":[{"delta":{"content":"Hello"}}],"usage":{"prompt_tokens":3,"completion_tokens":1}}"""
                    }
                    x.responseBody.write("data: $event\n\n".toByteArray()); x.responseBody.flush()
                    if (request.contains("wait-for-stop")) { firstChunk.countDown(); release.await(8, TimeUnit.SECONDS) }
                    x.responseBody.write("data: [DONE]\n\n".toByteArray())
                }
            } finally { x.close() }
        }
        mock.start()
        try {
            DesktopService(Store(Files.createTempDirectory("rikka-stream")), token).use { service ->
                service.start()
                for (type in listOf("openAI", "anthropic", "gemini")) {
                    val provider = call(service, "POST", "providers", obj("name" to str(type), "type" to str(type), "baseUrl" to str("http://localhost:${mock.address.port}/v1"), "apiKey" to str("upstream-secret-value"), "models" to JsonArray(listOf(obj("id" to str("mock-model")))))).jsonObject.s("id")
                    assertTrue(call(service, "POST", "providers/$provider/test").jsonObject.b("ok"))
                    val session = call(service, "POST", "sessions", obj("modelId" to str("$provider:mock-model"))).jsonObject.s("id")
                    call(service, "POST", "sessions/$session/messages", obj("content" to str("hello")))
                    val finished = awaitDone(service, session)
                    assertEquals("Hello", finished.a("messages").last().jsonObject.s("content"))
                    assertEquals("complete", finished.a("messages").last().jsonObject.s("status"))
                    if (type == "openAI") {
                        call(service, "POST", "sessions/$session/messages", obj("content" to str("wait-for-stop")))
                        assertTrue(firstChunk.await(3, TimeUnit.SECONDS))
                        assertTrue(call(service, "GET", "sessions/$session").jsonObject.b("running"))
                        call(service, "POST", "sessions/$session/messages", obj("content" to str("duplicate")), expected = 409)
                        call(service, "POST", "sessions/$session/stop")
                        release.countDown()
                        assertEquals("stopped", awaitDone(service, session).a("messages").last().jsonObject.s("status"))
                    }
                    call(service, "PATCH", "sessions/$session", obj("modelId" to str("unavailable")))
                    val before = call(service, "GET", "sessions/$session").jsonObject.a("messages").size
                    call(service, "POST", "sessions/$session/messages", obj("content" to str("not saved")), expected = 400)
                    assertEquals(before, call(service, "GET", "sessions/$session").jsonObject.a("messages").size)
                    call(service, "DELETE", "sessions/$session")
                }
                assertTrue(call(service, "GET", "state").jsonObject.a("usage").isNotEmpty())
            }
        } finally { release.countDown(); mock.stop(0); pool.shutdownNow() }
    }
}

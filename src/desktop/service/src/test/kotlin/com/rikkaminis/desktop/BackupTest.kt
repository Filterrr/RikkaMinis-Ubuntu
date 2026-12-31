package com.rikkaminis.desktop

import kotlinx.serialization.json.*
import java.net.URI
import java.net.http.*
import java.nio.file.*
import kotlin.test.*

class BackupTest {
    private val token = "backup-test-authorization-local-only"
    private val client = HttpClient.newHttpClient()
    private fun call(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonElement {
        val request = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path"))
            .header("Authorization", "Bearer $token")
            .method(method, body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody()).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path")
        return codec.parseToJsonElement(response.body())
    }
    private fun provider(name: String = "Imported") = obj("id" to str("old-provider"), "name" to str(name), "type" to str("openAI"),
        "baseUrl" to str("https://example.com/v1"), "apiKey" to str("test-key-only-not-a-real-credential"),
        "models" to JsonArray(listOf(obj("id" to str("model")))))
    private fun backup(state: JsonObject) = obj("format" to str("rikka-desktop"), "version" to num(1), "state" to state)

    @Test fun laterInvalidRecordLeavesMemoryDiskAndKeysUntouched() {
        val data = Files.createTempDirectory("rikka-import-rollback")
        DesktopService(Store(data), token).use { service ->
            service.start()
            val before = call(service, "GET", "state")
            val disk = Files.readString(data.resolve("workspace.json"))
            val incoming = backup(obj(
                "projects" to JsonArray(listOf(obj("id" to str("old-project"), "name" to str("Should not remain")))),
                "providers" to JsonArray(listOf(provider())),
                "sessions" to JsonArray(listOf(obj("id" to str("old-session"), "messages" to JsonArray(listOf(obj("role" to str("invalid"))))))),
            ))
            call(service, "POST", "import", obj("data" to incoming), expected = 400)
            assertEquals(before, call(service, "GET", "state"))
            assertEquals(disk, Files.readString(data.resolve("workspace.json")))
            assertFalse(Files.exists(data.resolve("credentials.json")))
            assertFalse(Files.exists(data.resolve(".import-commit.json")))
            val providerBatch = obj("format" to str("rikka-providers"),
                "providers" to JsonArray(listOf(provider(), provider("Invalid").patch(obj("type" to str("invalid"))))))
            call(service, "POST", "import", obj("data" to providerBatch), expected = 400)
            assertEquals(before, call(service, "GET", "state"))
            assertFalse(Files.exists(data.resolve("credentials.json")))
        }
        assertTrue(Store(data).array("providers").isEmpty())
    }

    @Test fun roundTripIntoFreshWorkspaceKeepsSettingsHistoryTextAndReferences() {
        val sourceDir = Files.createTempDirectory("rikka-backup-source")
        val source = Store(sourceDir)
        val pid = "source-provider"
        source.put("providers", provider().patch(obj("id" to str(pid))))
        source.updateKey(pid, obj("apiKey" to str("test-key-only-not-a-real-credential")))
        source.settings(obj("theme" to str("dark"), "soul" to str("/a prompt starting with slash"), "defaultModelId" to str("$pid:model"), "sendWithEnter" to bool(false)))
        source.put("sessions", obj("id" to str("source-session"), "title" to str("/keep title"), "projectId" to str(source.array("projects").first().s("id")),
            "modelId" to str("$pid:model"), "createdAt" to num(1), "updatedAt" to num(2), "running" to bool(false),
            "messages" to JsonArray(listOf(obj("id" to str("m"), "role" to str("user"), "content" to str("/etc/hosts"), "createdAt" to num(1), "status" to str("complete"))))))
        source.put("usage", obj("id" to str("usage"), "sessionId" to str("source-session"), "modelId" to str("$pid:model"), "inputTokens" to num(7), "outputTokens" to num(3)))
        source.put("events", obj("id" to str("event"), "sessionId" to str("source-session"), "message" to str("/a legitimate message")))
        source.put("approvals", obj("id" to str("approval"), "status" to str("approved"), "approved" to bool(true)))
        source.collectionPut("agents", obj("id" to str("agent"), "modelId" to str("$pid:model"), "name" to str("Agent")))
        source.collectionPut("mcp", obj("id" to str("mcp"), "path" to str("C:\\Users\\private\\config"), "api_key" to str("hidden"), "content" to str("/keep body")))
        source.save()
        val exported = DesktopService(source, token).use { service -> service.start(); call(service, "GET", "export") }
        assertFalse(exported.toString().contains("test-key-only-not-a-real-credential"))
        assertFalse(exported.toString().contains("private\\\\config"))
        val destDir = Files.createTempDirectory("rikka-backup-target")
        DesktopService(Store(destDir), token).use { service ->
            service.start()
            call(service, "POST", "import", obj("data" to exported))
            val result = call(service, "GET", "state").jsonObject
            val newProvider = result.a("providers").single().jsonObject
            val session = result.a("sessions").single().jsonObject
            val newModel = "${newProvider.s("id")}:model"
            assertNotEquals(pid, newProvider.s("id"))
            assertFalse(newProvider.b("hasKey"))
            assertEquals("dark", result["settings"]!!.jsonObject.s("theme"))
            assertEquals("/a prompt starting with slash", result["settings"]!!.jsonObject.s("soul"))
            assertEquals(newModel, result["settings"]!!.jsonObject.s("defaultModelId"))
            assertEquals("/etc/hosts", session.a("messages").single().jsonObject.s("content"))
            assertEquals("/keep title", session.s("title"))
            assertEquals(newModel, session.s("modelId"))
            val usage = result.a("usage").single().jsonObject
            assertEquals(7, usage["inputTokens"]!!.jsonPrimitive.int)
            assertEquals(newModel, usage.s("modelId"))
            assertEquals(session.s("id"), usage.s("sessionId"))
            assertEquals("/a legitimate message", result.a("events").single().jsonObject.s("message"))
            assertFalse(result.a("approvals").single().jsonObject.b("approved"))
            assertEquals("invalidated", result.a("approvals").single().jsonObject.s("status"))
            assertEquals(newModel, result["collections"]!!.jsonObject.a("agents").single().jsonObject.s("modelId"))
        }
        val reopened = Store(destDir)
        assertEquals("dark", reopened.settings().s("theme"))
        assertEquals(1, reopened.array("usage").size)
    }

    @Test fun recoverJournalAsOneCommitAndRollbackFailedTransaction() {
        val directory = Files.createTempDirectory("rikka-import-journal")
        val original = Store(directory)
        val candidate = original.state.patch(obj("settings" to original.settings().patch(obj("theme" to str("dark")))))
        Files.writeString(directory.resolve(".import-commit.json"), obj("state" to candidate, "credentials" to obj("recovered" to str("local-placeholder"))).toString())
        val recovered = Store(directory)
        assertEquals("dark", recovered.settings().s("theme"))
        assertEquals("local-placeholder", recovered.key("recovered"))
        assertFalse(Files.exists(directory.resolve(".import-commit.json")))
        val before = recovered.snapshot()
        assertFailsWith<ApiError> { recovered.transaction {
            recovered.updateKey("partial", obj("apiKey" to str("temporary-local-placeholder")))
            recovered.settings(obj("theme" to str("light")))
            throw ApiError(400, "late validation failure")
        } }
        assertEquals(before, recovered.snapshot())
        assertEquals("", recovered.key("partial"))
        assertEquals("dark", Store(directory).settings().s("theme"))
    }

    @Test fun importsBackupAboveOrdinaryRequestLimitAndRejectsOversizedExport() {
        val dir = Files.createTempDirectory("rikka-backup-limit")
        val text = "x".repeat(5 * 1024 * 1024)
        val incoming = backup(obj("sessions" to JsonArray(listOf(obj("id" to str("large"), "messages" to JsonArray(listOf(obj("role" to str("assistant"), "content" to str(text)))))))))
        DesktopService(Store(dir), token).use { service ->
            service.start()
            call(service, "POST", "import", obj("data" to incoming))
            assertEquals(text.length, call(service, "GET", "state").jsonObject.a("sessions").single().jsonObject.a("messages").single().jsonObject.s("content").length)
        }
        val store = Store(Files.createTempDirectory("rikka-export-too-large"))
        store.settings(obj("soul" to str("x".repeat(WorkspaceTransfer.MAX_EXPORT_BYTES))))
        val transfer = WorkspaceTransfer(store) { error("not used") }
        assertEquals(413, assertFailsWith<ApiError> { transfer.export() }.status)
    }

    @Test fun androidModelsAndGroupsRemapAndBadInstanceDoesNotPartiallyImport() {
        val dir = Files.createTempDirectory("rikka-android-import")
        val instance = obj("id" to str("android-provider"), "label" to str("Gemini"), "providerType" to str("gemini"), "credentialType" to str("apiKey"))
        val android = obj("instances" to JsonArray(listOf(instance)), "modelEntries" to JsonArray(listOf(obj("uuid" to str("entry"), "providerInstanceId" to str("android-provider"),
            "model" to obj("id" to str("gemini-test"), "displayName" to str("Old")), "overrides" to obj("displayName" to str("Overridden"))))),
            "modelGroups" to JsonArray(listOf(obj("id" to str("group"), "name" to str("Imported group"), "memberEntryIds" to JsonArray(listOf(str("entry")))))))
        DesktopService(Store(dir), token).use { service ->
            service.start()
            call(service, "POST", "import", obj("data" to android))
            val state = call(service, "GET", "state").jsonObject
            val provider = state.a("providers").single().jsonObject
            assertEquals(defaultBase("gemini"), provider.s("baseUrl"))
            assertEquals("Overridden", provider.a("models").single().jsonObject.s("name"))
            assertEquals("${provider.s("id")}:gemini-test", state["collections"]!!.jsonObject.a("groups").single().jsonObject.s("defaultModelId"))
            val bad = android.patch(obj("instances" to JsonArray(listOf(instance, instance.patch(obj("id" to str("bad"), "providerType" to str("unknown")))))))
            call(service, "POST", "import", obj("data" to bad), expected = 400)
            assertEquals(state, call(service, "GET", "state"))
            call(service, "PATCH", "settings", obj("sendWithEnter" to str("not-a-boolean")), expected = 400)
        }
    }
}

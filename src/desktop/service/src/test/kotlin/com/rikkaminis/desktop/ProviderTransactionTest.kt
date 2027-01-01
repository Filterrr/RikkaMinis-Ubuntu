package com.rikkaminis.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.net.*
import java.net.http.*
import java.nio.file.*
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

/** Synthetic loopback credentials only. Force writes to fail after/before the journal commit. */
class ProviderTransactionTest {
    private val token = "provider-transaction-local-test-token"
    private val oldKey = "original-synthetic-only"
    private val newKey = "replacement-synthetic-only"
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private fun call(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonElement {
        val request = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path")).timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer $token").method(method,
                body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody()).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path")
        return codec.parseToJsonElement(response.body())
    }
    private class Endpoint: AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 8)
        val authorizations = CopyOnWriteArrayList<String>()
        val base get() = "http://localhost:${server.address.port}/v1"
        init {
            server.createContext("/") { x ->
                try {
                    authorizations += x.requestHeaders.getFirst("Authorization").orEmpty()
                    val bytes = "{\"data\":[{\"id\":\"local-model\"}]}".toByteArray()
                    x.responseHeaders.set("Content-Type", "application/json")
                    x.sendResponseHeaders(200, bytes.size.toLong())
                    x.responseBody.write(bytes)
                } finally { x.close() }
            }
            server.start()
        }
        override fun close() = server.stop(0)
    }
    private fun withData(block: (Path) -> Unit) {
        val dir = Files.createTempDirectory("rikka-provider-transaction-")
        try { block(dir) } finally { Files.walk(dir).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
    }
    private fun body(endpoint: Endpoint, key: String = oldKey) = obj("name" to str("Local"), "type" to str("openAI"),
        "baseUrl" to str(endpoint.base), "apiKey" to str(key), "models" to JsonArray(listOf(obj("id" to str("local-model")))))
    private fun blockMirror(dir: Path, name: String, block: (Path) -> Unit) {
        val file = dir.resolve(name); val previous = dir.resolve("$name.previous")
        Files.move(file, previous); Files.createDirectory(file)
        try { block(previous) } finally { Files.delete(file); Files.move(previous, file) }
    }
    private fun assertBound(provider: JsonObject, base: String, type: String = "openAI") {
        assertEquals(base, provider.s("baseUrl")); assertEquals(type, provider.s("type"))
    }

    @Test fun credentialMirrorFailureCommitsWholeProviderAndNeverLeaksToOldEndpoint() = withData { dir ->
        Endpoint().use { original -> Endpoint().use { replacement ->
            DesktopService(Store(dir), token).use { service ->
                service.start()
                val pid = call(service, "POST", "providers", body(original)).jsonObject.s("id")
                blockMirror(dir, "credentials.json") { previous ->
                    call(service, "PATCH", "providers/$pid", body(replacement, newKey))
                    val state = call(service, "GET", "state").jsonObject
                    assertBound(state.a("providers").single().jsonObject, replacement.base)
                    assertEquals(newKey, service.store.key(pid))
                    assertTrue(Files.isRegularFile(dir.resolve(".import-commit.json")))
                    assertEquals(oldKey, codec.parseToJsonElement(Files.readString(previous)).jsonObject.s(pid))
                    call(service, "POST", "providers/$pid/test", obj())
                    assertTrue(original.authorizations.isEmpty(), "The old endpoint must receive no replacement credential")
                    assertEquals(listOf("Bearer $newKey"), replacement.authorizations)
                    assertFalse(state.toString().contains(newKey))
                }
                // Before graceful close can materialize anything, reopen the committed journal.
                val recovered = Store(dir)
                assertBound(recovered.array("providers").single(), replacement.base)
                assertEquals(newKey, recovered.key(pid))
                assertFalse(Files.exists(dir.resolve(".import-commit.json")))
            }
        } }
    }

    @Test fun workspaceMirrorFailureRecoversEndpointProtocolAndCredentialAsOneVersion() = withData { dir ->
        Endpoint().use { original -> Endpoint().use { replacement ->
            DesktopService(Store(dir), token).use { service ->
                service.start()
                val pid = call(service, "POST", "providers", body(original)).jsonObject.s("id")
                blockMirror(dir, "workspace.json") { previous ->
                    call(service, "PATCH", "providers/$pid", body(replacement, newKey).patch(obj("type" to str("anthropic"))))
                    assertBound(service.store.find("providers", pid), replacement.base, "anthropic")
                    assertEquals(newKey, service.store.key(pid))
                    val old = codec.parseToJsonElement(Files.readString(previous)).jsonObject.a("providers").single().jsonObject
                    assertBound(old, original.base)
                    assertEquals(newKey, codec.parseToJsonElement(Files.readString(dir.resolve("credentials.json"))).jsonObject.s(pid))
                    assertTrue(Files.isRegularFile(dir.resolve(".import-commit.json")))
                }
                // Disk now deliberately contains old workspace + new key, just like a mid-mirror crash.
                val recovered = Store(dir)
                assertBound(recovered.find("providers", pid), replacement.base, "anthropic")
                assertEquals(newKey, recovered.key(pid))
                assertFalse(Files.exists(dir.resolve(".import-commit.json")))
            }
        } }
    }

    @Test fun journalFailureRollsBackCreatePatchDeleteWithoutGhostsOrReplacementCredentials() = withData { dir ->
        Endpoint().use { original -> Endpoint().use { replacement ->
            DesktopService(Store(dir), token).use { service ->
                service.start()
                val pid = call(service, "POST", "providers", body(original)).jsonObject.s("id")
                val before = call(service, "GET", "state")
                val disk = Files.readString(dir.resolve("workspace.json"))
                val keys = Files.readString(dir.resolve("credentials.json"))
                val journal = dir.resolve(".import-commit.json"); Files.createDirectory(journal)
                try {
                    call(service, "PATCH", "providers/$pid", body(replacement, newKey), 500)
                    call(service, "POST", "providers", body(replacement, newKey), 500)
                    call(service, "DELETE", "providers/$pid", expected = 500)
                    assertEquals(before, call(service, "GET", "state"))
                    assertEquals(disk, Files.readString(dir.resolve("workspace.json")))
                    assertEquals(keys, Files.readString(dir.resolve("credentials.json")))
                    assertEquals(oldKey, service.store.key(pid))
                    call(service, "POST", "providers/$pid/test", obj())
                    assertEquals(listOf("Bearer $oldKey"), original.authorizations)
                    assertTrue(replacement.authorizations.isEmpty())
                } finally { Files.delete(journal) }
            }
            assertBound(Store(dir).array("providers").single(), original.base)
        } }
    }

    @Test fun clearKeyWithFailedMirrorSurvivesRecoveryWithoutRestoringStaleCredential() = withData { dir ->
        Endpoint().use { original -> DesktopService(Store(dir), token).use { service ->
            service.start()
            val pid = call(service, "POST", "providers", body(original)).jsonObject.s("id")
            blockMirror(dir, "credentials.json") {
                val provider = call(service, "PATCH", "providers/$pid", obj("clearKey" to bool(true))).jsonObject
                assertFalse(provider.b("hasKey")); assertEquals("", service.store.key(pid))
                call(service, "POST", "providers/$pid/test", obj(), 400)
                assertTrue(original.authorizations.isEmpty())
                assertTrue(Files.exists(dir.resolve(".import-commit.json")))
            }
            val recovered = Store(dir)
            assertEquals("", recovered.key(pid)); assertEquals(pid, recovered.array("providers").single().s("id"))
        } }
    }

    @Test fun restartWithBlockedCredentialMirrorKeepsCommittedVersionAndCanSaveToJournal() =
        recoverWhileMirrorRemainsBlocked("credentials.json")

    @Test fun restartWithBlockedWorkspaceMirrorKeepsCommittedVersionAndCanSaveToJournal() =
        recoverWhileMirrorRemainsBlocked("workspace.json")

    private fun recoverWhileMirrorRemainsBlocked(mirror: String) = withData { dir ->
        Endpoint().use { original -> Endpoint().use { replacement ->
            DesktopService(Store(dir), token).use { service ->
                service.start()
                val pid = call(service, "POST", "providers", body(original)).jsonObject.s("id")
                blockMirror(dir, mirror) {
                    call(service, "PATCH", "providers/$pid", body(replacement, newKey))
                    // Do NOT repair the mirror before opening the new Store/service.
                    DesktopService(Store(dir), token).use { recovered ->
                        recovered.start()
                        assertBound(recovered.store.find("providers", pid), replacement.base)
                        assertEquals(newKey, recovered.store.key(pid))
                        assertTrue(Files.isDirectory(dir.resolve(mirror)))
                        call(recovered, "POST", "providers/$pid/test", obj())
                        assertTrue(original.authorizations.isEmpty())
                        assertEquals(listOf("Bearer $newKey"), replacement.authorizations)
                        call(recovered, "PATCH", "settings", obj("theme" to str("dark")))
                        val again = Store(dir)
                        assertEquals("dark", again.settings().s("theme"))
                        assertBound(again.find("providers", pid), replacement.base)
                        assertEquals(newKey, again.key(pid))
                        assertTrue(Files.isRegularFile(dir.resolve(".import-commit.json")))
                    }
                }
                // Simulated old process never wrote again; the journal is still authoritative.
                val materialized = Store(dir)
                assertEquals("dark", materialized.settings().s("theme"))
                assertEquals(newKey, materialized.key(pid))
                assertFalse(Files.exists(dir.resolve(".import-commit.json")))
            }
        } }
    }

    @Test fun providerDeleteAndCredentialRemovalRecoverTogetherWhenMirroringFails() = withData { dir ->
        Endpoint().use { original -> DesktopService(Store(dir), token).use { service ->
            service.start()
            val pid = call(service, "POST", "providers", body(original)).jsonObject.s("id")
            blockMirror(dir, "workspace.json") {
                call(service, "DELETE", "providers/$pid")
                assertTrue(service.store.array("providers").isEmpty()); assertEquals("", service.store.key(pid))
                assertTrue(Files.exists(dir.resolve(".import-commit.json")))
            }
            val recovered = Store(dir)
            assertTrue(recovered.array("providers").isEmpty()); assertEquals("", recovered.key(pid))
        } }
    }
}

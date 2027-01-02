package com.rikkaminis.desktop

import com.openminis.core.ToolProtocol
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** Deterministic lifecycle boundary: mutate scope at the actual file-operation check, not by timing. */
class SubagentToolExecutionBoundaryTest {
    @Test fun parentRevocationAtExecutionBoundaryPreventsAlreadyApprovedRead() {
        val home = Files.createTempDirectory("child-tool-execution-boundary-").toRealPath()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val root = Files.createDirectory(home.resolve("project"))
            val secure = Files.newDirectoryStream(root).use { it is SecureDirectoryStream<*> } &&
                Files.readAttributes(root, BasicFileAttributes::class.java).fileKey() != null
            val store = Store(home.resolve("data"))
            store.put("projects", obj("id" to str("project"), "directory" to str(root.toString())))
            store.put("sessions", obj("id" to str("parent"), "projectId" to str("project"), "messages" to JsonArray(emptyList())))
            store.put("sessions", obj("id" to str("child"), "projectId" to str("project"), "kind" to str("subagent"),
                "messages" to JsonArray(listOf(obj("id" to str("answer"), "role" to str("assistant"), "status" to str("streaming"))))))
            store.save()
            val tools = DesktopTools(store)
            val selection = obj("toolMode" to str("read_only"), "workspaceTools" to bool(true), "mcpRefs" to JsonArray(emptyList()))
            if (!secure) {
                assertFailsWith<ApiError> { tools.bindSubagent(store.find("sessions", "parent"), selection, requireRevision = false) }
                println("Secure directory unavailable; explicit fail-closed verified, execution boundary not exercised")
                return
            }
            Files.writeString(root.resolve("private.txt"), "MUST_NOT_READ_AFTER_PARENT_SCOPE_REVOKED")
            val binding = synchronized(store) { tools.bindSubagent(store.find("sessions", "parent"), selection, requireRevision = false).first }
            val pending = CountDownLatch(1)
            val checks = AtomicInteger()
            val result = pool.submit<JsonObject> {
                tools.perform("child", "execution", "answer", binding,
                    ToolProtocol.Call("call", "file_read", obj("path" to str("private.txt"))),
                    check = {
                        // decide() calls the same checker on the caller thread; count worker checks only.
                        if (Thread.currentThread().name.startsWith("pool-") && checks.incrementAndGet() == 4) {
                            // perform holds Store here. Old code checked only cancellation, then read.
                            store.put("sessions", store.find("sessions", "parent").patch(obj("projectId" to str("revoked"))))
                        }
                    }, waiting = { if (it) pending.countDown() })
            }
            assertTrue(pending.await(5, TimeUnit.SECONDS), "No pending approval")
            val approval = synchronized(store) { store.find("sessions", "child").a("messages").single().jsonObject.a("toolInvocations").single().jsonObject }
            tools.decide("child", approval.s("id"), obj("decision" to str("approve"), "runId" to str("execution")))
            val response = result.get(5, TimeUnit.SECONDS)
            assertTrue("error" in response, "A revoked parent scope reached the file read: $response")
            assertFalse(response.toString().contains("MUST_NOT_READ"))
            val record = store.find("sessions", "child").a("messages").single().jsonObject.a("toolInvocations").single().jsonObject
            assertEquals("error", record.s("status")); assertFalse("result" in record)
            assertTrue(checks.get() >= 4)
        } finally {
            pool.shutdownNow(); pool.awaitTermination(5, TimeUnit.SECONDS)
            Files.walk(home).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
        }
    }
}

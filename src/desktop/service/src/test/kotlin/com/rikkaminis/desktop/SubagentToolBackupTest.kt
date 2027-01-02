package com.rikkaminis.desktop

import kotlinx.serialization.json.*
import java.net.URI
import java.net.http.*
import java.nio.file.*
import java.time.Duration
import kotlin.test.*

/** Capability is portable history, never portable execution authority. */
class SubagentToolBackupTest {
    private val token = "explicit-subagent-backup-local-token-12345"
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private fun api(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonObject {
        val response = client.send(HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path"))
            .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer $token").method(method,
                body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        return codec.parseToJsonElement(response.body()).jsonObject
    }
    private fun array(vararg values: JsonElement) = JsonArray(values.toList())
    private val literal = "token /literal/path old-child old-run 中文\r\n"
    private fun graph(): JsonObject {
        val function = obj("name" to str("file_read"), "arguments" to str(obj("path" to str("note.txt")).toString()))
        val result = obj("content" to str(literal), "token" to str("OPAQUE_RESULT_TOKEN"), "path" to str("/opaque/result/path"))
        val transcript = array(obj("role" to str("assistant"), "content" to str(""), "tool_calls" to array(
            obj("id" to str("call"), "type" to str("function"), "function" to function))),
            obj("role" to str("tool"), "tool_call_id" to str("call"), "name" to str("file_read"), "content" to str(result.toString())),
            obj("role" to str("assistant"), "content" to str("final")))
        val invocation = obj("id" to str("approval"), "runId" to str("PRIVATE_EXECUTION_RUN"), "callId" to str("call"), "name" to str("file_read"),
            "arguments" to obj("path" to str("note.txt")), "directory" to str("/private/bound/directory"), "projectId" to str("project"),
            "status" to str("complete"), "createdAt" to num(1), "updatedAt" to num(2), "expiresAt" to num(90000), "result" to result)
        val message = obj("id" to str("message"), "role" to str("assistant"), "content" to str("final"), "status" to str("complete"),
            "createdAt" to num(1), "agentRunId" to str("run"), "parentSessionId" to str("parent"), "toolMode" to str("read_only"),
            "toolInvocations" to array(invocation), "toolTranscript" to transcript)
        return obj("projects" to array(obj("id" to str("project"), "name" to str("History"), "directory" to str("/private/root"))),
            "sessions" to array(obj("id" to str("parent"), "projectId" to str("project"), "messages" to array()),
                obj("id" to str("child"), "kind" to str("subagent"), "agentRunId" to str("run"), "parentSessionId" to str("parent"),
                    "agentId" to str("agent"), "projectId" to str("project"), "messages" to array(message))),
            "agentRuns" to array(obj("id" to str("run"), "parentSessionId" to str("parent"), "childSessionId" to str("child"), "agentId" to str("agent"),
                "agentName" to str("Historical role"), "task" to str("task"), "requestedModelId" to str(""), "systemPrompt" to str("role"),
                "capability" to str("read-only-tools"), "status" to str("running"), "timeoutSeconds" to num(300), "createdAt" to num(1),
                "scopeRevision" to str("a".repeat(64)), "mcpRefs" to array(obj("id" to str("DONT_RESTORE"))),
                "binding" to obj("directory" to str("/private/bound/directory")), "allowedNames" to array(str("file_read")))))
    }
    @Test fun importedReadOnlyCapabilityKeepsExactToolHistoryAndGraphButNoExecutionAuthority() {
        val home = Files.createTempDirectory("subagent-tool-backup-")
        try { DesktopService(Store(home), token).use { service ->
            service.start(); val source = graph()
            api(service, "POST", "import", obj("data" to obj("format" to str("rikka-desktop"), "version" to num(1), "state" to source)))
            val state = api(service, "GET", "state"); val run = state.a("agentRuns").single().jsonObject
            assertEquals("read-only-tools", run.s("capability")); assertEquals("interrupted", run.s("status"))
            assertNotEquals("run", run.s("id")); assertNotEquals("child", run.s("childSessionId"))
            for (key in listOf("binding", "scopeRevision", "mcpRefs", "allowedNames", "requestId", "requestHash")) assertFalse(key in run, key)
            val child = state.a("sessions").map { it.jsonObject }.single { it.s("id") == run.s("childSessionId") }
            assertEquals(run.s("id"), child.s("agentRunId")); assertEquals(run.s("parentSessionId"), child.s("parentSessionId"))
            val message = child.a("messages").single().jsonObject
            assertEquals(source.a("sessions")[1].jsonObject.a("messages").single().jsonObject["toolTranscript"], message["toolTranscript"])
            assertEquals(run.s("id"), message.s("agentRunId")); assertEquals(run.s("parentSessionId"), message.s("parentSessionId"))
            val invocation = message.a("toolInvocations").single().jsonObject
            assertTrue(invocation.b("imported")); assertEquals("", invocation.s("directory")); assertEquals("", invocation.s("runId"))
            assertEquals(literal, invocation["result"]!!.jsonObject.s("content")); assertEquals("OPAQUE_RESULT_TOKEN", invocation["result"]!!.jsonObject.s("token"))
            api(service, "POST", "sessions/${child.s("id")}/tool-approvals/${invocation.s("id")}/decision",
                obj("decision" to str("approve"), "runId" to str("PRIVATE_EXECUTION_RUN")), 409)
            api(service, "POST", "sessions/${child.s("id")}/messages", obj("content" to str("resume")), 409)
            val exported = api(service, "GET", "export")
            assertTrue(exported.toString().contains("OPAQUE_RESULT_TOKEN")); assertTrue(exported.toString().contains("/opaque/result/path"))
            assertFalse(exported.toString().contains("/private/bound/directory")); assertFalse(exported.toString().contains("DONT_RESTORE"))
            assertEquals("read-only-tools", Store(home).array("agentRuns").single().s("capability"))
        } } finally { Files.walk(home).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
    }
}

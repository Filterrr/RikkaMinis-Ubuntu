package com.rikkaminis.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.*
import java.nio.file.*
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** HTTP + real Store transactions, not a mock transfer implementation. */
class SubagentBackupTest {
    private val token = "subagent-backup-local-token-123456789"
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private val literal = "/keep old-parent old-child old-run old-agent old-provider:model group:old-group"
    private fun array(vararg values: JsonElement) = JsonArray(values.toList())
    private fun call(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonElement {
        val request = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path"))
            .timeout(Duration.ofSeconds(15)).header("Authorization", "Bearer $token")
            .method(method, body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody()).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        return codec.parseToJsonElement(response.body())
    }
    private fun withService(test: (DesktopService, Path) -> Unit) {
        val directory = Files.createTempDirectory("rikka-subagent-backup-")
        try { DesktopService(Store(directory), token).use { service -> service.start(); test(service, directory) } }
        finally { Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } }
    }
    private fun state(service: DesktopService) = call(service, "GET", "state").jsonObject
    private fun backup(state: JsonObject) = obj("format" to str("rikka-desktop"), "version" to num(1), "state" to state)
    private fun import(service: DesktopService, state: JsonObject) = call(service, "POST", "import", obj("data" to backup(state)))
    private fun provider(baseUrl: String) = obj("id" to str("old-provider"), "name" to str("Portable"), "type" to str("openAI"),
        "baseUrl" to str(baseUrl), "apiKey" to str("backup-test-local-secret"), "models" to array(obj("id" to str("model"))))
    private fun graph(status: String = "running", baseUrl: String = "http://localhost:9/v1"): JsonObject {
        val refs = obj("agentRunId" to str("old-run"), "parentSessionId" to str("old-parent"),
            "childSessionId" to str("old-child"), "agentId" to str("old-agent"), "groupId" to str("old-group"),
            "modelId" to str("old-provider:model"), "requestedModelId" to str("group:old-group"), "providerId" to str("old-provider"))
        val message = obj("id" to str("old-message"), "role" to str("assistant"), "content" to str(literal),
            "status" to str("streaming"), "createdAt" to num(1),
            "attempts" to array(obj("modelId" to str("old-provider:model"), "status" to str("running")))).patch(refs)
        val parent = obj("id" to str("old-parent"), "title" to str(literal), "projectId" to str("old-project"),
            "modelId" to str("group:old-group"), "createdAt" to num(1), "updatedAt" to num(2), "messages" to array())
        val child = obj("id" to str("old-child"), "kind" to str("subagent"), "agentRunId" to str("old-run"),
            "parentSessionId" to str("old-parent"), "agentId" to str("old-agent"), "title" to str(literal),
            "projectId" to str("old-project"), "modelId" to str("group:old-group"), "running" to bool(true),
            "createdAt" to num(1), "updatedAt" to num(2), "messages" to array(message))
        val run = obj("id" to str("old-run"), "parentSessionId" to str("old-parent"), "childSessionId" to str("old-child"),
            "agentId" to str("old-agent"), "agentName" to str("Historical agent"), "task" to str(literal),
            "requestedModelId" to str("group:old-group"), "systemPrompt" to str(literal), "thinkingLevel" to str("HIGH"),
            "timeoutSeconds" to num(300), "createdAt" to num(1), "startedAt" to num(2), "status" to str(status),
            "capability" to str("text-only"), "requestId" to str("private-idempotency-id"), "requestHash" to str("private-fingerprint"))
        return obj("projects" to array(obj("id" to str("old-project"), "name" to str("Portable project"), "directory" to str("/private/work"))),
            "providers" to array(provider(baseUrl)), "sessions" to array(parent, child), "agentRuns" to array(run),
            "collections" to obj("agents" to array(obj("id" to str("old-agent"), "name" to str("Historical agent"),
                "systemPrompt" to str(literal), "modelId" to str("group:old-group"))),
                "groups" to array(obj("id" to str("old-group"), "name" to str("Portable group"),
                    "memberModelIds" to array(str("old-provider:model")), "memberCosts" to obj("old-provider:model" to num(3))))),
            "usage" to array(obj("id" to str("old-usage"), "sessionId" to str("old-child"), "inputTokens" to num(7), "outputTokens" to num(2)).patch(refs)),
            "approvals" to array(obj("id" to str("old-approval"), "sessionId" to str("old-child"), "status" to str("approved"), "approved" to bool(true)).patch(refs)))
    }
    private fun modifyRun(source: JsonObject, change: JsonObject) = source.patch(obj("agentRuns" to array(source.a("agentRuns").single().jsonObject.patch(change))))
    private fun modifyChild(source: JsonObject, change: JsonObject) = source.patch(obj("sessions" to array(source.a("sessions")[0], source.a("sessions")[1].jsonObject.patch(change))))
    private fun rejectedUnchanged(service: DesktopService, directory: Path, source: JsonObject) {
        val before = state(service)
        val disk = Files.readString(directory.resolve("workspace.json"))
        val keys = directory.resolve("credentials.json")
        val credentials = if (Files.exists(keys)) Files.readString(keys) else null
        call(service, "POST", "import", obj("data" to backup(source)), expected = 400)
        assertEquals(before, state(service), "Failed import changed memory")
        assertEquals(disk, Files.readString(directory.resolve("workspace.json")), "Failed import changed disk")
        assertEquals(credentials, if (Files.exists(keys)) Files.readString(keys) else null, "Failed import changed credentials")
        assertFalse(Files.exists(directory.resolve(".import-commit.json")))
    }
    private fun assertGraph(state: JsonObject, run: JsonObject, expectedStatus: String = "interrupted", hasRole: Boolean = true) {
        val sessions = state.a("sessions").map { it.jsonObject }.associateBy { it.s("id") }
        val parent = sessions.getValue(run.s("parentSessionId"))
        val child = sessions.getValue(run.s("childSessionId"))
        assertTrue(parent.s("kind") in setOf("", "normal")); assertEquals("subagent", child.s("kind"))
        assertNotEquals(parent.s("id"), child.s("id")); assertEquals(run.s("id"), child.s("agentRunId"))
        assertEquals(parent.s("id"), child.s("parentSessionId")); assertEquals(run.s("agentId"), child.s("agentId"))
        assertFalse(child.b("running")); assertEquals(expectedStatus, run.s("status")); assertEquals("text-only", run.s("capability"))
        assertEquals(literal, run.s("task")); assertEquals(literal, run.s("systemPrompt")); assertEquals("Historical agent", run.s("agentName"))
        assertEquals("HIGH", run.s("thinkingLevel")); assertEquals(300, run["timeoutSeconds"]!!.jsonPrimitive.int)
        assertFalse("requestId" in run); assertFalse("requestHash" in run)
        assertEquals(literal, child.s("title")); assertEquals(literal, parent.s("title"))
        val project = state.a("projects").map { it.jsonObject }.single { it.s("id") == parent.s("projectId") }
        assertEquals("", project.s("directory")); assertEquals(project.s("id"), child.s("projectId")); assertNotEquals("old-project", project.s("id"))
        val groupId = run.s("requestedModelId").removePrefix("group:")
        val group = state["collections"]!!.jsonObject.a("groups").map { it.jsonObject }.single { it.s("id") == groupId }
        val member = group.a("memberModelIds").single().jsonPrimitive.content
        val pid = member.removeSuffix(":model")
        assertNotEquals("old-provider", pid); assertTrue(state.a("providers").any { it.jsonObject.s("id") == pid })
        assertEquals(obj(member to num(3)), group["memberCosts"])
        assertEquals(run.s("requestedModelId"), parent.s("modelId")); assertEquals(parent.s("modelId"), child.s("modelId"))
        assertNotEquals("old-agent", run.s("agentId")); assertNotEquals("old-run", run.s("id"))
        if (hasRole) {
            val role = state["collections"]!!.jsonObject.a("agents").map { it.jsonObject }.single { it.s("id") == run.s("agentId") }
            assertEquals(literal, role.s("systemPrompt")); assertEquals(parent.s("modelId"), role.s("modelId"))
        } else assertFalse(state["collections"]!!.jsonObject.a("agents").any { it.jsonObject.s("id") == run.s("agentId") })
        val message = child.a("messages").single().jsonObject
        assertEquals(literal, message.s("content")); assertEquals("interrupted", message.s("status"))
        assertEquals("interrupted", message.a("attempts").single().jsonObject.s("status"))
        assertEquals(member, message.a("attempts").single().jsonObject.s("modelId"))
        val usage = state.a("usage").map { it.jsonObject }.single { it.s("agentRunId") == run.s("id") }
        assertEquals(child.s("id"), usage.s("sessionId")); assertEquals(7, usage["inputTokens"]!!.jsonPrimitive.int)
        for (record in listOf(message, usage)) {
            assertEquals(run.s("id"), record.s("agentRunId")); assertEquals(parent.s("id"), record.s("parentSessionId"))
            assertEquals(child.s("id"), record.s("childSessionId")); assertEquals(run.s("agentId"), record.s("agentId"))
            assertEquals(member, record.s("modelId")); assertEquals(parent.s("modelId"), record.s("requestedModelId"))
            assertEquals(groupId, record.s("groupId")); assertEquals(pid, record.s("providerId"))
        }
        val approval = state.a("approvals").map { it.jsonObject }.single { it.s("agentRunId") == run.s("id") }
        assertEquals("invalidated", approval.s("status")); assertFalse(approval.b("approved")); assertTrue(approval.b("imported"))
    }

    @Test fun portableRoundTripRemapsAllGraphEdgesAndKeepsTextAndReadOnlyChildren() = withService { source, _ ->
        import(source, graph())
        assertGraph(state(source), state(source).a("agentRuns").single().jsonObject)
        val exported = call(source, "GET", "export")
        for (secret in listOf("private-idempotency-id", "private-fingerprint", "requestId", "requestHash", "backup-test-local-secret", "/private/work"))
            assertFalse(exported.toString().contains(secret), secret)
        withService { target, directory ->
            call(target, "POST", "import", obj("data" to exported))
            val imported = state(target)
            val run = imported.a("agentRuns").single().jsonObject
            assertGraph(imported, run)
            assertNotEquals(state(source).a("agentRuns").single().jsonObject.s("id"), run.s("id"))
            val childPath = "sessions/${run.s("childSessionId") }"
            call(target, "POST", "$childPath/messages", obj("content" to str("must not run")), expected = 409)
            call(target, "PATCH", childPath, obj("kind" to str("normal"), "title" to str("overwrite")), expected = 409)
            call(target, "DELETE", childPath, expected = 409)
            assertGraph(state(target), state(target).a("agentRuns").single().jsonObject)
            val reopened = Store(directory).snapshot()
            assertGraph(reopened, reopened.a("agentRuns").single().jsonObject)
        }
    }

    @Test fun repeatedImportWithLiteralDestinationCollisionsNeverCrossLinksGraphs() = withService { service, _ ->
        // Destination IDs deliberately equal every incoming ID; source-only maps must win.
        val collision = graph("complete")
        for (name in listOf("projects", "providers", "sessions", "agentRuns", "usage", "approvals"))
            collision.a(name).forEach { service.store.put(name, it.jsonObject) }
        for (name in listOf("agents", "groups")) collision["collections"]!!.jsonObject.a(name).forEach { service.store.collectionPut(name, it.jsonObject) }
        service.store.save()
        repeat(2) { import(service, graph()) }
        val result = state(service)
        val runs = result.a("agentRuns").map { it.jsonObject }.filter { it.s("id") != "old-run" }
        assertEquals(2, runs.size)
        runs.forEach { assertGraph(result, it) }
        for (key in listOf("id", "parentSessionId", "childSessionId", "agentId", "requestedModelId"))
            assertEquals(2, runs.map { it.s(key) }.toSet().size, "Cross-linked $key")
        assertEquals(collision.a("agentRuns").single().jsonObject.s("task"), service.store.find("agentRuns", "old-run").s("task"))
    }

    @Test fun importingActiveHistoryMakesNoUpstreamRequestAndCannotResumeChild() {
        val requests = AtomicInteger()
        val upstream = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        upstream.createContext("/") { exchange ->
            requests.incrementAndGet()
            val bytes = "unexpected request".toByteArray()
            exchange.sendResponseHeaders(500, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
        }
        upstream.start()
        try { withService { service, directory ->
            import(service, graph(baseUrl = "http://localhost:${upstream.address.port}/v1"))
            val run = state(service).a("agentRuns").single().jsonObject
            val path = "sessions/${run.s("childSessionId")}/messages"
            call(service, "POST", path, obj("content" to str("do not execute")), expected = 409)
            call(service, "POST", "sessions/${run.s("childSessionId")}/subagent-runs",
                obj("agentId" to str(run.s("agentId")), "task" to str("nested"), "requestId" to str("nested-request")), expected = 409)
            assertEquals(0, requests.get())
            assertTrue(service.store.array("agentRuns").none { it.s("status") == "running" })
            assertEquals("interrupted", Store(directory).array("agentRuns").single().s("status"))
            // The source credential is not restored by portable export either.
            val exported = call(service, "GET", "export")
            withService { target, _ ->
                call(target, "POST", "import", obj("data" to exported))
                assertFalse(state(target).a("providers").single().jsonObject.b("hasKey"))
                Thread.sleep(150) // Allow any erroneously queued asynchronous dispatch to surface.
                assertEquals(0, requests.get())
            }
        } } finally { upstream.stop(0) }
    }

    @Test fun deletedHistoricalRoleIsPreservedAsAnUnboundFreshIdentity() = withService { service, _ ->
        service.store.collectionPut("agents", obj("id" to str("old-agent"), "name" to str("Unrelated destination role")))
        val original = graph()
        val missingRole = original.patch(obj("collections" to original["collections"]!!.jsonObject.patch(obj("agents" to array()))))
        repeat(2) { import(service, missingRole) }
        val result = state(service)
        val runs = result.a("agentRuns").map { it.jsonObject }
        assertEquals(2, runs.map { it.s("agentId") }.toSet().size)
        runs.forEach { assertGraph(result, it, hasRole = false) }
        assertEquals(1, result["collections"]!!.jsonObject.a("agents").size)
    }

    @Test fun graphTamperingMissingEndpointsOrphansAndCyclesAreAtomic() = withService { service, directory ->
        import(service, graph("complete"))
        val valid = graph()
        val parent = valid.a("sessions")[0].jsonObject
        val child = valid.a("sessions")[1].jsonObject
        val run = valid.a("agentRuns").single().jsonObject
        val invalid = listOf(
            valid.patch(obj("sessions" to array(child))),
            valid.patch(obj("sessions" to array(parent))),
            valid.patch(obj("agentRuns" to array())),
            valid.patch(obj("agentRuns" to array(run, run))),
            valid.patch(obj("agentRuns" to array(run, run.patch(obj("id" to str("other-run")))))),
            valid.patch(obj("sessions" to array(parent, child, child))),
            modifyRun(valid, obj("parentSessionId" to str("old-child"))),
            modifyRun(valid, obj("childSessionId" to str("old-parent"))),
            modifyRun(valid, obj("parentSessionId" to str("missing"))),
            modifyRun(valid, obj("childSessionId" to str("missing"))),
            modifyChild(valid, obj("agentRunId" to str("wrong-run"))),
            modifyChild(valid, obj("parentSessionId" to str("wrong-parent"))),
            modifyChild(valid, obj("agentId" to str("wrong-agent"))),
            modifyChild(valid, obj("kind" to str("normal"))),
            modifyChild(valid, obj("kind" to str("unknown"))),
            valid.patch(obj("sessions" to array(parent, JsonObject(child.filterKeys { it != "kind" })))),
            valid.patch(obj("sessions" to array(parent.patch(obj("agentRunId" to str("old-run"))), child))),
            // A fully linked two-node cycle is still forbidden: children cannot be parents.
            valid.patch(obj("sessions" to array(parent.patch(obj("kind" to str("subagent"), "agentRunId" to str("run-two"),
                "parentSessionId" to str("old-child"), "agentId" to str("old-agent"))), child),
                "agentRuns" to array(run, run.patch(obj("id" to str("run-two"), "parentSessionId" to str("old-child"), "childSessionId" to str("old-parent"))))))
        )
        invalid.forEach { rejectedUnchanged(service, directory, it) }
    }

    @Test fun runWhitelistTypesCapabilityTaskBudgetAndTimestampsAreValidatedAtomically() = withService { service, directory ->
        val valid = graph()
        val invalid = listOf(
            obj("capability" to str("tools")), obj("capability" to bool(true)), obj("status" to str("queued")),
            obj("status" to num(1)), obj("task" to str(" ")), obj("task" to str("x".repeat(256 * 1024 + 1))), obj("task" to obj()),
            obj("timeoutSeconds" to num(0)), obj("timeoutSeconds" to num(7201)), obj("timeoutSeconds" to num(1.5)), obj("timeoutSeconds" to str("300")),
            obj("timeoutSeconds" to JsonNull), obj("createdAt" to num(-1)), obj("startedAt" to str("2")), obj("finishedAt" to bool(false)),
            obj("agentId" to str("")), obj("agentName" to num(1)), obj("systemPrompt" to array()), obj("requestedModelId" to obj()),
            obj("thinkingLevel" to str("not-a-level")), obj("thinkingLevel" to bool(false)), obj("error" to obj())
        )
        invalid.forEach { rejectedUnchanged(service, directory, modifyRun(valid, it)) }
        val run = valid.a("agentRuns").single().jsonObject
        for (key in listOf("id", "parentSessionId", "childSessionId", "agentId", "agentName", "task", "requestedModelId", "systemPrompt", "timeoutSeconds", "createdAt", "status", "capability"))
            rejectedUnchanged(service, directory, valid.patch(obj("agentRuns" to array(JsonObject(run.filterKeys { it != key })))))
        // Exercise a late failure after provider credentials, sessions and runs were staged.
        rejectedUnchanged(service, directory, valid.patch(obj("settings" to obj("theme" to str("invalid-theme")))))
        assertTrue(service.store.array("agentRuns").isEmpty())
    }

    @Test fun terminalStatusesBudgetsAndOptionalTimesRoundTripWithoutPrivateOrUnknownRunFields() = withService { service, _ ->
        for ((index, status) in listOf("complete", "error", "stopped", "timed_out", "interrupted").withIndex()) {
            val incoming = modifyRun(graph(status), obj("timeoutSeconds" to num(if (index % 2 == 0) 1 else 7200),
                "finishedAt" to num(3), "error" to str(literal), "remainingMillis" to num(999), "tools" to array(str("shell"))))
            import(service, incoming)
        }
        val result = state(service)
        assertEquals(5, result.a("agentRuns").size)
        result.a("agentRuns").map { it.jsonObject }.forEach { run ->
            assertEquals(3, run["finishedAt"]!!.jsonPrimitive.int); assertEquals(literal, run.s("error"))
            assertFalse("tools" in run); assertFalse("requestId" in run); assertFalse("requestHash" in run)
            val stored = service.store.find("agentRuns", run.s("id"))
            assertFalse("remainingMillis" in stored); assertFalse("tools" in stored)
            assertTrue(stored["timeoutSeconds"]!!.jsonPrimitive.int in setOf(1, 7200))
        }
    }

    @Test fun rawRunningExportKeepsHistoryButFiltersPrivateKeysSecretsAndPaths() = withService { source, _ ->
        val raw = graph()
        for (name in listOf("projects", "providers", "sessions", "agentRuns", "usage", "approvals"))
            raw.a(name).forEach { source.store.put(name, it.jsonObject) }
        for (name in listOf("agents", "groups")) raw["collections"]!!.jsonObject.a(name).forEach { source.store.collectionPut(name, it.jsonObject) }
        source.store.collectionPut("mcp", obj("id" to str("metadata"), "cwd" to str("/private/metadata"),
            "headers" to obj("Authorization" to str("metadata-secret")), "content" to str(literal)))
        val exported = call(source, "GET", "export").jsonObject
        val exportedState = exported["state"]!!.jsonObject
        assertEquals("running", exportedState.a("agentRuns").single().jsonObject.s("status"))
        assertEquals(literal, exportedState.a("agentRuns").single().jsonObject.s("task"))
        assertEquals(literal, exportedState.a("agentRuns").single().jsonObject.s("systemPrompt"))
        for (secret in listOf("private-idempotency-id", "private-fingerprint", "requestId", "requestHash", "backup-test-local-secret", "/private/work", "/private/metadata", "metadata-secret"))
            assertFalse(exported.toString().contains(secret), secret)
        // Export must not mutate the source run or its private retry bookkeeping.
        assertEquals("private-idempotency-id", source.store.find("agentRuns", "old-run").s("requestId"))
        assertEquals("running", source.store.find("agentRuns", "old-run").s("status"))
        withService { target, _ ->
            call(target, "POST", "import", obj("data" to exported))
            assertGraph(state(target), state(target).a("agentRuns").single().jsonObject)
        }
    }

    @Test fun oldBackupWithoutRunsStillImportsButCannotDowngradeAChildToRoot() = withService { service, directory ->
        val old = obj("sessions" to array(obj("id" to str("legacy"), "messages" to array(obj("role" to str("user"), "content" to str(literal))))))
        import(service, old)
        assertEquals(literal, state(service).a("sessions").single().jsonObject.a("messages").single().jsonObject.s("content"))
        assertTrue(state(service).a("agentRuns").isEmpty())
        val graph = graph()
        rejectedUnchanged(service, directory, JsonObject(graph.filterKeys { it != "agentRuns" }))
    }
}

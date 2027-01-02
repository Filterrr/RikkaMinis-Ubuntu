package com.rikkaminis.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** HTTP + real transaction/disk coverage; all imported records are synthetic and inert. */
class AutomationBackupTest {
    private val token = "automation-backup-local-token-123456789"
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private val authored = "\r\n untrusted {\"sessionId\":\"old-step-0\",\"modelId\":\"old-provider:text\",\"requestId\":\"authored-key\",\"path\":\"/keep\"} old-run group:old-group \n"
    private fun array(vararg values: JsonElement) = JsonArray(values.toList())
    private fun call(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonElement {
        val request = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path"))
            .timeout(Duration.ofSeconds(15)).header("Authorization", "Bearer $token")
            .method(method, body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody()).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        return codec.parseToJsonElement(response.body())
    }
    private fun fixture(block: (DesktopService, Path) -> Unit) {
        val directory = Files.createTempDirectory("automation-backup-test-")
        try { DesktopService(Store(directory), token).use { service -> service.start(); block(service, directory) } }
        finally { Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } }
    }
    private fun state(service: DesktopService) = call(service, "GET", "state").jsonObject
    private fun backup(source: JsonObject) = obj("format" to str("rikka-desktop"), "version" to num(1), "state" to source)
    private fun restore(service: DesktopService, source: JsonObject) = call(service, "POST", "import", obj("data" to backup(source)))
    private fun graph(status: String = "running", kind: String = "workflow", baseUrl: String = "http://localhost:9/v1"): JsonObject {
        val count = if (kind == "schedule") 1 else 3
        val statuses = if (status == "running") listOf("complete", "running", "pending") else List(count) { "complete" }
        val steps = (0 until count).map { index -> obj("name" to str("Step ${index + 1}"), "prompt" to str(authored),
            "modelId" to str("group:old-group"), "sessionId" to str("old-step-$index"), "status" to str(if (kind == "schedule") status else statuses[index]),
            "thinkingLevel" to str("HIGH"), "modelIds" to array(str("old-provider:text"))) }
        val sessions = steps.mapIndexed { index, step -> obj("id" to step.getValue("sessionId"), "kind" to str("automation"),
            "automationRunId" to str("old-run"), "automationStepIndex" to num(index), "projectId" to str(""), "title" to str(authored),
            "modelId" to str("group:old-group"), "running" to bool(status == "running"), "createdAt" to num(1), "updatedAt" to num(2),
            "messages" to if (step.s("status") == "pending") array() else array(
                obj("role" to str("user"), "content" to str(authored), "status" to str("complete")),
                obj("role" to str("assistant"), "content" to str(authored), "status" to str(if (step.s("status") == "running") "streaming" else "complete"),
                    "requestedModelId" to str("group:old-group"), "attempts" to array(obj("modelId" to str("old-provider:text"), "status" to str("complete")))))) }
        val config = obj("id" to str("old-source"), "name" to str("Portable $kind"), "enabled" to bool(true),
            "modelId" to str("group:old-group"), "maxMinutes" to num(1)).patch(if (kind == "workflow") obj("steps" to JsonArray(steps.map {
                obj("name" to it.getValue("name"), "prompt" to it.getValue("prompt"), "modelId" to it.getValue("modelId")) }))
            else obj("cron" to str("* * * * *"), "timezone" to str("UTC"), "prompt" to str(authored)))
        val run = obj("id" to str("old-run"), "kind" to str(kind), "sourceId" to str("old-source"), "name" to str("Portable $kind"),
            "revision" to str("frozen-historical-revision"), "input" to str(authored), "status" to str(status), "createdAt" to num(1), "startedAt" to num(2),
            "timeoutSeconds" to num(60), "capability" to str("text-only"), "steps" to JsonArray(steps),
            "requestId" to str("private-idempotency-id"), "requestHash" to str("private-fingerprint"), "executionGrant" to bool(true))
        return obj("providers" to array(obj("id" to str("old-provider"), "name" to str("Synthetic"), "type" to str("openAI"),
            "baseUrl" to str(baseUrl), "models" to array(obj("id" to str("text"))))), "sessions" to JsonArray(sessions), "automationRuns" to array(run),
            "collections" to obj((if (kind == "workflow") "workflows" else "schedules") to array(config),
                "groups" to array(obj("id" to str("old-group"), "name" to str("Portable group"), "memberModelIds" to array(str("old-provider:text")))),
                "mcp" to array(obj("id" to str("old-mcp"), "name" to str("Disabled after restore"), "enabled" to bool(true)))),
            "usage" to array(obj("id" to str("old-usage"), "automationRunId" to str("old-run"), "sessionId" to str("old-step-0"), "modelId" to str("old-provider:text"))),
            "arms" to array(obj("sourceId" to str("old-source"))), "grants" to array(obj("approved" to bool(true))))
    }
    private fun modifyRun(source: JsonObject, change: JsonObject) = source.patch(obj("automationRuns" to array(source.a("automationRuns").single().jsonObject.patch(change))))
    private fun modifySession(source: JsonObject, index: Int, change: JsonObject) = source.patch(obj("sessions" to JsonArray(source.a("sessions").mapIndexed { i, value -> if (i == index) value.jsonObject.patch(change) else value })))
    private fun modifyStep(source: JsonObject, index: Int, change: JsonObject): JsonObject {
        val run = source.a("automationRuns").single().jsonObject
        return modifyRun(source, obj("steps" to JsonArray(run.a("steps").mapIndexed { i, value -> if (i == index) value.jsonObject.patch(change) else value })))
    }
    private fun rejected(service: DesktopService, directory: Path, source: JsonObject) {
        val before = state(service)
        val disk = Files.readString(directory.resolve("workspace.json"))
        val keys = directory.resolve("credentials.json")
        val credentials = if (Files.exists(keys)) Files.readString(keys) else null
        call(service, "POST", "import", obj("data" to backup(source)), 400)
        assertEquals(before, state(service), "Rejected import changed memory")
        assertEquals(disk, Files.readString(directory.resolve("workspace.json")), "Rejected import changed disk")
        assertEquals(credentials, if (Files.exists(keys)) Files.readString(keys) else null, "Rejected import changed credentials")
        assertFalse(Files.exists(directory.resolve(".import-commit.json")))
    }
    private fun assertGraph(state: JsonObject, run: JsonObject, hasSource: Boolean = true) {
        assertEquals("interrupted", run.s("status")); assertNotEquals("old-run", run.s("id"))
        assertEquals(authored, run.s("input")); assertEquals("text-only", run.s("capability"))
        assertFalse("requestId" in run); assertFalse("requestHash" in run); assertFalse("executionGrant" in run)
        val collections = state["collections"]!!.jsonObject
        val name = if (run.s("kind") == "schedule") "schedules" else "workflows"
        assertNotEquals("old-source", run.s("sourceId"))
        if (hasSource) {
            val source = collections.a(name).map { it.jsonObject }.single { it.s("id") == run.s("sourceId") }
            assertFalse(source.b("enabled"))
            if (name == "schedules") assertEquals(authored, source.s("prompt"))
            else assertEquals(authored, source.a("steps").first().jsonObject.s("prompt"))
        } else assertFalse(collections.a(name).any { it.jsonObject.s("id") == run.s("sourceId") })
        val group = collections.a("groups").single().jsonObject
        val model = group.a("memberModelIds").single().jsonPrimitive.content
        assertNotEquals("old-provider:text", model)
        val sessions = state.a("sessions").map { it.jsonObject }.associateBy { it.s("id") }
        run.a("steps").forEachIndexed { index, value ->
            val step = value.jsonObject
            val session = sessions.getValue(step.s("sessionId"))
            assertEquals(authored, step.s("prompt")); assertEquals("group:${group.s("id")}", step.s("modelId"))
            assertEquals(array(str(model)), step.a("modelIds")); assertNotEquals("old-step-$index", step.s("sessionId"))
            assertEquals("automation", session.s("kind")); assertEquals(run.s("id"), session.s("automationRunId"))
            assertEquals(index, session["automationStepIndex"]!!.jsonPrimitive.int)
            assertEquals("", session.s("projectId")); assertFalse(session.b("running"))
            session.a("messages").forEach { assertEquals(authored, it.jsonObject.s("content")); assertFalse("toolInvocations" in it.jsonObject) }
        }
        val usage = state.a("usage").map { it.jsonObject }.single { it.s("automationRunId") == run.s("id") }
        assertEquals(run.a("steps").first().jsonObject.s("sessionId"), usage.s("sessionId")); assertEquals(model, usage.s("modelId"))
        assertTrue(collections.a("mcp").all { !it.jsonObject.b("enabled") })
    }

    @Test fun roundTripRemapsGraphAndPreservesExactAuthoredJsonText() = fixture { source, _ ->
        restore(source, graph())
        val run = state(source).a("automationRuns").single().jsonObject
        assertGraph(state(source), run)
        assertEquals(listOf("complete", "interrupted", "skipped"), run.a("steps").map { it.jsonObject.s("status") })
        assertEquals("Imported history; run was not resubmitted", run.s("error"))
        val exported = call(source, "GET", "export").jsonObject
        val portable = exported["state"]!!.jsonObject
        for (key in listOf("automation", "arms", "automationArms", "grants", "activeRuns")) assertFalse(key in portable)
        assertFalse(exported.toString().contains("private-idempotency-id")); assertFalse(exported.toString().contains("private-fingerprint"))
        fixture { target, directory ->
            call(target, "POST", "import", obj("data" to exported))
            val restored = state(target).a("automationRuns").single().jsonObject
            assertGraph(state(target), restored); assertNotEquals(run.s("id"), restored.s("id"))
            assertGraph(Store(directory).snapshot(), restored)
            val path = "sessions/${restored.a("steps").first().jsonObject.s("sessionId")}"
            call(target, "POST", "$path/messages", obj("content" to str("must not execute")), 409)
            call(target, "PATCH", path, obj("kind" to str("normal")), 409)
            call(target, "DELETE", path, expected = 409)
            assertTrue(state(target)["automation"]!!.jsonObject.a("armed").isEmpty())
        }
    }

    @Test fun deletedSourceNeverBindsDestinationAndKindNamespacesRemainIndependent() = fixture { service, _ ->
        service.store.collectionPut("workflows", obj("id" to str("old-source"), "name" to str("Unrelated destination")))
        for (kind in listOf("workflow", "schedule")) {
            val raw = graph(kind = kind)
            val collection = if (kind == "workflow") "workflows" else "schedules"
            val missing = raw.patch(obj("collections" to raw["collections"]!!.jsonObject.patch(obj(collection to array()))))
            repeat(2) { restore(service, missing) }
        }
        val result = state(service)
        val runs = result.a("automationRuns").map { it.jsonObject }
        assertEquals(4, runs.map { it.s("sourceId") }.toSet().size)
        // Each import has its own provider/group graph; check the historical identities directly.
        runs.forEach { run ->
            assertNotEquals("old-source", run.s("sourceId")); assertEquals("interrupted", run.s("status"))
            val collection = if (run.s("kind") == "workflow") "workflows" else "schedules"
            assertFalse(result["collections"]!!.jsonObject.a(collection).any { it.jsonObject.s("id") == run.s("sourceId") })
        }
        assertEquals("Unrelated destination", service.store.collection("workflows").single().s("name"))
    }

    @Test fun malformedGraphOrScopesAreRejectedWithoutChangingMemoryDiskOrCredentials() = fixture { service, directory ->
        val valid = graph()
        val sessions = valid.a("sessions")
        val run = valid.a("automationRuns").single().jsonObject
        val invalid = listOf(
            valid.patch(obj("sessions" to JsonArray(sessions.drop(1)))),
            valid.patch(obj("sessions" to JsonArray(sessions + sessions[0]))),
            valid.patch(obj("automationRuns" to array())),
            valid.patch(obj("automationRuns" to array(run, run))),
            valid.patch(obj("automationRuns" to array(run, run.patch(obj("id" to str("another-run")))))),
            modifySession(valid, 0, obj("automationRunId" to str("missing"))),
            modifySession(valid, 0, obj("automationStepIndex" to num(1))),
            modifySession(valid, 0, obj("automationStepIndex" to str("0"))),
            modifySession(valid, 0, obj("kind" to str("normal"))),
            modifySession(valid, 0, obj("projectId" to str("some-project"))),
            modifySession(valid, 0, obj("parentSessionId" to str("old-step-1"))),
            modifySession(valid, 0, obj("workspaceTools" to array())),
            modifySession(valid, 0, obj("mcpRefs" to array())),
            modifySession(valid, 0, obj("messages" to array(obj("role" to str("assistant"), "content" to str("x"), "toolTranscript" to array())))),
            modifyStep(valid, 1, obj("sessionId" to str("old-step-0"))),
            modifyStep(valid, 0, obj("modelIds" to array(str("group:old-group")))),
            valid.patch(obj("approvals" to array(obj("id" to str("approval"), "sessionId" to str("old-step-0")))))
        )
        invalid.forEach { rejected(service, directory, it) }
    }

    @Test fun boundsTypesAndCapabilityArePreflighted() = fixture { service, directory ->
        val valid = graph()
        for (change in listOf(obj("capability" to str("tools")), obj("status" to str("queued")), obj("kind" to str("agent")),
            obj("timeoutSeconds" to num(59)), obj("timeoutSeconds" to num(1801)), obj("timeoutSeconds" to num(60.5)),
            obj("timeoutSeconds" to str("60")), obj("input" to str("x".repeat(262145))), obj("input" to obj()),
            obj("createdAt" to num(-1)), obj("stopRequested" to str("true")), obj("steps" to array()), obj("error" to obj())))
            rejected(service, directory, modifyRun(valid, change))
        for (change in listOf(obj("prompt" to str("x".repeat(65537))), obj("prompt" to obj()), obj("name" to str(" ")),
            obj("modelIds" to array()), obj("modelIds" to array(str("old-provider:text"), str("old-provider:text"))), obj("status" to str("queued"))))
            rejected(service, directory, modifyStep(valid, 0, change))
        rejected(service, directory, modifySession(valid, 0, obj("messages" to array(obj("role" to str("assistant"), "content" to str("x".repeat(262145)))))))
        // Late failure exercises Store rollback after sessions/providers have been staged too.
        rejected(service, directory, valid.patch(obj("settings" to obj("theme" to str("invalid")))))
    }

    @Test fun legacyIncompleteDefinitionsRemainInertButUnknownExecutionMetadataIsRejected() = fixture { service, directory ->
        restore(service, obj("collections" to obj("workflows" to array(obj("id" to str("legacy-workflow"), "name" to str("Incomplete legacy"),
            "enabled" to bool(true), "steps" to array(obj("prompt" to str(authored))))),
            "schedules" to array(obj("id" to str("legacy-schedule"), "name" to str("Incomplete schedule"), "enabled" to bool(true))))))
        assertFalse(service.store.collection("workflows").single().b("enabled"))
        assertFalse(service.store.collection("schedules").single().b("enabled"))
        assertEquals(authored, service.store.collection("workflows").single().a("steps").single().jsonObject.s("prompt"))
        val raw = graph()
        val collections = raw["collections"]!!.jsonObject
        val config = collections.a("workflows").single().jsonObject.patch(obj("armed" to bool(true)))
        rejected(service, directory, raw.patch(obj("collections" to collections.patch(obj("workflows" to array(config))))))
    }

    @Test fun runningImportAndRoundTripNeverDispatchProviderOrRestoreArms() {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/") { exchange -> requests.incrementAndGet(); exchange.sendResponseHeaders(500, -1); exchange.close() }
        server.start()
        try { fixture { service, _ ->
            restore(service, graph(kind = "schedule", baseUrl = "http://localhost:${server.address.port}/v1"))
            assertGraph(state(service), state(service).a("automationRuns").single().jsonObject)
            val exported = call(service, "GET", "export")
            fixture { target, _ ->
                call(target, "POST", "import", obj("data" to exported))
                assertTrue(state(target)["automation"]!!.jsonObject.a("armed").isEmpty())
                assertTrue(target.store.array("automationRuns").none { it.s("status") == "running" })
                Thread.sleep(150)
                assertEquals(0, requests.get())
            }
        } } finally { server.stop(0) }
    }

    @Test fun legacyBackupWithoutAutomationStillImportsAndRoutingCannotDowngrade() = fixture { service, directory ->
        restore(service, obj("sessions" to array(obj("id" to str("legacy"), "messages" to array(obj("role" to str("user"), "content" to str(authored)))))))
        assertEquals(authored, state(service).a("sessions").single().jsonObject.a("messages").single().jsonObject.s("content"))
        assertTrue(service.store.array("automationRuns").isEmpty())
        rejected(service, directory, obj("sessions" to array(obj("id" to str("root"), "automationRunId" to str("old-run")))))
    }

    @Test fun sameLiteralSourceIdInBothKindsUsesSeparateNamespacesWithinOneBackup() = fixture { service, _ ->
        val workflow = graph()
        val schedule = graph(kind = "schedule")
        val scheduleRun = schedule.a("automationRuns").single().jsonObject.patch(obj("id" to str("schedule-run"),
            "steps" to array(schedule.a("automationRuns").single().jsonObject.a("steps").single().jsonObject.patch(obj("sessionId" to str("schedule-session"))))))
        val scheduleSession = schedule.a("sessions").single().jsonObject.patch(obj("id" to str("schedule-session"), "automationRunId" to str("schedule-run")))
        val collections = workflow["collections"]!!.jsonObject.patch(obj("schedules" to schedule["collections"]!!.jsonObject.getValue("schedules")))
        val source = workflow.patch(obj("sessions" to JsonArray(workflow.a("sessions") + scheduleSession),
            "automationRuns" to array(workflow.a("automationRuns").single(), scheduleRun), "collections" to collections))
        restore(service, source)
        val result = state(service)
        val runs = result.a("automationRuns").map { it.jsonObject }
        assertEquals(2, runs.size); assertNotEquals(runs[0].s("sourceId"), runs[1].s("sourceId"))
        runs.forEach { run ->
            val collection = if (run.s("kind") == "workflow") "workflows" else "schedules"
            assertTrue(result["collections"]!!.jsonObject.a(collection).any { it.jsonObject.s("id") == run.s("sourceId") })
        }
    }

    @Test fun authorOwnedLegacyStepObjectsAreNotDeepCleanedOrRecursivelyRemapped() = fixture { service, _ ->
        val opaque = obj("prompt" to str(authored), "code" to obj("sessionId" to str("old-step-0"), "requestId" to str("keep-code")),
            "result" to obj("path" to str("/keep/result"), "token" to str("keep-result")),
            "arguments" to obj("modelId" to str("old-provider:text"), "requestHash" to str("keep-argument")))
        val source = obj("collections" to obj("workflows" to array(obj("id" to str("legacy"), "name" to str("Legacy authored data"), "steps" to array(opaque)))))
        restore(service, source)
        assertEquals(opaque, service.store.collection("workflows").single().a("steps").single())
        val exported = call(service, "GET", "export").jsonObject
        assertEquals(opaque, exported["state"]!!.jsonObject["collections"]!!.jsonObject.a("workflows").single().jsonObject.a("steps").single())
        fixture { target, _ ->
            call(target, "POST", "import", obj("data" to exported))
            assertEquals(opaque, target.store.collection("workflows").single().a("steps").single())
        }
    }

    @Test fun automationCannotBeParentOfAnOtherwiseValidSubagentGraph() = fixture { service, directory ->
        val raw = graph()
        val child = obj("id" to str("sub-child"), "kind" to str("subagent"), "agentRunId" to str("sub-run"),
            "parentSessionId" to str("old-step-0"), "agentId" to str("historical-agent"), "messages" to array())
        val run = obj("id" to str("sub-run"), "parentSessionId" to str("old-step-0"), "childSessionId" to str("sub-child"),
            "agentId" to str("historical-agent"), "agentName" to str("Historical"), "task" to str("text only"),
            "requestedModelId" to str("old-provider:text"), "systemPrompt" to str("text only"), "status" to str("complete"),
            "capability" to str("text-only"), "timeoutSeconds" to num(60), "createdAt" to num(1))
        rejected(service, directory, raw.patch(obj("sessions" to JsonArray(raw.a("sessions") + child), "agentRuns" to array(run))))
    }

    @Test fun recoveryOnlyChangesInflightStepsAndPublicOnlyDropsPrivateTopLevelKeys() {
        val raw = graph().a("automationRuns").single().jsonObject
        val recovered = AutomationHistory.recovered(raw, "Service restarted")
        assertEquals("Service restarted; run was not resubmitted", recovered.s("error"))
        assertEquals(raw.a("steps")[0], recovered.a("steps")[0])
        assertEquals(listOf("complete", "interrupted", "skipped"), recovered.a("steps").map { it.jsonObject.s("status") })
        assertEquals(authored, recovered.s("input")); assertEquals(authored, recovered.a("steps")[0].jsonObject.s("prompt"))
        assertEquals(recovered, AutomationHistory.recovered(recovered, "Again"))
        val public = AutomationHistory.public(raw)
        assertFalse("requestId" in public); assertFalse("requestHash" in public)
        assertEquals(raw.a("steps"), public.a("steps")); assertEquals(authored, public.s("input"))
        assertEquals("running", raw.s("status")); assertTrue("requestId" in raw)
    }
}

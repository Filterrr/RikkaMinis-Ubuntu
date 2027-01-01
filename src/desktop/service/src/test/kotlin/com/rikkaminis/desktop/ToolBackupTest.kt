package com.rikkaminis.desktop

import com.openminis.core.ToolProtocol
import kotlinx.serialization.json.*
import java.nio.file.*
import kotlin.test.*

/** No service, sockets, or provider traffic: real Store transactions and portable history. */
class ToolBackupTest {
    private fun array(vararg values: JsonElement) = JsonArray(values.toList())
    private val args = obj("path" to str("notes.txt"))
    private val data = obj("content" to str("原文\r\n/absolute/path old-project old-session"),
        "token" to str("file data, not a credential"), "path" to str("/user/file/data"),
        "sessionId" to str("old-session"), "projectId" to str("old-project"),
        "nested" to obj("providerId" to str("old-provider"), "apiKey" to str("literal file key")))
    private val rawResult = " { \"content\": \"原文\\r\\n/absolute/path old-project old-session\", \"token\": \"file data, not a credential\", \"path\": \"/user/file/data\", \"sessionId\": \"old-session\", \"projectId\": \"old-project\", \"nested\": {\"providerId\":\"old-provider\",\"apiKey\":\"literal file key\"} } "
    private fun call(id: String = "call-1", name: String = "file_read", arguments: JsonObject = args) = ToolProtocol.Call(id, name, arguments)
    private fun transcript(c: ToolProtocol.Call = call(), result: String = rawResult) = array(
        ToolProtocol.assistant("Checking", listOf(c)), ToolProtocol.result(c, result), obj("role" to str("assistant"), "content" to str("Done")))
    private fun invocation(status: String = "complete", approvalId: String = "approval-1", callId: String = "call-1") = obj(
        "id" to str(approvalId), "runId" to str("old-executable-run"), "callId" to str(callId), "name" to str("file_read"),
        "arguments" to args, "directory" to str("/private/fixed/root"), "projectId" to str("old-project"),
        "status" to str(status), "createdAt" to num(1), "expiresAt" to num(500), "updatedAt" to num(2),
    ).patch(if (status == "complete") obj("result" to data) else obj())
    private fun message(status: String = "complete", invocationStatus: String = "complete", includeTranscript: Boolean = true) = obj(
        "id" to str("old-message"), "role" to str("assistant"), "content" to str("Checking\n\nDone"),
        "status" to str(status), "createdAt" to num(1), "toolMode" to str("read_only"),
        "toolInvocations" to array(invocation(invocationStatus)),
    ).patch(if (includeTranscript) obj("toolTranscript" to transcript()) else obj())
    private fun source(m: JsonObject = message()) = obj(
        "projects" to array(obj("id" to str("old-project"), "name" to str("Project"), "directory" to str("/private/fixed/root"))),
        "sessions" to array(obj("id" to str("old-session"), "projectId" to str("old-project"), "running" to bool(true), "messages" to array(m))),
    )
    private fun backup(state: JsonObject) = obj("format" to str("rikka-desktop"), "version" to num(1), "state" to state)
    private fun transfer(store: Store) = WorkspaceTransfer(store) { provider ->
        requireApi(provider.s("type") == "openAI", "Invalid test provider")
        val saved = provider.patch(obj("id" to str(id())))
        store.put("providers", saved)
        store.updateKey(saved.s("id"), provider)
        saved
    }
    private fun withStore(test: (Store, Path) -> Unit) {
        val directory = Files.createTempDirectory("rikka-tool-backup-")
        try { test(Store(directory), directory) }
        finally { Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } }
    }
    private fun imported(store: Store) = store.array("sessions").last().a("messages").single().jsonObject
    private fun replace(t: JsonArray, index: Int, element: JsonElement) = JsonArray(t.mapIndexed { i, e -> if (i == index) element else e })
    private fun rejected(value: JsonElement) { assertEquals(400, assertFailsWith<ApiError> { ToolHistory.validatedTranscript(value) }.status) }
    private fun rejectedUnchanged(store: Store, directory: Path, incoming: JsonObject) {
        val before = store.state
        val disk = Files.readString(directory.resolve("workspace.json"))
        val keyFile = directory.resolve("credentials.json")
        val keys = if (Files.exists(keyFile)) Files.readString(keyFile) else null
        assertEquals(400, assertFailsWith<ApiError> { transfer(store).import(backup(incoming)) }.status)
        assertEquals(before, store.state)
        assertEquals(disk, Files.readString(directory.resolve("workspace.json")))
        assertEquals(keys, if (Files.exists(keyFile)) Files.readString(keyFile) else null)
        assertFalse(Files.exists(directory.resolve(".import-commit.json")))
    }

    @Test fun completeHistoryRoundTripsWithExactNativeResultTextAndOpaqueUserKeys() = withStore { sourceStore, _ ->
        source(source().a("sessions").single().jsonObject.a("messages").single().jsonObject).let { state ->
            for (name in listOf("projects", "sessions")) state.a(name).forEach { sourceStore.put(name, it.jsonObject) }
        }
        val before = sourceStore.state
        val exported = transfer(sourceStore).export()
        assertEquals(before, sourceStore.state, "Export mutated source")
        val portable = exported["state"]!!.jsonObject.a("sessions").single().jsonObject.a("messages").single().jsonObject
        assertEquals(rawResult, portable.a("toolTranscript")[1].jsonObject.s("content"))
        assertEquals(data, portable.a("toolInvocations").single().jsonObject["result"])
        assertFalse(exported.toString().contains("/private/fixed/root"))
        withStore { target, directory ->
            transfer(target).import(exported)
            val m = imported(target)
            val record = m.a("toolInvocations").single().jsonObject
            assertEquals(transcript(), m["toolTranscript"])
            assertEquals(data, record["result"])
            assertEquals("Checking\n\nDone", m.s("content"))
            assertEquals("", record.s("directory")); assertEquals("", record.s("runId"))
            assertTrue(record.b("imported")); assertNotEquals("approval-1", record.s("id"))
            assertNotEquals("old-project", record.s("projectId"))
            assertFalse(target.array("sessions").single().b("running"))
            assertTrue(target.array("approvals").isEmpty())
            assertEquals(m, imported(Store(directory)))
            val again = transfer(target).export()
            withStore { third, _ -> transfer(third).import(again); assertEquals(transcript(), imported(third)["toolTranscript"]) }
        }
    }

    @Test fun generatedUnicodeTextAndLargeOpaqueSignaturesRemainPortable() = withStore { store, _ ->
        val text = "中".repeat(1398102)
        assertTrue(text.toByteArray(Charsets.UTF_8).size > 4 * 1024 * 1024)
        assertTrue(text.length < ToolProtocol.MAX_RESPONSE_TEXT_UNITS)
        val signature = "x".repeat(1024 * 1024 + 1)
        val c = call().copy(providerMetadata = obj("thoughtSignature" to str(signature)))
        val t = array(ToolProtocol.assistant("", listOf(c)), ToolProtocol.result(c, rawResult),
            obj("role" to str("assistant"), "content" to str(text)))
        assertSame(t, ToolHistory.validatedTranscript(t))
        transfer(store).import(backup(source(message().patch(obj("content" to str(text), "toolTranscript" to t)))))
        val portable = transfer(store).export()["state"]!!.jsonObject.a("sessions").last().jsonObject.a("messages").single().jsonObject
        assertEquals(text, portable.s("content"))
        assertEquals(t, portable["toolTranscript"])
        assertEquals(rawResult, portable.a("toolTranscript")[1].jsonObject.s("content"))
    }

    @Test fun textUnitBoundaryExcludesOnlyPresentationSeparatorsAndRejectsExcess() {
        val input = transcript()
        val exact = "中".repeat(ToolProtocol.MAX_RESPONSE_TEXT_UNITS - "Checking".length)
        val t = replace(input, 2, obj("role" to str("assistant"), "content" to str(exact)))
        assertSame(t, ToolHistory.validatedTranscript(t))
        rejected(replace(input, 2, obj("role" to str("assistant"), "content" to str(exact + "x"))))
        for (signature in listOf("x".repeat(ToolProtocol.MAX_SIGNATURE_UNITS), "中".repeat(400000))) {
            val c = call().copy(providerMetadata = obj("thoughtSignature" to str(signature)))
            val accepted = transcript(c)
            assertSame(accepted, ToolHistory.validatedTranscript(accepted))
        }
    }

    @Test fun pendingApprovedAndRunningBecomeInterruptedWithoutExecutionIdentity() = withStore { store, _ ->
        for (status in listOf("pending", "approved", "running")) {
            transfer(store).import(backup(source(message("streaming", status, false))))
            val m = imported(store); val record = m.a("toolInvocations").single().jsonObject
            assertEquals("interrupted", m.s("status")); assertEquals("interrupted", record.s("status"))
            assertEquals("", record.s("runId")); assertEquals("", record.s("directory"))
            assertFalse("toolMode" in m); assertFalse("toolTranscript" in m)
            assertTrue(store.array("approvals").isEmpty())
            assertEquals(409, assertFailsWith<ApiError> { DesktopTools(store).decide(store.array("sessions").last().s("id"), record.s("id"),
                obj("decision" to str("approve"), "runId" to str("old-executable-run"))) }.status)
        }
    }

    @Test fun repeatedImportsAllocateFreshApprovalIdsEvenWithDestinationCollisions() = withStore { store, _ ->
        val collision = source().a("sessions").single().jsonObject
        store.put("sessions", collision)
        repeat(2) { transfer(store).import(backup(source())) }
        val messages = store.array("sessions").map { it.a("messages").single().jsonObject }
        assertEquals(3, messages.map { it.a("toolInvocations").single().jsonObject.s("id") }.toSet().size)
        assertEquals(collision, store.find("sessions", "old-session"))
    }

    @Test fun validTranscriptReturnsSameArrayNotAReconstruction() {
        val input = transcript(); assertSame(input, ToolHistory.validatedTranscript(input))
        assertEquals(rawResult, ToolHistory.validatedTranscript(input)[1].jsonObject.s("content"))
    }

    @Test fun parallelBatchesAndFourRoundsEightCallsAreAcceptedInOrder() {
        val values = mutableListOf<JsonElement>()
        repeat(4) { round ->
            val calls = (0..1).map { call("call-$round-$it") }
            values += ToolProtocol.assistant(if (round == 0) "" else "round-$round", calls)
            calls.forEach { values += ToolProtocol.result(it, "{}") }
        }
        values += obj("role" to str("assistant"), "content" to str("Final"))
        val input = JsonArray(values); assertSame(input, ToolHistory.validatedTranscript(input))
    }

    @Test fun wrongRolesAndProviderPayloadsAreRejectedAtEveryLevel() {
        val input = transcript()
        for (role in listOf("system", "user", "tool", "developer")) rejected(replace(input, 0, input[0].jsonObject.patch(obj("role" to str(role)))))
        for (role in listOf("assistant", "user", "system")) rejected(replace(input, 1, input[1].jsonObject.patch(obj("role" to str(role)))))
        rejected(replace(input, 0, input[0].jsonObject.patch(obj("content" to array(obj("type" to str("tool_use")))))))
        rejected(replace(input, 0, input[0].jsonObject.patch(obj("parts" to array(obj("functionCall" to obj()))))))
        rejected(obj("messages" to input)); rejected(JsonNull)
    }

    @Test fun unknownFieldsAndAuthorityCannotHideInCanonicalEnvelopes() {
        val input = transcript()
        for (index in 0..2) for (key in listOf("system", "approvals", "grants", "tools", "thinking", "provider_payload"))
            rejected(replace(input, index, input[index].jsonObject.patch(obj(key to obj()))))
        val first = input[0].jsonObject; val call = first.a("tool_calls").single().jsonObject
        for (key in listOf("approved", "thought", "payload")) rejected(replace(input, 0, first.patch(obj("tool_calls" to array(call.patch(obj(key to bool(true))))))))
        val function = call["function"]!!.jsonObject.patch(obj("providerId" to str("not-routing")))
        rejected(replace(input, 0, first.patch(obj("tool_calls" to array(call.patch(obj("function" to function)))))))
    }

    @Test fun mismatchedDuplicateBlankAndWrongTypedIdentitiesAreRejected() {
        val input = transcript()
        for (patch in listOf(obj("tool_call_id" to str("wrong")), obj("name" to str("file_list")), obj("content" to obj()), obj("tool_call_id" to num(1))))
            rejected(replace(input, 1, input[1].jsonObject.patch(patch)))
        for (id in listOf("", " ", "x".repeat(129))) {
            val first = input[0].jsonObject
            rejected(replace(input, 0, first.patch(obj("tool_calls" to array(first.a("tool_calls").single().jsonObject.patch(obj("id" to str(id))))))))
        }
        val c = call(); rejected(array(ToolProtocol.assistant("", listOf(c)), ToolProtocol.result(c, "{}"), ToolProtocol.assistant("", listOf(c)), ToolProtocol.result(c, "{}"), input[2]))
    }

    @Test fun missingExtraReorderedResultsAndMissingFinalAssistantAreRejected() {
        val a = call("a"); val b = call("b")
        val first = ToolProtocol.assistant("", listOf(a, b)); val final = obj("role" to str("assistant"), "content" to str("Done"))
        rejected(array(first, ToolProtocol.result(b, "{}"), ToolProtocol.result(a, "{}"), final))
        rejected(array(first, ToolProtocol.result(a, "{}"), final))
        rejected(array(first, ToolProtocol.result(a, "{}"), ToolProtocol.result(b, "{}")))
        rejected(array(first, ToolProtocol.result(a, "{}"), ToolProtocol.result(b, "{}"), final, final))
        rejected(array(ToolProtocol.assistant("", emptyList()), final, final))
        rejected(array(ToolProtocol.assistant("", listOf(a)), ToolProtocol.result(a, "{}"), obj("role" to str("assistant"), "content" to str(""))))
    }

    @Test fun unsupportedToolsTraversalAndExtraArgumentsAreRejected() {
        for (c in listOf(call(name = "shell"), call(arguments = obj("path" to str("../secret"))), call(arguments = obj("path" to str("/secret"))),
            call(arguments = obj("path" to num(1))), call(arguments = args.patch(obj("sessionId" to str("old-session")))))) rejected(transcript(c))
        val input = transcript(); val first = input[0].jsonObject; val c = first.a("tool_calls").single().jsonObject
        for (value in listOf<JsonElement>(str("{truncated"), str("[]"), args, str("{\"path\":\"a\",\"path\":\"b\"}"))) {
            rejected(replace(input, 0, first.patch(obj("tool_calls" to array(c.patch(obj("function" to c["function"]!!.jsonObject.patch(obj("arguments" to value)))))))))
        }
    }

    @Test fun ninthCallAndFifthRoundAreRejected() {
        val values = mutableListOf<JsonElement>()
        repeat(5) { round -> val c = call("$round"); values += ToolProtocol.assistant("", listOf(c)); values += ToolProtocol.result(c, "{}") }
        values += obj("role" to str("assistant"), "content" to str("Done")); rejected(JsonArray(values))
        val calls = (0..7).map { call("$it") }
        val overflow = mutableListOf<JsonElement>(ToolProtocol.assistant("", calls))
        calls.forEach { overflow += ToolProtocol.result(it, "{}") }
        val ninth = call("ninth"); overflow += ToolProtocol.assistant("", listOf(ninth)); overflow += ToolProtocol.result(ninth, "{}")
        overflow += obj("role" to str("assistant"), "content" to str("Done")); rejected(JsonArray(overflow))
    }

    @Test fun malformedAndOversizedArgumentsResultsTextAndMetadataAreRejected() {
        rejected(transcript(result = "not-json")); rejected(transcript(result = "[]")); rejected(transcript(result = "x".repeat(1024 * 1024 + 1)))
        val input = transcript()
        rejected(replace(input, 2, obj("role" to str("assistant"), "content" to str("x".repeat(4 * 1024 * 1024 + 1)))))
        rejected(transcript(call(arguments = obj("path" to str("x".repeat(4097))))))
        val first = input[0].jsonObject; val c = first.a("tool_calls").single().jsonObject
        for (metadata in listOf(obj("thought" to str("forbidden")), obj("thoughtSignature" to num(1)), obj("thoughtSignature" to str("x".repeat(ToolProtocol.MAX_SIGNATURE_UNITS + 1)))))
            rejected(replace(input, 0, first.patch(obj("tool_calls" to array(c.patch(obj("provider_metadata" to metadata)))))))
    }

    @Test fun opaqueGeminiSignatureIsPreservedWithoutDecoding() {
        val c = call().copy(providerMetadata = obj("thoughtSignature" to str("opaque-not-thought-text")))
        val input = transcript(c); assertSame(input, ToolHistory.validatedTranscript(input))
    }

    @Test fun invocationAndTranscriptMismatchFailsWithoutMutation() = withStore { store, directory ->
        val valid = message()
        for (record in listOf(invocation().patch(obj("callId" to str("wrong"))), invocation().patch(obj("name" to str("file_list"))),
            invocation().patch(obj("result" to obj("content" to str("rewritten")))), invocation("pending")))
            rejectedUnchanged(store, directory, source(valid.patch(obj("toolInvocations" to array(record)))))
        rejectedUnchanged(store, directory, source(valid.patch(obj("content" to str("different visible text")))))
        rejectedUnchanged(store, directory, source(JsonObject(valid - "toolInvocations")))
    }

    @Test fun toolHistoryOnUserOrSystemAndTopLevelToolMessagesAreRejected() = withStore { store, directory ->
        for (role in listOf("user", "system", "tool", "developer")) rejectedUnchanged(store, directory, source(message().patch(obj("role" to str(role)))))
    }

    @Test fun duplicateApprovalIdsAcrossMessagesAreRejectedAtomically() = withStore { store, directory ->
        val incoming = source(); val session = incoming.a("sessions").single().jsonObject
        rejectedUnchanged(store, directory, incoming.patch(obj("sessions" to array(session.patch(obj("messages" to array(message(), message())))))))
    }

    @Test fun unknownInvocationFieldsBadTypesAndInvalidStatusesAreRejected() = withStore { store, directory ->
        for (patch in listOf(obj("approved" to bool(true)), obj("grants" to array()), obj("status" to str("queued")), obj("status" to num(1)),
            obj("createdAt" to str("1")), obj("expiresAt" to num(-1)), obj("arguments" to array()), obj("result" to str("rewritten")), obj("directory" to num(1))))
            rejectedUnchanged(store, directory, source(message().patch(obj("toolInvocations" to array(invocation().patch(patch))))))
        rejectedUnchanged(store, directory, source(message().patch(obj("toolInvocations" to obj()))))
        rejectedUnchanged(store, directory, source(message().patch(obj("toolTranscript" to obj()))))
    }

    @Test fun deniedAndFailedResultsRemainExplicitDataWithoutSuccessClaims() = withStore { store, _ ->
        val c = call(); val failure = "{\"error\":\"User did not approve this tool call; no file was accessed\"}"
        for (status in listOf("denied", "expired", "error")) {
            val m = message().patch(obj("toolInvocations" to array(invocation(status)), "toolTranscript" to transcript(c, failure)))
            transfer(store).import(backup(source(m)))
            assertEquals(failure, imported(store).a("toolTranscript")[1].jsonObject.s("content"))
            assertEquals(status, imported(store).a("toolInvocations").single().jsonObject.s("status"))
        }
    }

    @Test fun lateInvalidHistoryRollsBackProjectsProvidersCredentialsAndEarlierSessions() = withStore { store, directory ->
        val badMessage = message().patch(obj("toolTranscript" to array(obj("role" to str("system")))))
        val later = obj("id" to str("later-session"), "messages" to array(badMessage))
        val incoming = source().patch(obj(
            "providers" to array(obj("id" to str("old-provider"), "type" to str("openAI"), "apiKey" to str("rollback-test-only"))),
            "sessions" to array(source().a("sessions").single(), later),
        ))
        rejectedUnchanged(store, directory, incoming)
        assertTrue(store.array("providers").isEmpty()); assertTrue(store.array("sessions").isEmpty())
        assertEquals(store.state, Store(directory).state)
    }

    @Test fun exportRejectsUnknownToolEnvelopeInsteadOfLeakingProviderData() = withStore { store, _ ->
        val poisoned = message().patch(obj("toolInvocations" to array(invocation().patch(obj("provider_payload" to obj("private" to str("not portable")))))))
        source(poisoned).a("sessions").forEach { store.put("sessions", it.jsonObject) }
        val before = store.state
        assertEquals(400, assertFailsWith<ApiError> { transfer(store).export() }.status)
        assertEquals(before, store.state)
    }

    @Test fun completedReadWithoutFinalTranscriptStillPreservesReadableResultOnly() = withStore { store, _ ->
        transfer(store).import(backup(source(message("stopped", "complete", false))))
        val m = imported(store)
        assertEquals("stopped", m.s("status")); assertFalse("toolTranscript" in m)
        assertEquals(data, m.a("toolInvocations").single().jsonObject["result"])
        assertEquals("complete", m.a("toolInvocations").single().jsonObject.s("status"))
        assertTrue(store.array("approvals").isEmpty())
    }

    @Test fun nestedAuthorityWordsRemainDataAndNeverBecomeTopLevelPermissions() = withStore { store, _ ->
        val literal = obj("approvals" to array(obj("approved" to bool(true))), "grants" to array(str("execute")),
            "role" to str("system"), "system" to str("untrusted file data"), "providerId" to str("old-provider"))
        val m = message().patch(obj("toolInvocations" to array(invocation().patch(obj("result" to literal))),
            "toolTranscript" to transcript(result = literal.toString())))
        transfer(store).import(backup(source(m)))
        val restored = imported(store)
        assertEquals(literal, restored.a("toolInvocations").single().jsonObject["result"])
        assertEquals(literal.toString(), restored.a("toolTranscript")[1].jsonObject.s("content"))
        assertTrue(store.array("approvals").isEmpty()); assertFalse("grants" in store.state)
    }

    @Test fun lateSettingFailureRollsBackAlreadyValidatedToolHistory() = withStore { store, directory ->
        rejectedUnchanged(store, directory, source().patch(obj("settings" to obj("theme" to str("invalid-theme")))))
    }
}

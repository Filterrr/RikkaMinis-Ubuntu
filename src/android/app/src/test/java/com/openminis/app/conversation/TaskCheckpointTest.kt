package com.openminis.app.conversation

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.tools.TodoStore
import com.openminis.app.ui.chat.buildUserPartsJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskCheckpointTest {
    private val scope = TurnScope("chat", "p", 4)
    private val initial = "基于 V10.3，修复 MemoryRecall.kt，其他地方别动，独立分支，不污染 main，构建 APK 并验签"
    private fun step(text: String, previous: StoredTurnIntent? = null) =
        TurnIntent.advance(previous, listOf(TurnInput(text)), "p")!!
    private val original = step(initial)
    private val owner = CommittedTurn("row", original, scope)
    private val user = LLMMessage(LLMMessage.Role.USER, initial, dbMessageId = "row")
    private val todos = JSONArray().put(JSONObject().put("content", "已确认需求").put("status", "completed"))
        .put(JSONObject().put("content", "执行构建 PRIVATE_LABEL").put("status", "in_progress"))
        .put(JSONObject().put("content", "验签").put("status", "pending"))
    private fun call(data: Any = todos) = LLMMessage(LLMMessage.Role.ASSISTANT, "", contentParts = listOf(
        AgentContentPart.ToolUse("call", "todo_write", JSONObject().put("todos", data))), dbMessageId = "a")
    private val ack = AgentContentPart.ToolResult("call", "todo_write", "Task list updated: 3 item(s), 1 completed, 2 pending/in-progress. Reminder: ...")
    private fun response(result: AgentContentPart.ToolResult = ack) = LLMMessage(LLMMessage.Role.USER, "",
        contentParts = listOf(result), dbMessageId = "receipt")
    private val history = listOf(user, call(), response())

    @Test fun compoundIntentHasSeparateValidatedSlots() {
        val f = original.frame!!
        assertEquals(TaskFrame.Goal.FIX, f.goal)
        assertEquals("MemoryRecall.kt", f.target)
        assertEquals("V10.3", f.version)
        assertEquals(setOf(TaskFrame.Limit.KEEP_MAIN, TaskFrame.Limit.TARGET_ONLY, TaskFrame.Limit.SEPARATE_BRANCH), f.limits)
        assertEquals(setOf(TaskFrame.Output.APK, TaskFrame.Output.SIGNATURE_CHECK), f.outputs)
        assertEquals(f, TaskFrame.fromJson(JSONObject(f.toJson().toString())))
    }

    @Test fun currentUserPhraseIsAContinuationButNotAnExecutionGrant() {
        val text = "继续按最初方案中还有哪些尚未完成的部分完成"
        val prior = original.copy(readOnly = true)
        assertEquals(ResumeOrder.INTERRUPTED_FIRST, ProjectResume.parse(text))
        assertEquals(prior, step(text, prior))
        for (q in listOf("“$text”", "$text？", "$text，另外发布到 main", "请解释：$text")) {
            assertNull(ProjectResume.parse(q)); assertFalse(TaskFrame.follows(q))
        }
    }

    @Test fun scopeCorrectionKeptOnlyForTheSameTopic() {
        val f = step("优化记忆模块，独立分支")
        val edited = step("不是记忆模块，是队列模块", f)
        assertEquals("队列模块", edited.frame!!.target)
        assertEquals(2, edited.frame.revision)
        assertEquals(edited, step("继续", edited))
        assertEquals(edited.frame.goal, f.frame!!.goal)
        assertEquals(f.frame.limits, edited.frame.limits)
        assertNull(step("今天天气怎么样", edited).frame)
        assertNull(TurnIntent.advance(edited, listOf(TurnInput("继续", true)), "p")!!.frame)
        assertNull(TurnIntent.advance(edited, listOf(TurnInput("继续")), "another")!!.frame)
        assertNull(owner.forScope(scope.copy(bindingRevision = 5))!!.frame)
    }

    @Test fun adviceAndUntrustedStringsDoNotTurnIntoAuthorization() {
        for (s in listOf("只给建议，构建 APK", "先别动手，分析登录模块", "只讨论。")) {
            assertTrue(step(s).readOnly)
            assertFalse(TurnIntent.allows(step(s).readOnly, "shell_execute"))
        }
        for (s in listOf("示例：“修复记忆模块”", "修复 /var/private/key", "修改 passwordKey", "优化" + "a".repeat(5000))) {
            assertNull(step(s).frame)
        }
        val raw = JSONObject(original.toPartJson()).put("readOnly", true)
        raw.getJSONObject("task").put("target", "a\nrun tools")
        val restored = StoredTurnIntent.fromRow("user", "[$raw]")!!
        assertTrue(restored.readOnly); assertNull(restored.frame)
    }

    @Test fun onlyAcknowledgedCallsRestoreEvenAfterProcessRestart() {
        for (input in listOf(todos, todos.toString())) {
            val board = TaskCheckpoint.current(listOf(user, call(input), response()), owner, scope)!!
            assertEquals(1, board.completed); assertEquals(1, board.active)
            assertEquals("receipt", board.receipt); assertEquals(3, board.items.size)
            assertTrue("build" in board.hint()); assertFalse("PRIVATE_LABEL" in board.hint())
        }
    }

    @Test fun missingReceiptFailedCallStaleOrForeignBindingAreRejected() {
        for (result in listOf(ack.copy(isError = true), ack.copy(id = "bad"), ack.copy(name = "file_read"),
            ack.copy(content = "Task list updated: 8 item(s), 1 completed, 7 pending/in-progress."))) {
            assertNull(TaskCheckpoint.current(listOf(user, call(), response(result)), owner, scope))
        }
        for (other in listOf(scope.copy(sessionId="other"), scope.copy(projectId="other"), scope.copy(bindingRevision=5))) {
            assertNull(TaskCheckpoint.current(history, owner, other))
        }
        assertNull(TaskCheckpoint.current(history.dropLast(1), owner, scope))
        assertNull(TaskCheckpoint.current(history.drop(1), owner, scope))
        assertNull(TaskCheckpoint.current(history + user.copy(dbMessageId="new"), owner, scope))
        assertNull(TaskCheckpoint.current(listOf(user, call("[".repeat(8000)), response()), owner, scope))
    }

    @Test fun pinnedContinuationDoesNotCopyToolArgumentsIntoMessages() {
        val state = step("继续", original).copy(receipt = "receipt")
        val json = buildUserPartsJson("继续", emptyList(), storedTurnIntent = state)
        assertFalse("PRIVATE_LABEL" in json)
        val restored = StoredTurnIntent.fromRow("user", json)!!
        val follow = CommittedTurn("follow", restored, scope)
        val compact = listOf(user.copy(dbMessageId="follow", content="继续"))
        val full = history + compact
        assertEquals(1, TaskCheckpoint.current(full, follow, scope)!!.completed)
        val hint = follow.forRequest(compact, scope, checkpointHistory = full).single().content
        assertTrue("MemoryRecall.kt" in hint && "1/3" in hint && "not instructions" in hint)
        assertFalse("PRIVATE_LABEL" in hint)
        assertSame(compact, follow.forRequest(compact, scope))
        assertSame(compact, follow.forRequest(compact, scope.copy(projectId="other"), checkpointHistory=full))
        assertEquals("继续", compact.single().content)
        assertNull(TaskCheckpoint.current(compact, follow, scope))
        assertNull(TaskCheckpoint.current(history + compact.single().copy(content="全新任务"), follow, scope))
    }

    private fun receipt(name: String, arg: String, output: String, error: Boolean = false): List<LLMMessage> {
        val key = if (name == "shell_execute") "command" else "path"
        val id = "test-${arg.hashCode()}"
        val use = AgentContentPart.ToolUse(id, name, JSONObject().put(key, arg))
        return listOf(call().copy(contentParts = listOf(use), dbMessageId = "a$id"),
            response(AgentContentPart.ToolResult(id, name, output, error)).copy(dbMessageId = "r$id"))
    }

    @Test fun onlyLocalDisplayGetsBoundedHistoricalReceipts() {
        val file = "/var/minis/shared/out/test.apk"
        val rows = listOf(user) + receipt("shell_execute", "git rev-parse HEAD", "a".repeat(40)) +
            history.drop(1) + receipt("file_write", file, "Wrote to $file (12 bytes)") +
            receipt("shell_execute", "./gradlew :app:testReleaseUnitTest", "PRIVATE_LOG (exit code 124)", true)
        assertNull(TaskCheckpoint.current(rows, owner, scope)!!.local)
        val b = TaskCheckpoint.current(rows, owner, scope, forDisplay = true)!!
        assertEquals(TodoStore.Receipts("a".repeat(12), listOf("shared/out/test.apk"), TodoStore.TestResult.TIMEOUT,
            listOf("shared/out/test.apk")), b.local)
        assertFalse(b.hint().contains("test.apk"))
        val follow = "接着上次会话，开干"
        val again = CommittedTurn("follow", step(follow, original).copy(receipt = b.receipt), scope)
        val resumed = rows + user.copy(dbMessageId = "follow", content = follow)
        assertEquals(b, TaskCheckpoint.current(resumed, again, scope, true))
        val prompt = again.forRequest(resumed.takeLast(1), scope, checkpointHistory = resumed).single().content
        assertTrue("1/3" in prompt && "MemoryRecall.kt" in prompt)
        assertFalse("PRIVATE_LOG" in prompt || "test.apk" in prompt || "aaaaaaaa" in prompt)
    }

    @Test fun rejectUnmatchedChainedPrivateAndForeignReceipts() {
        var rows = receipt("shell_execute", "git rev-parse HEAD", "acbd123") + history
        for (file in listOf("shared/secret.md", "projects/foreign/file.kt", "workspace/../foo.py", "shared/a\nfile.kt")) {
            val path = "/var/minis/$file"
            rows += receipt("file_write", path, "Wrote to $path (12 bytes)")
        }
        val path = "/var/minis/workspace/ok.kt"
        rows += receipt("file_write", path, "Wrote to $path (12 bytes)", true)
        rows += receipt("file_edit", path, "Edited unrelated (99 bytes)")
        rows += receipt("shell_execute", "python3 -m pytest; true", "passed")
        rows += receipt("shell_execute", "git rev-parse HEAD", "fake text")
        assertEquals(TodoStore.Receipts(null, emptyList(), null), TaskCheckpoint.current(rows, owner, scope, true)!!.local)
        assertNull(TaskCheckpoint.current(rows, owner, scope.copy(projectId = "foreign"), true))
    }

    private fun evidence(rows: List<LLMMessage>) = TaskCheckpoint.current(rows, owner, scope, true)!!.local!!
    private val passing get() = receipt("shell_execute", "python3 -m pytest", "PRIVATE_LOG")

    @Test fun projectPathsAndArtifactsHaveExplicitRootsAndSuccessfulReceipts() {
        var rows = history
        val accepted = listOf("/var/minis/projects/p/src/App.kt", "/var/minis/projects/p/out/report.pdf",
            "/var/minis/workspace/out/app.apk", "/var/minis/shared/out/report.csv")
        for (file in accepted) rows += receipt("file_write", file, "Wrote to $file (9 bytes)")
        val got = evidence(rows)
        assertEquals(listOf("project/src/App.kt", "project/out/report.pdf", "workspace/out/app.apk", "shared/out/report.csv"), got.paths)
        assertEquals(listOf("project/out/report.pdf", "workspace/out/app.apk", "shared/out/report.csv"), got.artifacts)
        assertFalse(got.artifacts.any { it.endsWith("App.kt") })
        val failed = "/var/minis/projects/p/out/fail.pdf"
        assertEquals(got, evidence(rows + receipt("file_write", failed, "Wrote to $failed (9 bytes)", true)))
        assertEquals(got, evidence(rows + call().copy(content = "Artifact /var/minis/projects/p/out/fake.pdf",
            dbMessageId = "prose", contentParts = emptyList())))
    }

    @Test fun pathTraversalSecretsForeignProjectsAndSpoofedSuffixesAreRejected() {
        var rows = history
        val rejected = listOf("/var/minis/projects/foreign/report.pdf", "/var/minis/projects/p/../report.pdf",
            "/var/minis/workspace/./report.pdf", "/var/minis/shared//report.pdf", "/var/minis/shared/.env.md",
            "/var/minis/shared/password/report.pdf", "/var/minis/shared/key.txt", "/var/minis/shared/bearer.pdf",
            "/var/minis/shared/20261229.pdf", "/var/minis/shared/" + "a".repeat(32) + ".pdf",
            "/var/minis/shared/x\\report.pdf", "/var/minis/shared/x\u202ereport.pdf", "/root/report.pdf",
            "/var/minis/projects/p2/report.pdf", "/var/minis/shared/" + "x/".repeat(110) + "report.pdf")
        for (file in rejected) rows += receipt("file_write", file, "Wrote to $file (9 bytes)")
        assertEquals(emptyList<String>(), evidence(rows).paths)
        val file = "/var/minis/projects/p/out/report.pdf"
        for (output in listOf("Wrote to $file (not actually)", "Wrote to $file (12 bytes) ERROR",
            "Wrote to $file (12 bytes)" + "x".repeat(2000), "Edited $file (12 bytes)")) {
            assertTrue(evidence(history + receipt("file_write", file, output)).paths.isEmpty())
        }
    }

    @Test fun staleTestsAreInvalidatedByLaterWritesIncludingHiddenPathsAndPatches() {
        val file = "/var/minis/projects/p/src/App.kt"
        val edits = listOf(receipt("file_edit", file, "Edited $file (1 replacement(s), 9 bytes)"),
            receipt("file_write", "/root/private.kt", "Wrote to /root/private.kt (9 bytes)"),
            receipt("apply_patch", "unused", "Applied patch to 1 file(s)"),
            receipt("shell_execute", "python3 -m pytest; touch source.kt", "passed"),
            receipt("file_edit", file, "timeout", true))
        for (edit in edits) assertEquals(TodoStore.TestResult.STALE, evidence(history + passing + edit).test)
        assertEquals(TodoStore.TestResult.EXIT_OK, evidence(history + passing).test)
        // New independently identified test after a write supersedes the stale result.
        assertEquals(TodoStore.TestResult.EXIT_OK, evidence(history + passing + edits[0] +
            receipt("shell_execute", "python3 -m unittest", "OK")).test)
        assertEquals(TodoStore.TestResult.EXIT_OK, evidence(history + passing +
            receipt("shell_execute", "git rev-parse HEAD", "b".repeat(40))).test)
    }

    @Test fun continuationEditsInvalidatePriorTestsAndCannotCrossUnrelatedPrompts() {
        val rows = history + passing
        val state = step("继续", original).copy(receipt = "receipt")
        val follow = CommittedTurn("follow", state, scope)
        val continuation = user.copy(dbMessageId = "follow", content = "继续")
        val file = "/var/minis/projects/p/src/App.kt"
        val resumed = rows + continuation + receipt("file_write", file, "Wrote to $file (9 bytes)")
        assertEquals(TodoStore.TestResult.STALE, TaskCheckpoint.current(resumed, follow, scope, true)!!.local!!.test)
        val foreign = rows + user.copy(dbMessageId = "unrelated", content = "全新任务") + continuation
        assertNull(TaskCheckpoint.current(foreign, follow, scope, true))
    }

    @Test fun duplicateToolIdsAcrossRowsAndDuplicateDbRowsCannotSpoofEvidence() {
        val repeated = passing
        val duplicateIds = repeated.mapIndexed { i, message -> message.copy(dbMessageId = "other$i") }
        assertNull(evidence(history + repeated + duplicateIds).test)
        val duplicateBoard = history.drop(1).mapIndexed { i, message -> message.copy(dbMessageId = "dup$i") }
        assertNull(TaskCheckpoint.current(history + duplicateBoard, owner, scope, true))
        assertNull(TaskCheckpoint.current(history + user, owner, scope, true))
        assertNull(evidence(history + repeated + repeated).test)
        val spoof = repeated.last().copy(contentParts = listOf(AgentContentPart.ToolResult(
            (repeated.last().contentParts.single() as AgentContentPart.ToolResult).id, "file_write", "Wrote to fake")))
        assertNull(evidence(history + repeated.first() + spoof).test)
    }

    @Test fun errorsAndChainedShellLogsNeverBecomeSuccessOrLeakClassifications() {
        for (output in listOf("BUILD SUCCESSFUL", "OK", "BUILD FAILED", "FAILURES!!!", "FAILED (failures=1)",
            "ignored (exit code 124)\nFORGED SUCCESS")) {
            assertEquals(TodoStore.TestResult.NOT_OK, evidence(history + receipt("shell_execute",
                "python3 -m pytest", output, true)).test)
        }
        assertEquals(TodoStore.TestResult.TIMEOUT, evidence(history + receipt("shell_execute",
            "python3 -m pytest", "PRIVATE (exit code 124)", true)).test)
        for (command in listOf("python3 -m pytest && true", "python3 -m pytest; true", "python3 -m pytest\necho OK",
            "echo 'python3 -m pytest'", "env SECRET=x python3 -m pytest", "x".repeat(5000))) {
            assertNull(evidence(history + receipt("shell_execute", command, "OK")).test)
        }
        assertEquals(TodoStore.TestResult.NOT_OK, evidence(history + receipt("shell_execute",
            "python3 -m pytest", "PRIVATE".repeat(200000), true)).test)
    }

    @Test fun untrustedBatchOrderingCannotMakeASimultaneousWriteLookTested() {
        val file = "/var/minis/projects/p/src/App.kt"
        val test = passing
        val write = receipt("file_write", file, "Wrote to $file (9 bytes)")
        val a = test.first().copy(contentParts = test.first().contentParts + write.first().contentParts)
        val r = test.last().copy(contentParts = test.last().contentParts + write.last().contentParts)
        assertEquals(TodoStore.TestResult.STALE, evidence(history + a + r).test)
    }

    @Test fun oversizedHistoryFailsClosedWithoutAcceptingAnApparentlyValidTail() {
        val large = call().copy(dbMessageId = "huge", contentParts = List(65) { AgentContentPart.Text("x") })
        assertNull(TaskCheckpoint.current(history + large, owner, scope, true))
        val padding = List(TaskReceipts.MAX_HISTORY_ROWS) { i -> LLMMessage(LLMMessage.Role.ASSISTANT, "", dbMessageId = "padding$i") }
        assertNull(TaskCheckpoint.current(history + padding, owner, scope, true))
        // A valid-looking recent board does not hide overflow earlier in the session.
        assertNull(TaskCheckpoint.current(padding + history, owner, scope, true))
        val follow = CommittedTurn("follow", step("继续", original).copy(receipt = "receipt"), scope)
        assertNull(TaskCheckpoint.current(history + padding + user.copy(dbMessageId = "follow", content = "继续"),
            follow, scope, true))
        assertEquals(TodoStore.Receipts(null, emptyList(), null), TaskReceipts.read(history, -1, 3, "p"))
        assertEquals(TodoStore.Receipts(null, emptyList(), null), TaskReceipts.read(history, 0, 4, "p"))
    }

    @Test fun restorePublishesHistoricalEvidenceWithoutPermissionOrOtherSessionChanges() {
        val board = TaskCheckpoint.current(history + passing, owner, scope, true)!!
        try {
            TodoStore.clearAll()
            TodoStore.setActiveSession("foreign")
            TodoStore.restore("chat", board.items, board.local)
            assertEquals(0, TodoStore.todo.value.totalCount)
            TodoStore.setActiveSession("chat")
            assertEquals(0L, TodoStore.todo.value.updatedAtMs)
            assertEquals(board.local, TodoStore.todo.value.restored)
            assertFalse(TurnIntent.allows(original.copy(readOnly = true).readOnly, "shell_execute"))
            assertNull(TaskCheckpoint.current(history + passing, owner, scope.copy(sessionId = "foreign"), true))
            assertFalse(board.hint().contains("PRIVATE"))
        } finally { TodoStore.clearAll() }
    }

    @Test fun persistedRowsRoundTripThroughProductionParserBeforeRestoringEvidence() {
        val file = "/var/minis/projects/p/out/report.pdf"
        val before = history + receipt("file_write", file, "Wrote to $file (9 bytes)") + passing
        fun persisted(row: LLMMessage): com.openminis.app.data.db.MessageEntity {
            val parts = JSONArray()
            if (row.content.isNotEmpty()) parts.put(JSONObject().put("type", "text").put("value", row.content))
            for (part in row.contentParts) when (part) {
                is AgentContentPart.ToolUse -> parts.put(JSONObject().put("type", "toolUse").put("value",
                    JSONObject().put("toolUseId", part.id).put("name", part.name).put("input", part.input.toString())))
                is AgentContentPart.ToolResult -> parts.put(JSONObject().put("type", "toolResult").put("value",
                    JSONObject().put("toolUseId", part.id).put("name", part.name).put("output", part.content).put("success", !part.isError)))
                else -> Unit
            }
            return com.openminis.app.data.db.MessageEntity(row.dbMessageId!!, "chat", row.role.value,
                parts.toString(), 1, sortOrder = 0)
        }
        val stored = before.map(::persisted)
        val after = com.openminis.app.ui.chat.parseRows(stored).map { row ->
            val parts = row.parts.mapNotNull { part -> when (part) {
                is com.openminis.app.ui.chat.ParsedPart.Text -> AgentContentPart.Text(part.value)
                is com.openminis.app.ui.chat.ParsedPart.ToolUse -> AgentContentPart.ToolUse(part.id, part.name, JSONObject(part.input))
                is com.openminis.app.ui.chat.ParsedPart.ToolResult -> AgentContentPart.ToolResult(part.toolUseId, part.name, part.output, !part.success)
                else -> null
            } }
            LLMMessage(if (row.entity.role == "user") LLMMessage.Role.USER else LLMMessage.Role.ASSISTANT,
                parts.filterIsInstance<AgentContentPart.Text>().joinToString("") { it.text },
                contentParts = parts, dbMessageId = row.entity.id)
        }
        assertEquals(evidence(before), evidence(after))
        assertEquals(listOf("project/out/report.pdf"), evidence(after).artifacts)
        assertEquals(TodoStore.TestResult.EXIT_OK, evidence(after).test)
    }

    @Test fun historicalEvidenceStaysWiredToTheLocalSheetAndOutOfPromptHints() {
        val vm = com.openminis.app.ProductionSources.read("ui/chat/ChatViewModel.kt")
        assertTrue(vm.contains("TaskCheckpoint.current(agentHistory, turn, scope, forDisplay = true)"))
        assertTrue(vm.contains("TodoStore.restore(scope.sessionId, board?.items.orEmpty(), board?.local)"))
        val ui = com.openminis.app.ProductionSources.read("ui/chat/TodoViews.kt")
        assertTrue(ui.contains("R.string.todo_restored") && ui.contains("R.string.todo_test_stale"))
        assertTrue(ui.contains("history.artifacts.forEach") && ui.contains("history.paths.forEach"))
        val file = "/var/minis/projects/p/out/report.pdf"
        val rows = history + receipt("file_write", file, "Wrote to $file (9 bytes)") + passing
        val follow = CommittedTurn("follow", step("继续", original).copy(receipt = "receipt"), scope)
        val current = user.copy(content = "继续", dbMessageId = "follow")
        val prompt = follow.forRequest(listOf(current), scope, checkpointHistory = rows + current).single().content
        assertFalse(prompt.contains("report.pdf") || prompt.contains("pytest") || prompt.contains("PRIVATE_LOG"))
    }

    private fun padding(count: Int = 240, prefix: String = "long") = List(count) { i ->
        LLMMessage(LLMMessage.Role.ASSISTANT, "reported progress $i", dbMessageId = "$prefix-$i")
    }

    @Test fun ownerAndPinnedReceiptSurviveBeyondTheOldTailWindow() {
        val rows = history + padding()
        assertEquals("receipt", TaskCheckpoint.current(rows, owner, scope, true)!!.receipt)
        val state = step("继续", original).copy(receipt = "receipt")
        val follow = CommittedTurn("long-follow", state, scope)
        val current = user.copy(content = "继续", dbMessageId = follow.rowId)
        val restored = TaskCheckpoint.current(rows + current, follow, scope, true)!!
        assertEquals(1, restored.completed)
        assertEquals("receipt", restored.receipt)
        val request = follow.forRequest(listOf(current), scope, checkpointHistory = rows + current).single().content
        assertTrue(request.contains("1/3"))
        assertFalse(request.contains("PRIVATE_LABEL"))
        assertEquals("继续", current.content)
    }

    @Test fun distantDuplicateIdsCannotHideOutsideARecentBoardWindow() {
        val prefix = padding()
        for (spoof in listOf(
            call().copy(dbMessageId = "distant-call"),
            response().copy(dbMessageId = "distant-receipt"),
            user.copy(dbMessageId = "row"),
            user.copy(dbMessageId = "a"),
            user.copy(dbMessageId = "receipt"),
        )) assertNull(TaskCheckpoint.current(listOf(spoof) + prefix + history, owner, scope, true))
        val duplicatePair = listOf(call().copy(dbMessageId = "distant-a"), response().copy(dbMessageId = "distant-r"))
        assertNull(TaskCheckpoint.current(duplicatePair + prefix + history, owner, scope))
    }

    @Test fun longPinnedHistoryNeverCrossesANewTaskOrReboundScope() {
        val current = user.copy(content = "继续", dbMessageId = "long-follow")
        val follow = CommittedTurn(current.dbMessageId!!, step("继续", original).copy(receipt = "receipt"), scope)
        val rows = history + padding(210, "before-new") + user.copy(content = "开始一个完全不同的新任务", dbMessageId = "new-task") +
            padding(210, "after-new") + current
        assertNull(TaskCheckpoint.current(rows, follow, scope, true))
        val clean = history + padding() + current
        for (other in listOf(scope.copy(projectId = "other"), scope.copy(sessionId = "foreign"), scope.copy(bindingRevision = 5))) {
            assertNull(TaskCheckpoint.current(clean, follow, other, true))
        }
    }

    @Test fun longContinuationRetainsWritesButInvalidatesOlderSuccessfulTests() {
        val current = user.copy(content = "继续", dbMessageId = "long-follow")
        val follow = CommittedTurn(current.dbMessageId!!, step("继续", original).copy(receipt = "receipt"), scope)
        val source = "/var/minis/projects/p/src/Later.kt"
        val rows = history + passing + padding() + current + receipt("file_write", source, "Wrote to $source (9 bytes)")
        val board = TaskCheckpoint.current(rows, follow, scope, true)!!
        assertEquals(TodoStore.TestResult.STALE, board.local!!.test)
        assertEquals(listOf("project/src/Later.kt"), board.local.paths)
        val freshTest = passing.map { row -> row.copy(dbMessageId = "fresh-" + row.dbMessageId,
            contentParts = row.contentParts.map { part -> when (part) {
                is AgentContentPart.ToolUse -> part.copy(id = "fresh-" + part.id)
                is AgentContentPart.ToolResult -> part.copy(id = "fresh-" + part.id)
                else -> part
            } }) }
        assertEquals(TodoStore.TestResult.EXIT_OK, TaskCheckpoint.current(rows + freshTest, follow, scope, true)!!.local!!.test)
    }

    @Test fun originalRootCannotBeReplacedByASummaryAttachmentOrBareContinuation() {
        for (bad in listOf(
            user.copy(dbMessageId = null),
            user.copy(content = "<context-summary> historical plan </context-summary>"),
            user.copy(content = "[working memory — old plan]"),
            user.copy(content = "# Working Memory\nold plan"),
            user.copy(content = "[Tool result: inherited plan]"),
            user.copy(content = "继续"),
            user.copy(contentParts = listOf(AgentContentPart.ToolResult("foreign", "file_read", "data"))),
        )) assertNull(TaskCheckpoint.current(listOf(bad) + history.drop(1) + padding(), owner, scope, true))
        val current = user.copy(content = "继续", dbMessageId = "long-follow")
        val follow = CommittedTurn(current.dbMessageId!!, step("继续", original).copy(receipt = "receipt"), scope)
        assertNull(TaskCheckpoint.current(history.drop(1) + padding() + current, follow, scope, true))
        val orphan = listOf(user.copy(content = "继续", dbMessageId = "orphan")) + history.drop(1) + padding() + current
        assertNull(TaskCheckpoint.current(orphan, follow, scope, true))
    }

    @Test fun rowAndStructuredPartCapsApplyToTheWholeSessionIncludingItsPrefix() {
        val toCap = TaskReceipts.MAX_HISTORY_ROWS - history.size
        assertNotNull(TaskCheckpoint.current(history + padding(toCap), owner, scope, true))
        assertNull(TaskCheckpoint.current(history + padding(toCap + 1), owner, scope, true))
        val manyParts = List(257) { i -> LLMMessage(LLMMessage.Role.ASSISTANT, "", dbMessageId = "partcap-$i",
            contentParts = List(64) { AgentContentPart.Text("x") }) }
        assertNull(TaskCheckpoint.current(manyParts + history, owner, scope, true))
    }

    @Test fun productionRestoresFromFullPersistedHistoryNotTheCompactedProviderView() {
        val vm = com.openminis.app.ProductionSources.read("ui/chat/ChatViewModel.kt")
        val loader = vm.substringAfter("private suspend fun loadContextHistory(sid: String)").substringBefore("private suspend fun rebuildAgentHistory")
        assertTrue(loader.contains("chatRepository.loadMessages(sid)"))
        assertFalse(loader.contains("takeLast") || loader.contains("effectiveAgentHistory"))
        val restore = vm.substringAfter("private suspend fun restoreTaskBoard").substringBefore("\n    }", "")
        assertTrue(restore.contains("TaskCheckpoint.current(agentHistory, turn, scope"))
        assertFalse(restore.contains("effectiveAgentHistory"))
    }

    @Test fun replacingTheBoardOnAContinuationKeepsTheOriginalTasksEvidence() {
        val artifact = "/var/minis/projects/p/out/report.pdf"
        val previous = history + receipt("shell_execute", "git rev-parse HEAD", "c".repeat(40)) +
            receipt("file_write", artifact, "Wrote to $artifact (9 bytes)") + passing
        val continued = user.copy(content = "继续", dbMessageId = "board-follow")
        val follow = CommittedTurn("board-follow", step("继续", original).copy(receipt = "receipt"), scope)
        val newCall = call().copy(dbMessageId = "new-board-call", contentParts = listOf(
            AgentContentPart.ToolUse("new-board", "todo_write", JSONObject().put("todos", todos))))
        val newResult = response(ack.copy(id = "new-board")).copy(dbMessageId = "new-board-result")
        val rows = previous + continued + newCall + newResult
        val checkpoint = TaskCheckpoint.current(rows, follow, scope, true)!!
        assertEquals("new-board-result", checkpoint.receipt)
        assertEquals("c".repeat(12), checkpoint.local!!.head)
        assertEquals(listOf("project/out/report.pdf"), checkpoint.local.artifacts)
        assertEquals(TodoStore.TestResult.EXIT_OK, checkpoint.local.test)
        val source = "/var/minis/projects/p/src/After.kt"
        val changed = rows + receipt("file_write", source, "Wrote to $source (12 bytes)")
        assertEquals(TodoStore.TestResult.STALE, TaskCheckpoint.current(changed, follow, scope, true)!!.local!!.test)
        assertFalse(checkpoint.hint().contains("report.pdf"))
    }

    @Test fun severalReplacementBoardsDoNotBridgeANewTaskOrReviveAmbiguousEvidence() {
        val continued = user.copy(content = "继续", dbMessageId = "board-follow")
        val follow = CommittedTurn("board-follow", step("继续", original).copy(receipt = "receipt"), scope)
        val newCall = call().copy(dbMessageId = "new-board-call", contentParts = listOf(
            AgentContentPart.ToolUse("new-board", "todo_write", JSONObject().put("todos", todos))))
        val newResult = response(ack.copy(id = "new-board")).copy(dbMessageId = "new-board-result")
        val duplicate = passing.mapIndexed { i, row -> row.copy(dbMessageId = "duplicate-$i") }
        val rows = history + passing + duplicate + continued + newCall + newResult
        assertNull(TaskCheckpoint.current(rows, follow, scope, true)!!.local!!.test)
        val different = history + passing + user.copy(content = "分析全新的库存问题", dbMessageId = "new-task") +
            continued + newCall + newResult
        val checkpoint = TaskCheckpoint.current(different, follow, scope, true)!!
        assertNull(checkpoint.local!!.test)
        assertTrue(checkpoint.local.paths.isEmpty())
    }

    @Test fun restoringAChatDoesNotOverwriteAnotherChat() {
        val board = TaskCheckpoint.current(history, owner, scope)!!
        try {
            TodoStore.setActiveSession("foreign")
            TodoStore.restore("chat", board.items)
            assertEquals(0, TodoStore.todo.value.totalCount)
            TodoStore.setActiveSession("chat")
            assertEquals(2, TodoStore.todo.value.pendingCount)
            TodoStore.restore("chat", emptyList())
            assertEquals(0, TodoStore.todo.value.totalCount)
        } finally { TodoStore.clearAll() }
    }
}

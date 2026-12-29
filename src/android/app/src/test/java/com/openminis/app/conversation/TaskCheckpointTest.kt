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
        assertEquals(TodoStore.Receipts("a".repeat(12), listOf("shared/out/test.apk"), TodoStore.TestResult.TIMEOUT), b.local)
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

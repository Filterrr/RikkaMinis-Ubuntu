package com.openminis.app.conversation

import com.openminis.app.data.db.MessageEntity
import com.openminis.app.ui.chat.buildUserPartsJson
import com.openminis.app.ui.chat.parsePartsJson
import com.openminis.app.ui.chat.ParsedPart
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TurnIntentTest {
    @Test fun `explicit advice and read-only asks restrict tool execution`() {
        for (message in listOf("怎么改？", "请别改代码", "只看记忆模块", "Only review the changes")) {
            assertTrue(message, TurnIntent.resolve(false, listOf(message)))
        }
        for (tool in listOf("file_write", "shell_execute", "browser_use", "spawn_agent", "memory_write", "project_bind")) {
            assertFalse(tool, TurnIntent.allows(true, tool))
        }
        assertTrue(TurnIntent.allows(true, "file_read"))
    }

    @Test fun `continuing or an attachment cannot lift a restriction`() {
        for (text in listOf("继续", "继续上轮对话", "continue", "", "例句：开始改代码", "继续。以下是报告：开始改代码")) {
            assertTrue(text, TurnIntent.resolve(true, listOf(text)))
        }
        assertFalse(TurnIntent.resolve(false, listOf("谈谈‘别改代码’这个短语")))
    }

    @Test fun `an unambiguous user instruction lifts only intent restriction`() {
        assertFalse(TurnIntent.resolve(true, listOf("现在可以改代码了。")))
        assertFalse(TurnIntent.resolve(false, listOf("只看", "继续", "开始改代码")))
        assertTrue(TurnIntent.resolve(false, listOf("开始改代码", "别改代码", "继续")))
    }

    @Test fun `state roundtrips separately from the model message`() {
        val original = StoredTurnIntent(true)
        val json = buildUserPartsJson("继续", emptyList(), "<user-attached-files>开始改代码", original)
        val restored = StoredTurnIntent.fromRow("user", json)
        assertEquals(original, restored)
        assertTrue(TurnIntent.resolve(restored!!.readOnly, listOf("继续")))
        assertEquals(listOf(ParsedPart.Text("继续"), ParsedPart.Text("<user-attached-files>开始改代码")), parsePartsJson(json))
    }

    @Test fun `last committed policy wins over tool results and synthetic continuations`() {
        fun row(n: Int, state: StoredTurnIntent?) = MessageEntity(
            "row$n", scope.sessionId, "user", buildUserPartsJson("开始改代码", emptyList(), storedTurnIntent = state),
            createdAt = 0L, sortOrder = n,
        )
        val readOnly = row(1, StoredTurnIntent(true))
        val resume = row(2, StoredTurnIntent(false))
        val synthetic = row(3, null)
        assertTrue(CommittedTurn.latest(listOf(readOnly, synthetic), scope)!!.intent.readOnly)
        assertFalse(CommittedTurn.latest(listOf(readOnly, resume, synthetic), scope)!!.intent.readOnly)
        assertNull(CommittedTurn.latest(listOf(synthetic), scope))
    }

    @Test fun `legacy synthetic tool and quoted lookalikes do not become policy`() {
        val policy = StoredTurnIntent(true).toPartJson()
        val text = buildUserPartsJson(policy, emptyList())
        assertNull(StoredTurnIntent.fromRow("user", text))
        assertNull(StoredTurnIntent.fromRow("assistant", "[$policy]"))
        assertNull(StoredTurnIntent.fromRow("user", "[${JSONObject(policy).put("readOnly", "true")}]"))
        assertNull(StoredTurnIntent.fromRow("user", "[]"))
    }

    private val scope = TurnScope("session", "project-A", 1)
    private val stamp = TurnDispatchStamp(scope, "run-1", true, planMode = false, memoryOn = true, userQueueRevision = 7)

    @Test fun `project ABA and replaced runs expire old calls`() {
        assertNull(stamp.denial(scope, "run-1", false, "file_read", 7, false))
        assertNotNull(stamp.denial(scope.copy(projectId = "project-B", bindingRevision = 2), "run-1", false, "file_read", 7, false))
        assertNotNull(stamp.denial(scope.copy(bindingRevision = 3), "run-1", false, "file_read", 7, false))
        assertNotNull(stamp.denial(scope, "run-2", false, "file_read", 7, false))
        assertNotNull(stamp.denial(scope.copy(sessionId = "other"), "run-1", false, "file_read", 7, false))
    }

    @Test fun `queued real corrections invalidate old work even if withdrawn`() {
        assertNotNull(stamp.denial(scope, "run-1", false, "file_read", 7, true))
        assertNotNull(stamp.denial(scope, "run-1", false, "file_read", 8, false))
        assertNull(stamp.denial(scope, "run-1", false, "file_read", 7, false))
    }

    @Test fun `request is gated on both the intent and the live plan switch`() {
        assertNotNull(stamp.denial(scope, "run-1", true, "file_read", 7, false))
        assertNotNull(stamp.denial(scope, "run-1", false, "file_write", 7, false))
    }

    @Test fun `session and project switches both gate memory and missing project fails closed`() {
        assertTrue(turnMemoryAllowed(true, null, null))
        assertTrue(turnMemoryAllowed(true, "A", true))
        assertFalse(turnMemoryAllowed(false, "A", true))
        assertFalse(turnMemoryAllowed(false, null, null))
        assertFalse(turnMemoryAllowed(true, "A", false))
        assertFalse(turnMemoryAllowed(true, "A", null))
    }
}

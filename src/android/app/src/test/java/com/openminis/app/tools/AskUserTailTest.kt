package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-ask-user-tail] 尾部恢复判定的契约 —— 移植自上游 1.15
 * InterruptedTailDetector.awaitsUserAnswer 的那条规则。
 *
 * 守的是两个方向都致命的误判：
 *   - 判成"没打断" → 真被系统杀掉的一轮再也捡不回来（恢复横幅不出现）；
 *   - 判成"打断" → 横幅盖在一条还好好等着的提问上，用户一点就把 ask_user
 *     重跑一遍，同一个问题问两次。
 */
class AskUserTailTest {

    @Test
    fun `tail tool_use matching a pending ask is not an interruption`() {
        assertTrue(
            AskUserTail.awaitsAnswer(
                toolUseIds = listOf("call_1"),
                pendingAskToolIds = setOf("call_1"),
            ),
        )
    }

    @Test
    fun `tail tool_use that is not the pending ask stays an interruption`() {
        // 尾部调用的是别的工具，队列里挂的是另一个提问 —— 这一轮确实死了。
        assertFalse(
            AskUserTail.awaitsAnswer(
                toolUseIds = listOf("call_shell"),
                pendingAskToolIds = setOf("call_ask"),
            ),
        )
    }

    @Test
    fun `no pending ask keeps the classic interruption shape`() {
        assertFalse(
            AskUserTail.awaitsAnswer(
                toolUseIds = listOf("call_1"),
                pendingAskToolIds = emptySet(),
            ),
        )
    }

    @Test
    fun `empty tail never awaits an answer`() {
        assertFalse(
            AskUserTail.awaitsAnswer(
                toolUseIds = emptyList(),
                pendingAskToolIds = setOf("call_1"),
            ),
        )
    }

    @Test
    fun `pendingToolIds skips asks without a tool_use id`() {
        // 老调用点（或手搓的提问）没有 id，不能拿来吞掉一个真被杀的轮次。
        val requests = listOf(
            AskUserRequest(
                id = "ask-1",
                question = "Which?",
                options = listOf("A"),
                allowFreeText = false,
                toolUseId = "call_1",
            ),
            AskUserRequest(
                id = "ask-2",
                question = "Again?",
                options = emptyList(),
                allowFreeText = true,
                toolUseId = null,
            ),
            AskUserRequest(
                id = "ask-3",
                question = "Blank?",
                options = emptyList(),
                allowFreeText = true,
                toolUseId = "",
            ),
        )

        assertEquals(setOf("call_1"), AskUserTail.pendingToolIds(requests))
    }

    @Test
    fun `submit records the tool_use id`() {
        val queue = AskUserQueue()
        queue.submit("Which API?", listOf("A", "B"), allowFreeText = false, toolUseId = "call_9")

        assertEquals(setOf("call_9"), AskUserTail.pendingToolIds(queue.requests.value))
    }
}
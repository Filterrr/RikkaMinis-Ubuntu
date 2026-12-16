package com.openminis.app.ui.chat

import com.openminis.app.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-ask-user-timeout] 源码守卫。
 *
 * 背景：`ask_user` 的 schema 明写 `timeout_seconds`（30-1800，默认 300），
 * 内存队列版本用 `withTimeoutOrNull { deferred.await() }` 兑现了它。
 * `4e3827c` 换成 Room 持久化行之后，等待变成 `observeSession(...).first { }`
 * —— 包装没了，没人回答就永久冻死整轮，超时参数变成纯装饰。
 *
 * 这个测试盯的就是那个回归：持久化行必须仍然被 withTimeoutOrNull 包住，
 * 超时后必须落一个 cancelled 状态并回 "No answer"。
 */
class AssistantQuestionTimeoutTest {
    private val chat by lazy { ProductionSources.read("ui/chat/ChatViewModel.kt") }

    private fun askUserBody(): String {
        val start = chat.indexOf("private suspend fun executeAskUserTool(")
        assertTrue("executeAskUserTool not found", start >= 0)
        val end = chat.indexOf("private fun parseAssistantQuestionSteps(", start)
        assertTrue("parseAssistantQuestionSteps not found after ask_user", end > start)
        return chat.substring(start, end)
    }

    @Test fun `durable wait is still wrapped in a timeout`() {
        val body = askUserBody()
        assertTrue(
            "ask_user must keep the schema's timeout_seconds contract — the durable row wait " +
                "has to be wrapped in withTimeoutOrNull, otherwise an unanswered question freezes the turn",
            body.contains("withTimeoutOrNull(timeoutSeconds * 1000L)"),
        )
        assertTrue(
            "timeout_seconds must still be read from the args and clamped to the documented 30-1800 range",
            body.contains("""args.optInt("timeout_seconds", 300).coerceIn(30, 1800)"""),
        )
    }

    @Test fun `timeout degrades to no answer instead of hanging`() {
        val body = askUserBody()
        assertTrue("timeout must return the documented no-answer result", body.contains("No answer: the user did not respond within"))
        assertTrue("timed-out row must be retired, not left pending", body.contains("assistantQuestionRepository.cancel(row.id)"))
        assertTrue(
            "a late answer that lands in the timeout race must win over the cancellation",
            body.contains("settled.status == PendingQuestionEntity.STATUS_ANSWERED"),
        )
    }

    @Test fun `cancellation retires the row and rethrows`() {
        val body = askUserBody()
        assertTrue("cancelling a parked turn must retire its row", body.contains("NonCancellable"))
        assertTrue("the cancellation must still propagate to the caller", body.contains("throw cancelled"))
    }
}

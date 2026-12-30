package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import org.junit.Assert.*
import org.junit.Test

/** Pure decision and source-order contracts, not a device/Compose test. */
class TaskClarificationTest {
    private val empty = TaskClarification.Context(loaded = true)
    private fun reason(text: String, c: TaskClarification.Context = empty) = TaskClarification.reason(text, c)

    @Test fun shortMissingTargetsAskWithoutAnySemanticProvider() {
        for (verb in listOf("修复", "修改", "优化", "检查", "分析"))
            for (objectName in listOf("模块", "页面", "组件", "接口"))
                for (pointer in listOf("这个", "那个"))
                    assertEquals("$verb$pointer$objectName", TaskClarification.Reason.MISSING_TARGET,
                        reason("$verb$pointer$objectName"))
        assertNotNull(reason("请帮我检查一下这个接口。"))
        assertNotNull(reason("  修改那个页面！  "))
    }

    @Test fun explicitOrCompoundInputsAreNeverRewrittenAsMissingTarget() {
        for (text in listOf("修复账单模块", "修改 Ledger.kt", "继续", "按原方案继续", "请只分析这个模块",
            "修复这个模块再打包", "看看修复这个模块", "修复这个模块\n只是示例", "解释‘修复这个模块’",
            "`修复这个模块`", "\"修复这个模块\"", "/learn alias 模块 = 账单模块", "修复这个模块" + "甲".repeat(90)))
            assertNull(text, reason(text))
    }

    @Test fun realContextOrBusyUiSuppressesTheNarrowGuard() {
        val contexts = listOf(empty.copy(loaded = false), empty.copy(hasAttachments = true),
            empty.copy(editing = true), empty.copy(busy = true), empty.copy(hasCurrentTarget = true),
            empty.copy(hasConversation = true))
        for (context in contexts) assertNull(context.toString(), reason("修复这个模块", context))
    }

    @Test fun boundaryWhitespaceCannotBypassComposerPreflight() {
        for (prefix in listOf("", " ", "\n", "\r\n", "\u3000"))
            for (suffix in listOf("\n", "\r", "\r\n", " \n\t", "\u3000\r\n"))
                for (punctuation in listOf("", "。", "！", "？", "?", ".")) {
                    val text = prefix + "修复这个模块" + punctuation + suffix
                    assertEquals(text, TaskClarification.Reason.MISSING_TARGET, reason(text))
                    assertEquals(text, reason(text.trim()), reason(text))
                }
    }

    @Test fun normalizedPreflightPreservesRealContextAndCompoundInput() {
        for (context in listOf(empty.copy(hasAttachments = true), empty.copy(hasConversation = true),
            empty.copy(hasCurrentTarget = true), empty.copy(editing = true), empty.copy(busy = true)))
            for (text in listOf("修复这个模块\n", "\r\n修复这个模块！\r\n"))
                assertNull("$text / $context", reason(text, context))
        for (text in listOf("", " ", "\r\n\t\u3000", "修复这个模块\n先看日志", "修复\n这个模块",
            "修复这个模块\r\n只是示例", "修复账单模块\n", "修改 Ledger.kt\r\n"))
            assertNull(text, reason(text))
    }

    @Test fun normalizationIsIdempotentAndKeepsInteriorLinebreaks() {
        for (text in listOf("", " \r\n\u3000", "修复这个模块\n", "\n修复这个模块\r\n先看日志\t")) {
            val normalized = TaskClarification.normalize(text)
            assertEquals(text.trim(), normalized)
            assertEquals(normalized, TaskClarification.normalize(normalized))
        }
        assertEquals("修复这个模块\r\n先看日志", TaskClarification.normalize("\n修复这个模块\r\n先看日志\t"))
    }

    @Test fun screenChecksBeforeClearingAndVmBeforeQueueOrProvider() {
        val ui = ProductionSources.read("ui/chat/ChatScreen.kt").substringAfter("val sendNow:").substringBefore("val submit =")
        assertTrue(ui.indexOf("clarifyBeforeSend(rawText)") >= 0)
        assertTrue(ui.indexOf("clarifyBeforeSend(rawText)") < ui.indexOf("viewModel.setInputText(\"\")"))
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val entry = vm.substringAfter("internal fun sendMessage(text: String, lessonTrace:").substringBefore("// While streaming")
        assertTrue(entry.contains("if (clarifyBeforeSend(text)) return"))
        assertTrue(entry.contains("val trimmed = com.openminis.app.conversation.TaskClarification.normalize(text)"))
        val guard = vm.substringAfter("internal fun clarifyBeforeSend(text: String)").substringBefore("fun sendMessage(text: String)")
        for (token in listOf("it.scope == scope", "_sessionLoaded.value", "_attachments.value.isNotEmpty()",
            "_editingMessageId.value != null", "promptQueue.value.isNotEmpty()", "hasConversation", "sysmsg_task_target_clarify"))
            assertTrue(token, guard.contains(token))
        for (token in listOf("setInputText", "clearAttachments", "ProjectLessons.change", "SemanticTurnHint", "streamChat", "readOnly = false"))
            assertFalse(token, guard.contains(token))
        assertTrue(guard.contains("TaskClarification.normalize(text)"))
        assertTrue(guard.contains("TaskClarification.reason(normalized,"))
        assertTrue(guard.contains("return clarifyOptionReference(normalized)"))
        val blank = "if (normalized.isEmpty() && _attachments.value.isEmpty()) return true"
        assertTrue(guard.contains(blank))
        assertTrue(guard.indexOf(blank) < guard.indexOf("val missingTarget"))
        assertTrue(ui.indexOf("return@handler") < ui.indexOf("keyboardController?.hide()"))
        assertTrue(ui.indexOf("return@handler") < ui.indexOf("viewModel.sendMessage(rawText"))
        assertFalse(ui.substringBefore("clarifyBeforeSend(rawText)").contains("setInputText"))
    }
}

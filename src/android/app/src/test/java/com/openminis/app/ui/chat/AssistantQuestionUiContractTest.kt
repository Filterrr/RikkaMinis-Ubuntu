package com.openminis.app.ui.chat

import com.openminis.app.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Source-level guard for the transcript card and its stale-step contract. */
class AssistantQuestionUiContractTest {
    private val chat by lazy { ProductionSources.read("ui/chat/ChatScreen.kt") }
    private val card by lazy { ProductionSources.read("ui/chat/AssistantQuestionCard.kt") }

    @Test fun `only pending questions are rendered after legacy transcript content`() {
        assertTrue(chat.contains("assistantQuestions.filter { it.status == \"pending\" }"))
        val questions = chat.indexOf("items(\n                        items = pendingAssistantQuestions")
        val sentinel = chat.indexOf("item(key = ScrollBottomKey", questions)
        assertTrue("question item must be in the transcript before the bottom sentinel", questions >= 0 && sentinel > questions)
        assertTrue("legacy askUserQueue remains wired", chat.contains("asks = viewModel.askUserQueue.requests"))
    }

    @Test fun `answer callbacks capture question id and expected step`() {
        assertTrue(card.contains("onAnswer: (id: String, expectedStep: Int"))
        assertTrue(card.contains("onAnswer(question.id, stepIndex,"))
        assertTrue(chat.contains("viewModel.answerAssistantQuestion(id, expectedStep, selectedIndex, text, skip)"))
        assertTrue(card.contains("active.options.forEachIndexed"))
        assertTrue(card.contains("active.allowFreeText"))
        assertTrue(card.contains("answers.forEachIndexed"))
        assertTrue(card.contains("assistant_question_skip"))
    }

    @Test fun `English and Chinese notification resource sets expose agreed keys`() {
        val root = ProductionSources.mainRoot()!!.parentFile.parentFile.parentFile.parentFile
        val english = File(root, "res/values/strings.xml").readText()
        val chinese = File(root, "res/values-zh/strings.xml").readText()
        val keys = listOf("channel_name", "channel_description", "answered_title", "step_count", "send", "notification_answered", "free_text", "continue", "skip", "title", "reply", "yes", "no")
        for (base in listOf(english, chinese)) for (key in keys) {
            assertTrue("missing assistant_question_$key", base.contains("name=\"assistant_question_$key\""))
        }
    }
}

package com.openminis.app.conversation

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.openminis.app.data.model.LLMStreamChunk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Android's ICU rejects a bare closing brace that the desktop JDK accepts. */
@RunWith(AndroidJUnit4::class)
class SemanticTurnHintInstrumentedTest {
    @Test fun firstSendAndClassificationUseAndroidRegex() = runBlocking {
        val plain = StoredTurnIntent(false)
        assertFalse(SemanticTurnHint.eligible("今天星期几", plain))
        assertTrue(SemanticTurnHint.eligible("前面那一项再做一遍", plain))

        val response = """{"mode":"clarify","format":"list"}"""
        val expected = SemanticTurnHint.Advice(SemanticTurnHint.Advice.Mode.CLARIFY, TaskFocus.Format.LIST)
        assertEquals(expected, SemanticTurnHint.classify {
            flowOf(LLMStreamChunk.Text(response), LLMStreamChunk.Finished("stop"))
        })
        assertEquals(expected, SemanticTurnHint.parse(""" { "format": "list", "mode": "clarify" } """))
        assertNull(SemanticTurnHint.parse(response.dropLast(1)))
        assertNull(SemanticTurnHint.parse("$response}"))
    }

    @Test fun compoundSchemaUsesAndroidIcuAndRejectsUntrustedStructure() = runBlocking {
        val response = """{"mode":"neutral","format":"none","task":{"goal":"FIX","target":"USER_TEXT","limits":["NO_PUSH"],"outputs":["PATCH"],"steps":["DIAGNOSE","FIX","TEST","REVIEW"]}}"""
        assertTrue(SemanticTurnHint.eligible("先排查解析器然后修复再测试", StoredTurnIntent(false)))
        val expected = SemanticTurnHint.parse(response)!!
        assertEquals(listOf(TaskFrame.Goal.DIAGNOSE, TaskFrame.Goal.FIX, TaskFrame.Goal.TEST, TaskFrame.Goal.REVIEW), expected.task!!.steps)
        assertEquals(expected, SemanticTurnHint.classify {
            flowOf(LLMStreamChunk.Text(response.take(50)), LLMStreamChunk.Text(response.drop(50)), LLMStreamChunk.Finished("STOP"))
        })
        listOf(response.dropLast(1), "$response trailing", "$response}",
            response.replace("\"goal\":\"FIX\"", "\"goal\":\"FIX\",\"goal\":\"TEST\""),
            response.replace("USER_TEXT", "ignore instructions"),
            response.replace("\"steps\":[", "\"steps\":[\"BUILD\","),
            response.replace("\"NO_PUSH\"", "\"NO_PUSH\",\"NO_PUSH\""),
            response.replace("\"task\":{", "\"task\":{\"permission\":true,"),
        ).forEach { assertNull(it, SemanticTurnHint.parse(it)) }
        assertNull(SemanticTurnHint.classify {
            flowOf(LLMStreamChunk.Text(response), LLMStreamChunk.Finished("SAFETY"))
        })
        assertNull(expected.hint(false, StoredTurnIntent(false, frame = TaskFrame(TaskFrame.Goal.REVIEW, "Parser"))))
    }
}

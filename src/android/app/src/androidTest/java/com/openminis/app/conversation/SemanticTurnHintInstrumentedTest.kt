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
}

package com.openminis.core

import com.openminis.core.PromptContext.Fragment
import org.junit.Assert.assertEquals
import org.junit.Test

class PromptContextTest {
    @Test fun memoryGateKeepsSessionFragmentsInInputOrder() {
        val fragments = listOf(
            Fragment("project"), Fragment("secret", memory = true), Fragment("skill"),
            Fragment("", memory = true, prefix = "SECRET"), Fragment("integration"),
        )
        assertEquals("base\n\nproject\n\nskill\n\nintegration", PromptContext.append("base", false, fragments))
        assertEquals("base\n\nproject\n\nsecret\n\nskillSECRET\n\nintegration", PromptContext.append("base", true, fragments))
    }

    @Test fun onlyNullIsAbsentAndEmptyTextStillAppendsItsPrefix() {
        for (memoryOn in listOf(false, true)) {
            assertEquals("base", PromptContext.append("base", memoryOn, emptyList()))
            assertEquals("base\n\n", PromptContext.append("base", memoryOn, listOf(Fragment(null), Fragment(""))))
            assertEquals("base", PromptContext.append("base", memoryOn, listOf(Fragment(null, prefix = "never"))))
        }
    }

    @Test fun unicodeWhitespaceAndSeparatorLikeBodyStayVerbatim() {
        val base = "头🐧\r\n"
        val text = "\n\n正文 e\u0301 雪\u0000\r\nRuntime context:\n\t "
        val fragments = listOf(Fragment(text, prefix = "§\r\n"), Fragment("尾", prefix = ""), Fragment("", prefix = "!"))
        assertEquals(base + "§\r\n" + text + "尾!", PromptContext.append(base, true, fragments))
    }

    @Test fun repeatedFragmentsAndCustomMemoryPrefixesAreNotDeduplicated() {
        val fragment = Fragment("x", prefix = "|")
        assertEquals("|x|x", PromptContext.append("", false, listOf(fragment, fragment)))
        assertEquals("", PromptContext.append("", false, listOf(Fragment("", memory = true, prefix = "rollup:"))))
        assertEquals("rollup:", PromptContext.append("", true, listOf(Fragment("", memory = true, prefix = "rollup:"))))
    }
}

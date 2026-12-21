package com.openminis.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPagingLogicTest {

    private fun msg(id: String, role: String, text: String, sources: List<String> = listOf(id)) =
        ChatMessage(id = id, role = role, content = text, sourceDbIds = sources)

    @Test
    fun `older assistant page merges with current assistant boundary`() {
        val older = listOf(
            msg("u1", "user", "hi"),
            msg("a1", "assistant", "part one"),
        )
        val current = listOf(
            msg("a2", "assistant", "part two"),
            msg("u2", "user", "next"),
        )
        val merged = mergeOlderChatMessagesForPaging(older, current)
        assertEquals(3, merged.size)
        assertEquals("assistant", merged[1].role)
        assertTrue(merged[1].content.contains("part one"))
        assertTrue(merged[1].content.contains("part two"))
        assertEquals(listOf("a1", "a2"), merged[1].sourceDbIds)
    }

    @Test
    fun `non assistant boundary simply prepends`() {
        val older = listOf(msg("u1", "user", "old"))
        val current = listOf(msg("u2", "user", "new"))
        assertEquals(listOf("u1", "u2"), mergeOlderChatMessagesForPaging(older, current).map { it.id })
    }
}

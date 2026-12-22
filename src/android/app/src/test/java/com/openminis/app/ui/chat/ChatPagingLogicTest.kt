package com.openminis.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPagingLogicTest {

    private data class Bubble(val id: String, val role: String, val content: String, val sources: List<String>, val error: String? = null)
    private fun msg(id: String, role: String, text: String, sources: List<String> = listOf(id)) =
        Bubble(id, role, text, sources)
    private fun merge(older: List<Bubble>, current: List<Bubble>) = mergeOlderChatPage(
        older, current, { it.role }, { it.content }, { it.sources }, { it.error },
        { first, second, text, sources, error -> first.copy(content = text, sources = sources, error = error) },
    )

    @Test
    fun `older assistant page merges with current assistant boundary`() {
        val older = listOf(msg("u1", "user", "hi"), msg("a1", "assistant", "part one"))
        val current = listOf(msg("a2", "assistant", "part two"), msg("u2", "user", "next"))
        val merged = merge(older, current)
        assertEquals(3, merged.size)
        assertEquals("assistant", merged[1].role)
        assertTrue(merged[1].content.contains("part one"))
        assertTrue(merged[1].content.contains("part two"))
        assertEquals(listOf("a1", "a2"), merged[1].sources)
    }

    @Test
    fun `non assistant boundary simply prepends`() {
        val older = listOf(msg("u1", "user", "old"))
        val current = listOf(msg("u2", "user", "new"))
        assertEquals(listOf("u1", "u2"), merge(older, current).map { it.id })
    }

    @Test
    fun `tool result carried from newer page into older tool use page`() {
        val pages = PagingToolResults<String>()
        // The newer page contains only a tool_result carrier row and no bubble.
        assertEquals(emptyMap<String, String>(), pages.resolvePage(mapOf("call-1" to "FAILED output"), emptySet()))
        val olderResult = pages.resolvePage(emptyMap(), setOf("call-1"))
        assertEquals(mapOf("call-1" to "FAILED output"), olderResult)
    }

    @Test
    fun `tool result on same page is not held as a stale pending result`() {
        val pages = PagingToolResults<String>()
        assertEquals(mapOf("call-1" to "OK"), pages.resolvePage(mapOf("call-1" to "OK"), setOf("call-1")))
        assertEquals(emptyMap<String, String>(), pages.resolvePage(emptyMap(), setOf("call-1")))
    }

    @Test
    fun `page results keep only unmatched ids`() {
        val pages = PagingToolResults<String>()
        pages.resolvePage(mapOf("old" to "old-result", "same" to "new-result"), setOf("same"))
        assertEquals(mapOf("old" to "old-result"), pages.resolvePage(mapOf("old" to "old-result"), setOf("old")))
    }
}

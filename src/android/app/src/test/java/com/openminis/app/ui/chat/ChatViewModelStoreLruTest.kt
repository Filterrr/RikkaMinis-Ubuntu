package com.openminis.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatViewModelStoreLruTest {

    @Test
    fun `store eviction is bounded and skips protected active session`() {
        val original = ChatViewModelStore.hasActiveWorkProvider
        val ids = (1..10).map { "lru-$it" }
        try {
            ChatViewModelStore.hasActiveWorkProvider = { false }
            ChatViewModelStore.setActiveSession(null)
            for (id in ChatViewModelStore.activeSessionIds()) {
                ChatViewModelStore.release(id)
            }
            // Seed all ten stores without triggering the opportunistic trim.
            for (id in ids) ChatViewModelStore.ownerFor(id)
            ChatViewModelStore.evictInactiveStores(maxRetained = 100)
            ChatViewModelStore.setActiveSession("lru-10")
            // setActiveSession trims to the production cap (6) first.
            assertEquals(6, ChatViewModelStore.activeSessionIds().count { it.startsWith("lru-") })
            val evicted = ChatViewModelStore.evictInactiveStores(maxRetained = 3)
            assertEquals(3, evicted)
            assertEquals(3, ChatViewModelStore.activeSessionIds().count { it.startsWith("lru-") })
            assertTrue(ChatViewModelStore.activeSessionIds().contains("lru-10"))
        } finally {
            for (id in ids) ChatViewModelStore.release(id)
            ChatViewModelStore.setActiveSession(null)
            ChatViewModelStore.hasActiveWorkProvider = original
        }
    }
}

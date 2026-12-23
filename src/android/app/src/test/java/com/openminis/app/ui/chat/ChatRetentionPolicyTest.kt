package com.openminis.app.ui.chat

import com.openminis.app.ProductionSources
import org.junit.Assert.*
import org.junit.Test

class ChatRetentionPolicyTest {
    private fun retain(
        text: String = "",
        attachments: Boolean = false,
        writers: Boolean = false,
        title: Boolean = false,
        saving: Boolean = false,
    ) = ChatRetentionPolicy.shouldRetain(writers, text, attachments, title, saving)

    @Test fun `ordinary input and whitespace cannot be evicted`() {
        assertTrue(retain(text = "unsent user input"))
        assertTrue(retain(text = " \n\t"))
    }

    @Test fun `attachment only composer cannot be evicted`() {
        assertTrue(retain(attachments = true))
    }

    @Test fun `title outlives streaming and remains protected`() {
        assertTrue(retain(writers = false, title = true))
        assertFalse(retain(writers = false, title = false))
    }

    @Test fun `pending persistence is protected even after composer cleared`() {
        assertTrue(retain(saving = true))
    }

    @Test fun `writers remain protected and clean idle sessions are evictable`() {
        assertTrue(retain(writers = true))
        assertFalse(retain())
    }

    @Test fun `production eviction callback uses full retention policy`() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val start = vm.indexOf("internal fun hasActiveBackgroundWork()")
        assertTrue(start >= 0)
        val end = vm.indexOf("val workflowExecutionScope", start)
        val body = vm.substring(start, end)
        assertTrue("ChatRetentionPolicy.shouldRetain" in body)
        for (required in listOf("_inputText.value", "_attachments.value", "titleGenerationInFlight", "composerWriteJob", "newSessionJob", "hasActiveWriters()")) {
            assertTrue("retention must inspect $required", required in body)
        }
        assertTrue(vm.contains("registerActiveWorkCheck(sessionId) { hasActiveBackgroundWork() }"))
        assertTrue(Regex("@Volatile\\s+private var titleGenerationInFlight").containsMatchIn(vm))
    }
}

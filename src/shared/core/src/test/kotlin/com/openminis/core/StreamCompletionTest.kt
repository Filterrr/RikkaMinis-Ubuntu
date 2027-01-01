package com.openminis.core

import kotlinx.serialization.json.*
import kotlin.test.*

class StreamCompletionTest {
    @Test fun acceptsOnlyExplicitProviderTerminalSignals() {
        assertTrue(ProviderProtocol.delta("compatible", "[DONE]").done)
        assertTrue(ProviderProtocol.delta("compatible", """{"choices":[{"delta":{},"finish_reason":"stop"}]}""").done)
        assertFalse(ProviderProtocol.delta("compatible", """{"choices":[{"delta":{"content":"partial"},"finish_reason":null}]}""").done)
        assertTrue(ProviderProtocol.delta("anthropic", """{"type":"message_stop"}""").done)
        assertFalse(ProviderProtocol.delta("anthropic", """{"type":"content_block_stop"}""").done)
        assertTrue(ProviderProtocol.delta("gemini", """{"candidates":[{"finishReason":"STOP"}]}""").done)
        assertFalse(ProviderProtocol.delta("gemini", """{"candidates":[{"content":{"parts":[{"text":"partial"}]}}]}""").done)
    }

    @Test fun textAndCompletionIgnoreOtherCandidatesRegardlessOfArrayOrder() {
        val openai = """{"choices":[{"index":1,"delta":{"content":"wrong"},"finish_reason":"stop"},{"index":0,"delta":{"content":"right"}}]}"""
        assertEquals("right", ProviderProtocol.delta("openAI", openai).text)
        assertFalse(ProviderProtocol.delta("openAI", openai).done)
        val gemini = """{"candidates":[{"index":1,"content":{"parts":[{"text":"wrong"}]},"finishReason":"STOP"},{"index":0,"content":{"parts":[{"text":"right"}]}}]}"""
        assertEquals("right", ProviderProtocol.delta("gemini", gemini).text)
        assertFalse(ProviderProtocol.delta("gemini", gemini).done)
        assertEquals("", ProviderProtocol.delta("openAI", """{"choices":[{"index":3,"delta":{"content":"wrong"}}]}""").text)
        assertEquals("", ProviderProtocol.delta("gemini", """{"candidates":[{"index":3,"finishReason":"STOP"}]}""").text)
        assertEquals("", ProviderProtocol.delta("openAI", """{"choices":[{"delta":{"content":"ambiguous"}},{"delta":{"content":"ambiguous"}}]}""").text)
    }

    @Test fun upstreamErrorIsStructuredWithoutEchoingProviderText() {
        val failure = assertFailsWith<ProviderProtocol.UpstreamError> {
            ProviderProtocol.delta("compatible", """{"error":{"message":"synthetic-key-do-not-echo"}}""")
        }
        assertFalse(failure.message.orEmpty().contains("synthetic-key"))
        assertFailsWith<IllegalArgumentException> { ProviderProtocol.delta("compatible", "not-json") }
    }
}

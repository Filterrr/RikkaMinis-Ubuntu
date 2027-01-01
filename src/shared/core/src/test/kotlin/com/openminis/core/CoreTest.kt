package com.openminis.core

import com.openminis.app.data.model.*
import kotlinx.serialization.json.*
import kotlin.test.*

class CoreTest {
    @Test fun preservesModelAndThinkingBehavior() {
        assertEquals(ThinkingLevel.XHIGH, ThinkingLevel.decoded("future-level"))
        assertEquals(ThinkingLevel.HIGH, ThinkingLevel.decoded(" high "))
        assertEquals(ThinkingLevel.XHIGH, Json.decodeFromString(ThinkingLevelSerializer, "\"unknown\""))
        assertEquals(400_000, LLMModel("gpt-5-test", "Test", "OpenAI").contextWindowTokens)
        assertEquals(123, LLMModel("test", "Test", "Custom", contextWindow = 123).contextWindowTokens)
        assertFalse(LLMModel("image", "Image", "Custom", outputModalities = listOf("image_output")).isTextOutput)
        assertTrue(LLMModel("text", "Text", "Custom").isTextOutput)
        val model = LLMModel.claudeSonnet46
        assertEquals(model, Json.decodeFromString(LLMModel.serializer(), Json.encodeToString(LLMModel.serializer(), model)))
    }
    @Test fun decodesAllWireFormats() {
        assertEquals("hi", ProviderProtocol.delta("openAI", """{"choices":[{"delta":{"content":"hi"}}]}""").text)
        assertEquals("hi", ProviderProtocol.delta("anthropic", """{"type":"content_block_delta","delta":{"text":"hi"}}""").text)
        assertEquals("hi", ProviderProtocol.delta("gemini", """{"candidates":[{"content":{"parts":[{"text":"private","thought":true},{"text":"hi"}]}}]}""").text)
        assertEquals(7L, ProviderProtocol.delta("openAI", """{"usage":{"prompt_tokens":7,"completion_tokens":2}}""").inputTokens)
        assertTrue(ProviderProtocol.delta("openAI", "[DONE]").done)
        assertFails { ProviderProtocol.delta("anthropic", """{"type":"error","error":{"message":"secret"}}""") }
    }
    @Test fun buildsProviderRequestsAndParsesSse() {
        val messages = Json.parseToJsonElement("""[{"role":"assistant","content":"Hello"}]""").jsonArray
        assertEquals("model", ProviderProtocol.request("gemini", "m", messages, "s")["contents"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("s", ProviderProtocol.request("anthropic", "m", messages, "s")["system"]!!.jsonPrimitive.content)
        assertEquals(2, ProviderProtocol.request("compatible", "m", messages, "s")["messages"]!!.jsonArray.size)
        val events = mutableListOf<String>(); val decoder = SseDecoder { events += it }
        listOf(": ping", "event: message", "data: first\r", "data: second\r", "\r", "data: final").forEach(decoder::line)
        decoder.flush()
        assertEquals(listOf("first\nsecond", "final"), events)
    }
}

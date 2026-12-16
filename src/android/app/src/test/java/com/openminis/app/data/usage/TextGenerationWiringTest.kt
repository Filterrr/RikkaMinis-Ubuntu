package com.openminis.app.data.usage

import com.openminis.app.ProductionSources
import com.openminis.app.tools.SubagentSourceText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 源码契约守卫：测速必须"谁看见谁打点"。
 * 真正的行为由 TextGenerationTimingTest 用真实计时器钉住；这里只防止接线被
 * 悄悄改回去（比如有人图省事又在消费侧取时钟、或者又把 durationMs 当速度）。
 */
class TextGenerationWiringTest {
    private fun src(path: String) =
        SubagentSourceText.stripComments(ProductionSources.read(path)).replace(Regex("\\s+"), " ")

    @Test
    fun `every streaming provider stamps the producer-side monotonic clock`() {
        val files = listOf(
            "provider/openai/OpenAIProvider.kt",
            "provider/anthropic/AnthropicProvider.kt",
            "provider/gemini/GeminiProvider.kt",
            "provider/antigravity/AntigravityProvider.kt",
        )
        for (f in files) {
            val text = src(f)
            assertTrue("$f 必须在读到 SSE 行后立刻取单调时钟", text.contains("System.nanoTime()"))
            assertTrue("$f 的文本块必须带 producer 时间戳", text.contains("LLMStreamChunk.Text("))
            assertTrue("$f 的文本块必须带 producer 时间戳", text.contains("eventReceivedAtNanos"))
        }
    }

    @Test
    fun `worker measures instead of the buffered consumer`() {
        val worker = src("sandbox/offload/ModelExecutionService.kt")
        assertTrue("worker 必须在 provider 流外包一层计时", worker.contains(".measureTextGeneration("))
        // 计时器本身不许再持有自己的时钟——那正是把网络间隔抹成微秒的老 bug。
        val timer = src("data/usage/TextGenerationTiming.kt")
        assertFalse("计时器不得自己取时钟", timer.contains("System.nanoTime()"))
        assertTrue("没有 producer 时间戳就判无效", timer.contains("val ns = chunk.receivedAtNanos"))
        assertTrue("拿不到精确数只能按字符占比折算", timer.contains("timedChars"))
    }

    @Test
    fun `non-text model output invalidates the text-only rate`() {
        val timer = src("data/usage/TextGenerationTiming.kt")
        assertTrue(timer.contains("LLMStreamChunk.NonTextOutput -> mixed = true"))
        // Gemini/Antigravity 的流式渲染会丢媒体，只能在原始 JSON 上判。
        assertTrue(src("provider/gemini/GeminiProvider.kt").contains("containsNonTextModelOutput(json)"))
        assertTrue(src("provider/antigravity/AntigravityProvider.kt").contains("containsNonTextModelOutput(chunk)"))
    }

    @Test
    fun `sample is persisted next to the billing usage and never replaces it`() {
        val vm = src("ui/chat/ChatViewModel.kt")
        assertTrue(vm.contains("var generationTiming: TextGenerationSample? = null"))
        assertTrue(vm.contains("is LLMStreamChunk.GenerationTiming ->"))
        assertTrue(vm.contains("generationTiming = generationTiming,"))
        assertTrue("样本要落进 token_usage JSON", vm.contains("put(\"generationTiming\", sample.toJson())"))
        // 账单字段照旧写，不能被计时事件顶掉。
        assertTrue(vm.contains(".put(\"latestContextTokens\", it.latestContextTokens)"))
    }

    @Test
    fun `session speed comes only from clean worker samples`() {
        val vm = src("ui/chat/ChatViewModel.kt")
        assertTrue(vm.contains("TextGenerationSpeed.fromUsageJsons(usages)"))
        assertFalse("旧 durationMs 含 TTFT，不准再当速度分母", vm.contains("speedDurMs"))
        val sheet = src("ui/chat/TokenUsageSheet.kt")
        assertTrue("拿不到干净样本要老实显示破折号", sheet.contains("speed == null -> \"—\""))
        assertTrue("估算档必须标 ≈", sheet.contains("≈%.1f tok/s"))
    }

    @Test
    fun `timing metadata survives the worker jsonl hop`() {
        val codec = src("sandbox/offload/ChatStreamJsonl.kt")
        assertTrue(codec.contains("\"generation_timing\""))
        assertTrue(codec.contains("put(\"producer_ns\", it)"))
        assertTrue(codec.contains("put(\"token_count\", it)"))
    }
}

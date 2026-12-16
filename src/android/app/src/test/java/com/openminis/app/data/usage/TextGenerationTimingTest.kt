package com.openminis.app.data.usage

import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.data.model.LLMMediaAttachment
import com.openminis.app.data.model.LLMUsage
import com.openminis.app.sandbox.offload.ChatStreamJsonl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TextGenerationTimingTest {
    private val second = 1_000_000_000L

    private fun usage(out: Int = 100, reasoning: Int? = null, excludes: Boolean = false) =
        LLMStreamChunk.Usage(
            LLMUsage(20, out, reasoningOutputTokens = reasoning, outputTokensExcludeReasoning = excludes),
        )

    /**
     * Baseline exact-tier response: first chunk carries an upstream count of 30,
     * last chunk at +2s, billed output 100 → timed 70 tokens over 2s = 35 tok/s.
     */
    private fun sample(
        out: Int = 100,
        reasoning: Int? = null,
        thinkingRequested: Boolean = false,
        excludes: Boolean = false,
        prefix: List<LLMStreamChunk> = emptyList(),
        suffix: List<LLMStreamChunk> = emptyList(),
    ): TextGenerationSample? {
        val timer = TextGenerationTimer(thinkingRequested)
        timer.observe(LLMStreamChunk.Started)
        prefix.forEach { timer.observe(it) }
        timer.observe(LLMStreamChunk.Text("first", 10 * second, 30))
        timer.observe(LLMStreamChunk.Text("last", 12 * second, 70))
        suffix.forEach { timer.observe(it) }
        timer.observe(LLMStreamChunk.Finished("stop"))
        timer.observe(usage(out, reasoning, excludes))
        return timer.sample()
    }

    private fun row(sample: TextGenerationSample?, out: Int = 100, legacyMs: Long = 123456L): String =
        JSONObject().put("outputTokens", out).put("durationMs", legacyMs)
            .apply { sample?.let { put("generationTiming", it.toJson()) } }.toString()

    // ── Exact tier ───────────────────────────────────────────────────────

    @Test
    fun `exact tier subtracts every first chunk token and ignores ttft`() {
        val s = sample()!!
        assertEquals(100, s.outputTokens)
        assertEquals(30, s.firstChunkTokens)
        assertEquals(70, s.timedTokens)
        assertEquals(2 * second, s.durationNanos)
        assertEquals(2, s.textChunks)
        assertFalse(s.estimated)
        val speed = TextGenerationSpeed.fromUsageJsons(listOf(row(s)))
        assertEquals(35.0, speed.tokensPerSecond!!, 0.0001)
        assertFalse(speed.approximate)
    }

    @Test
    fun `first chunk token count is subtracted in full not just one token`() {
        // A 99-token first chunk followed by 1 token must read ~0.5 tok/s, not 50.
        val timer = TextGenerationTimer()
        timer.observe(LLMStreamChunk.Started)
        timer.observe(LLMStreamChunk.Text("big", 10 * second, 99))
        timer.observe(LLMStreamChunk.Text("x", 12 * second, 1))
        timer.observe(LLMStreamChunk.Finished("stop"))
        timer.observe(usage())
        val s = timer.sample()!!
        assertEquals(1, s.timedTokens)
        assertEquals(0.5, TextGenerationSpeed.fromUsageJsons(listOf(row(s))).tokensPerSecond!!, 0.0001)
    }

    // ── Estimated tier ───────────────────────────────────────────────────

    @Test
    fun `missing upstream counts fall back to a character share and are flagged`() {
        val timer = TextGenerationTimer()
        timer.observe(LLMStreamChunk.Started)
        timer.observe(LLMStreamChunk.Text("0123456789", 10 * second, null)) // 10 chars
        timer.observe(LLMStreamChunk.Text("abcdefghijklmnopqrstuvwxyz0123", 12 * second, null)) // 30 chars
        timer.observe(LLMStreamChunk.Finished("stop"))
        timer.observe(usage())
        val s = timer.sample()!!
        assertTrue(s.estimated)
        assertEquals(30, s.timedChars)
        assertEquals(40, s.totalChars)
        assertEquals(75, s.timedTokens) // 100 * 30 / 40
        val speed = TextGenerationSpeed.fromUsageJsons(listOf(row(s)))
        assertEquals(37.5, speed.tokensPerSecond!!, 0.0001)
        assertTrue("估算档必须能被界面识别出来", speed.approximate)
    }

    @Test
    fun `single text chunk is not measurable in either tier`() {
        val timer = TextGenerationTimer()
        timer.observe(LLMStreamChunk.Started)
        timer.observe(LLMStreamChunk.Text("all at once", 10 * second, 5))
        timer.observe(LLMStreamChunk.Finished("stop"))
        timer.observe(usage())
        assertNull(timer.sample())
    }

    @Test
    fun `missing producer clock is not measurable`() {
        val timer = TextGenerationTimer()
        timer.observe(LLMStreamChunk.Started)
        timer.observe(LLMStreamChunk.Text("a", null, 30))
        timer.observe(LLMStreamChunk.Text("b", null, 70))
        timer.observe(LLMStreamChunk.Finished("stop"))
        timer.observe(usage())
        assertNull(timer.sample())
    }

    @Test
    fun `clock reversal and overflowing interval are rejected`() {
        for ((a, b) in listOf(2 * second to second, Long.MIN_VALUE to Long.MAX_VALUE)) {
            val timer = TextGenerationTimer()
            timer.observe(LLMStreamChunk.Started)
            timer.observe(LLMStreamChunk.Text("a", a, 30))
            timer.observe(LLMStreamChunk.Text("b", b, 70))
            timer.observe(LLMStreamChunk.Finished("stop"))
            timer.observe(usage())
            assertNull(timer.sample())
        }
    }

    // ── Things that must never be reported as text throughput ────────────

    @Test
    fun `thinking output makes the text rate unmeasurable`() {
        assertNull(sample(thinkingRequested = true))
        assertNull(sample(prefix = listOf(LLMStreamChunk.ThinkingDelta("think"))))
        assertNull(sample(suffix = listOf(LLMStreamChunk.ReasoningContent("opaque"))))
    }

    @Test
    fun `interleaved thinking invalidates instead of inflating the rate`() {
        val timer = TextGenerationTimer()
        timer.observe(LLMStreamChunk.Started)
        timer.observe(LLMStreamChunk.Text("a", 10 * second, 30))
        timer.observe(LLMStreamChunk.ThinkingDelta("more thought"))
        timer.observe(LLMStreamChunk.Text("b", 12 * second, 70))
        timer.observe(LLMStreamChunk.Finished("stop"))
        timer.observe(usage())
        assertNull(timer.sample())
    }

    @Test
    fun `tool calls media and audio reject a text only rate`() {
        val media = LLMMediaAttachment(LLMMediaAttachment.MediaType.IMAGE, "image/png", byteArrayOf(1, 2))
        for (chunk in listOf(
            LLMStreamChunk.ToolUseStart("id", "tool"),
            LLMStreamChunk.ToolInputDelta("id", "{}"),
            LLMStreamChunk.MediaAttachment(media),
            LLMStreamChunk.NonTextOutput,
        )) {
            assertNull("$chunk 不得进入纯文本速度", sample(suffix = listOf(chunk)))
        }
    }

    @Test
    fun `gemini media dropped by the stream renderer is detected from raw json`() {
        val withInline = JSONObject(
            """{"candidates":[{"content":{"parts":[{"text":"hi"},{"inlineData":{"mimeType":"image/png","data":"AA"}}]}}]}""",
        )
        assertTrue(containsNonTextModelOutput(withInline))
        val textOnly = JSONObject("""{"candidates":[{"content":{"parts":[{"text":"hi"}]}}]}""")
        assertFalse(containsNonTextModelOutput(textOnly))
        val audioTokens = JSONObject(
            """{"usageMetadata":{"candidatesTokensDetails":[{"modality":"AUDIO","tokenCount":12}]}}""",
        )
        assertTrue(containsNonTextModelOutput(audioTokens))
    }

    @Test
    fun `truncated or duplicated finish is rejected`() {
        val timer = TextGenerationTimer()
        timer.observe(LLMStreamChunk.Started)
        timer.observe(LLMStreamChunk.Text("a", 10 * second, 30))
        timer.observe(LLMStreamChunk.Text("b", 12 * second, 70))
        timer.observe(LLMStreamChunk.Finished("length", truncated = true))
        timer.observe(usage())
        assertNull(timer.sample())
    }

    @Test
    fun `text after a finish invalidates the sample`() {
        val timer = TextGenerationTimer()
        timer.observe(LLMStreamChunk.Started)
        timer.observe(LLMStreamChunk.Text("a", 10 * second, 30))
        timer.observe(LLMStreamChunk.Finished("stop"))
        timer.observe(LLMStreamChunk.Text("b", 12 * second, 70))
        timer.observe(usage())
        assertNull(timer.sample())
    }

    @Test
    fun `two requests spliced into one flow never become one sample`() {
        val timer = TextGenerationTimer()
        timer.observe(LLMStreamChunk.Started)
        timer.observe(LLMStreamChunk.Text("a", 10 * second, 30))
        timer.observe(LLMStreamChunk.Text("b", 12 * second, 70))
        timer.observe(LLMStreamChunk.Finished("stop"))
        timer.observe(LLMStreamChunk.Started) // 第二个请求接上来
        timer.observe(LLMStreamChunk.Text("c", 30 * second, 10))
        timer.observe(LLMStreamChunk.Text("d", 31 * second, 10))
        timer.observe(LLMStreamChunk.Finished("stop"))
        timer.observe(usage())
        assertNull(timer.sample())
    }

    @Test
    fun `reasoning subset is removed from the numerator`() {
        // 100 billed output, 40 of it reasoning → 60 text tokens, minus 30 first = 30.
        val s = sample(out = 100, reasoning = 40)!!
        assertEquals(30, s.timedTokens)
        // Out-of-range reasoning is a protocol violation, not something to guess at.
        assertNull(sample(out = 100, reasoning = 101))
        assertNull(sample(out = 100, reasoning = -1))
    }

    @Test
    fun `gemini candidate count already excludes thought tokens`() {
        val s = sample(
            out = 100, reasoning = 50, thinkingRequested = true, excludes = true,
            prefix = listOf(LLMStreamChunk.ThinkingDelta("think")),
        )!!
        assertEquals(70, s.timedTokens)
    }

    @Test
    fun `exact per delta token counting only trusts real upstream token entries`() {
        val good = org.json.JSONArray()
            .put(JSONObject().put("token", "a"))
            .put(JSONObject().put("token", "b"))
        assertEquals(2, exactTextDeltaTokenCount(good))
        assertNull(exactTextDeltaTokenCount(null))
        assertNull(exactTextDeltaTokenCount(org.json.JSONArray()))
        // bytes/logprob-only payloads are not token counts
        assertNull(exactTextDeltaTokenCount(org.json.JSONArray().put(JSONObject().put("logprob", -0.1))))
    }

    // ── Persistence and aggregation ──────────────────────────────────────

    @Test
    fun `samples aggregate by total tokens over total time not average of rates`() {
        val a = TextGenerationSample(100, second, 2, 30, 30, 40, 70) // 70 tok / 1s
        val b = TextGenerationSample(100, 4 * second, 3, 90, 30, 40, 10) // 10 tok / 4s
        val s = TextGenerationSpeed.fromUsageJsons(listOf(row(a), row(b)))
        assertEquals(80L, s.outputTokens)
        assertEquals(5 * second, s.durationNanos)
        assertEquals(2, s.sampleCount)
        assertEquals(16.0, s.tokensPerSecond!!, 0.0001)
    }

    @Test
    fun `legacy durationMs rows never become a speed`() {
        val s = TextGenerationSpeed.fromUsageJsons(listOf(row(null), "{}", "bad json"))
        assertNull(s.tokensPerSecond)
        assertEquals(0, s.sampleCount)
        assertFalse(s.approximate)
    }

    @Test
    fun `malformed or overflowed samples do not poison valid rows`() {
        val good = TextGenerationSample(100, second, 2, 30, 30, 40, 70)
        // 单次响应不可能跑 24 小时：这种行属于损坏/串请求，必须在解析层就拒掉，
        // 否则汇总结果会随行顺序变化（溢出会让后面的好行被静默丢掉）。
        val huge = TextGenerationSample(100, Long.MAX_VALUE - 1, 2, 30, 30, 40, 70)
        val s = TextGenerationSpeed.fromUsageJsons(listOf(row(huge), row(good)))
        assertEquals(1, s.sampleCount)
        assertEquals(70L, s.outputTokens)
        assertEquals(second, s.durationNanos)
    }

    @Test
    fun `sample schema rejects coercions invalid sizes and stale basis`() {
        val base = TextGenerationSample(100, second, 2, 30, 30, 40, 70).toJson()
        val mutations = listOf(
            "basis" to "producer_text_arrival_v2", "version" to 2,
            "outputTokens" to 0, "outputTokens" to -1, "outputTokens" to "100",
            "outputTokens" to 1.5, "outputTokens" to (Int.MAX_VALUE.toLong() + 1),
            "durationNanos" to 0, "durationNanos" to -1, "durationNanos" to "1000",
            "textChunks" to 1, "textChunks" to 1.5,
            "firstChunkTokens" to 0, "firstChunkTokens" to 100,
            "timedTokens" to 0, "timedTokens" to 100,
            "totalChars" to 1, // smaller than timedChars
        )
        for ((k, v) in mutations) {
            assertNull("$k=$v", TextGenerationSample.fromJson(JSONObject(base.toString()).put(k, v)))
        }
        assertNull(TextGenerationSample.fromJson(null))
    }

    @Test
    fun `worker flow emits one timing sample without duplicating billing usage`() = runBlocking {
        val emitted = mutableListOf<LLMStreamChunk>()
        flow<LLMStreamChunk> {
            emit(LLMStreamChunk.Started)
            emit(LLMStreamChunk.Text("a", 10 * second, 30))
            emit(LLMStreamChunk.Text("b", 12 * second, 70))
            emit(LLMStreamChunk.Finished("stop"))
            emit(usage())
        }.measureTextGeneration().collect { emitted += it }
        assertEquals(1, emitted.count { it is LLMStreamChunk.GenerationTiming })
        assertEquals(1, emitted.count { it is LLMStreamChunk.Usage })
        val timing = emitted.first { it is LLMStreamChunk.GenerationTiming } as LLMStreamChunk.GenerationTiming
        assertEquals(70, timing.sample!!.timedTokens)
        assertEquals(2 * second, timing.sample!!.durationNanos)
        // Timing must be the last event so consumers can persist it after usage.
        assertTrue(emitted.last() is LLMStreamChunk.GenerationTiming)
    }

    @Test
    fun `failed or cancelled flow never publishes timing metadata`() = runBlocking {
        for (cancel in listOf(false, true)) {
            val emitted = mutableListOf<LLMStreamChunk>()
            try {
                flow<LLMStreamChunk> {
                    emit(LLMStreamChunk.Started)
                    emit(LLMStreamChunk.Text("a", 10 * second, 30))
                    emit(LLMStreamChunk.Text("b", 12 * second, 70))
                    emit(usage())
                    if (cancel) throw CancellationException("cancel") else error("worker failed")
                }.measureTextGeneration().collect { emitted += it }
                fail("must propagate failure")
            } catch (_: IllegalStateException) {
            } catch (_: CancellationException) {
            }
            assertTrue(
                "失败/取消的响应不得留下速度样本",
                emitted.none { it is LLMStreamChunk.GenerationTiming },
            )
        }
    }

    @Test
    fun `independent requests cannot carry timing into the next request`() = runBlocking {
        fun request(out: Int) = flow {
            emit(LLMStreamChunk.Started)
            emit(LLMStreamChunk.Text("a", 10, 30))
            emit(LLMStreamChunk.Text("b", 20, 70))
            emit(LLMStreamChunk.Finished("stop"))
            emit(usage(out))
        }
        val first = mutableListOf<LLMStreamChunk>()
        request(100).measureTextGeneration().collect { first += it }
        val a = first.first { it is LLMStreamChunk.GenerationTiming } as LLMStreamChunk.GenerationTiming
        assertEquals(10L, a.sample!!.durationNanos)

        // Second request must start from zero, not inherit request #1's window.
        val second = mutableListOf<LLMStreamChunk>()
        request(100).measureTextGeneration().collect { second += it }
        val b = second.first { it is LLMStreamChunk.GenerationTiming } as LLMStreamChunk.GenerationTiming
        assertEquals(10L, b.sample!!.durationNanos)
    }

    // ── Cross-process codec ──────────────────────────────────────────────

    @Test
    fun `jsonl timing and reasoning metadata roundtrip through real codec`() {
        val s = sample()!!
        val chunk = ChatStreamJsonl.decode(ChatStreamJsonl.encode(LLMStreamChunk.GenerationTiming(s)))
        assertEquals(LLMStreamChunk.GenerationTiming(s), chunk)
        assertEquals(LLMStreamChunk.GenerationTiming(null),
            ChatStreamJsonl.decode("""{"t":"generation_timing","sample":{}}"""))
    }

    @Test
    fun `jsonl text chunk keeps producer clock and exact token count`() {
        val decoded = ChatStreamJsonl.decode(
            ChatStreamJsonl.encode(LLMStreamChunk.Text("hi", 12345L, 7)),
        ) as LLMStreamChunk.Text
        assertEquals("hi", decoded.text)
        assertEquals(12345L, decoded.receivedAtNanos)
        assertEquals(7, decoded.tokenCount)
        // Legacy worker lines (no producer clock) still decode, just unmeasurable.
        val legacy = ChatStreamJsonl.decode("""{"t":"text","v":"old"}""") as LLMStreamChunk.Text
        assertNull(legacy.receivedAtNanos)
    }

    @Test
    fun `legacy jsonl usage stays readable and defaults new fields`() {
        val u = ChatStreamJsonl.decode("""{"t":"usage","in":10,"out":20}""") as LLMStreamChunk.Usage
        assertNull(u.usage.reasoningOutputTokens)
        assertFalse(u.usage.outputTokensExcludeReasoning)
        assertNull(ChatStreamJsonl.decode("""{"t":"future"}"""))
    }
}

package com.openminis.app.data.usage

import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.data.model.LLMUsage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import org.json.JSONArray
import org.json.JSONObject

/**
 * A CLIENT-observed text decode interval. NOT server-side decode speed: the
 * timer only sees text as it arrives over the socket.
 *
 * Timing starts at the first text chunk, so that chunk's tokens were produced
 * before the window opened and must be excluded from the numerator.
 *
 * Two tiers, because providers differ in what they report:
 *  - EXACT: the upstream gave an exact per-chunk token count (OpenAI `logprobs`,
 *    Gemini `candidatesTokenCount`). timedTokens = output − firstChunkTokens.
 *  - ESTIMATED: no upstream token count. timedTokens is apportioned from the
 *    billed output by character share, and [estimated] is true so the UI can
 *    print "≈". We never present a guess as an exact measurement.
 */
data class TextGenerationSample(
    /** Billed text output tokens for this response (reasoning already removed). */
    val outputTokens: Int,
    val durationNanos: Long,
    val textChunks: Int,
    /** Tokens in the first chunk when upstream said so; -1 when unknown. */
    val firstChunkTokens: Int,
    /** Text characters that arrived AFTER the first chunk. */
    val timedChars: Int,
    /** Characters across the whole response, for the estimation fallback. */
    val totalChars: Int,
    /** Tokens attributable to the timed window. Always >= 1. */
    val timedTokens: Int,
) {
    val estimated: Boolean get() = firstChunkTokens < 0

    fun toJson(): JSONObject = JSONObject()
        .put("version", 3).put("basis", BASIS)
        .put("outputTokens", outputTokens).put("firstChunkTokens", firstChunkTokens)
        .put("durationNanos", durationNanos).put("textChunks", textChunks)
        .put("timedChars", timedChars).put("totalChars", totalChars)
        .put("timedTokens", timedTokens)

    companion object {
        const val BASIS = "producer_text_arrival_v3"

        /** Upper bound for one model response. Anything longer is a corrupt or
         *  cross-request row, and letting it in would make the session ratio
         *  depend on row order (an overflowed add silently drops later rows). */
        const val MAX_DURATION_NANOS = 24L * 60 * 60 * 1_000_000_000

        fun fromJson(json: JSONObject?): TextGenerationSample? {
            if (json == null || json.opt("version") != 3 || json.optString("basis") != BASIS) return null
            fun integer(key: String): Long? = when (val n = json.opt(key)) {
                is Int -> n.toLong()
                is Long -> n
                else -> null // No string/float coercion for supposedly exact counters.
            }
            val out = integer("outputTokens") ?: return null
            val first = integer("firstChunkTokens") ?: return null
            val ns = integer("durationNanos") ?: return null
            val chunks = integer("textChunks") ?: return null
            val timedChars = integer("timedChars") ?: return null
            val totalChars = integer("totalChars") ?: return null
            val timed = integer("timedTokens") ?: return null
            if (out !in 2..Int.MAX_VALUE.toLong()) return null
            if (first != -1L && first !in 1 until out) return null
            if (ns <= 0L || ns > MAX_DURATION_NANOS) return null
            if (chunks !in 2..Int.MAX_VALUE.toLong()) return null
            if (timedChars < 0L || totalChars < timedChars) return null
            if (timed !in 1 until out) return null
            return TextGenerationSample(
                out.toInt(), ns, chunks.toInt(), first.toInt(),
                timedChars.toInt(), totalChars.toInt(), timed.toInt(),
            )
        }
    }
}

/** Count only actual token entries returned upstream. Never count characters,
 * bytes, SSE chunks or tokenize with a guessed tokenizer as if they were tokens.
 */
fun exactTextDeltaTokenCount(logprobs: JSONArray?): Int? {
    if (logprobs == null || logprobs.length() == 0) return null
    for (i in 0 until logprobs.length()) {
        if (logprobs.optJSONObject(i)?.opt("token") !is String) return null
    }
    return logprobs.length()
}

/** Gemini/Antigravity may discard media parts on their streaming render path.
 * Detect non-text output from the RAW response so such a turn can never be
 * reported as a text-only throughput number.
 */
fun containsNonTextModelOutput(json: JSONObject): Boolean {
    val candidates = json.optJSONArray("candidates")
    if (candidates != null) for (i in 0 until candidates.length()) {
        val parts = candidates.optJSONObject(i)?.optJSONObject("content")?.optJSONArray("parts") ?: continue
        for (j in 0 until parts.length()) {
            val p = parts.optJSONObject(j) ?: continue
            if (p.has("inlineData") || p.has("inline_data") || p.has("fileData") || p.has("file_data")) return true
        }
    }
    val details = json.optJSONObject("usageMetadata")?.optJSONArray("candidatesTokensDetails")
    if (details != null) for (i in 0 until details.length()) {
        val d = details.optJSONObject(i) ?: continue
        val modality = d.optString("modality", "")
        if (modality.isNotEmpty() && modality != "TEXT" && d.optLong("tokenCount", 0) > 0) return true
    }
    return false
}

/** One instance per model request. Timestamps are stamped at the provider
 * producer, before callbackFlow buffering and before worker JSONL writes, so
 * the measured interval is socket arrival time and not consumer scheduling.
 */
class TextGenerationTimer(private val thinkingRequested: Boolean = false) {
    private var firstNs: Long? = null
    private var lastNs: Long? = null
    private var firstTokens: Int? = null
    private var timedChars = 0
    private var totalChars = 0
    private var chunks = 0
    private var starts = 0
    private var finishes = 0
    private var invalid = false
    private var sawThinking = false
    private var mixed = false
    private var usage: LLMUsage? = null

    fun observe(chunk: LLMStreamChunk) {
        when (chunk) {
            LLMStreamChunk.Started -> {
                starts++
                // A second Started (or a restart after text) means two requests
                // were concatenated into one flow — that interval is not one
                // model response and must never be reported as one.
                if (starts > 1 || chunks > 0) invalid = true
            }
            is LLMStreamChunk.Text -> if (chunk.text.isNotEmpty()) {
                if (finishes > 0) invalid = true
                val ns = chunk.receivedAtNanos
                if (ns == null || (lastNs != null && ns < lastNs!!)) invalid = true
                if (chunks == 0) {
                    firstNs = ns
                    firstTokens = chunk.tokenCount
                } else {
                    timedChars += chunk.text.length
                }
                totalChars += chunk.text.length
                lastNs = ns
                chunks++
            }
            is LLMStreamChunk.ThinkingDelta -> if (chunk.text.isNotEmpty()) {
                sawThinking = true
                // Thinking interleaved with text is not a text-only interval.
                if (chunks > 0) invalid = true
            }
            is LLMStreamChunk.ReasoningContent -> if (chunk.content.isNotEmpty()) sawThinking = true
            is LLMStreamChunk.ToolUseStart, is LLMStreamChunk.ToolInputDelta,
            is LLMStreamChunk.ToolCallComplete, is LLMStreamChunk.MediaAttachment,
            LLMStreamChunk.NonTextOutput -> mixed = true
            is LLMStreamChunk.Usage -> usage = chunk.usage
            is LLMStreamChunk.Finished -> {
                finishes++
                if (chunk.truncated || finishes > 1) invalid = true
            }
            else -> Unit
        }
    }

    fun sample(): TextGenerationSample? {
        if (invalid || mixed || starts != 1 || finishes != 1 || chunks < 2) return null
        val first = firstNs ?: return null
        val last = lastNs ?: return null
        val ns = try { Math.subtractExact(last, first) } catch (_: ArithmeticException) { return null }
        if (ns <= 0) return null
        val u = usage ?: return null
        val reasoning = u.reasoningOutputTokens
        val textTokens = when {
            u.outputTokensExcludeReasoning -> u.outputTokens
            reasoning != null && reasoning in 0..u.outputTokens -> u.outputTokens - reasoning
            reasoning != null -> return null
            thinkingRequested || sawThinking -> return null
            else -> u.outputTokens
        }
        if (textTokens < 2) return null

        val exactFirst = firstTokens?.takeIf { it in 1 until textTokens }
        if (exactFirst != null) {
            val timed = textTokens - exactFirst
            return TextGenerationSample(
                textTokens, ns, chunks, exactFirst, timedChars, totalChars, timed,
            )
        }
        // No upstream per-chunk token count: apportion the billed output by the
        // characters that actually arrived inside the timed window.
        if (timedChars <= 0 || totalChars <= 0) return null
        val timed = ((textTokens.toLong() * timedChars) / totalChars).toInt()
            .coerceIn(1, textTokens - 1)
        return TextGenerationSample(
            textTokens, ns, chunks, -1, timedChars, totalChars, timed,
        )
    }
}

/** Emit timing only after normal completion. Never overwrite the billing Usage
 * event, and never mint a sample after failure, cancellation or a broken stream.
 */
fun Flow<LLMStreamChunk>.measureTextGeneration(thinkingRequested: Boolean = false): Flow<LLMStreamChunk> = flow {
    val timer = TextGenerationTimer(thinkingRequested)
    collect { chunk -> timer.observe(chunk); emit(chunk) }
    emit(LLMStreamChunk.GenerationTiming(timer.sample()))
}

/**
 * Session-level aggregate. Weighted by tokens over total measured time (never
 * an average of per-response rates, which would let a 1-token blip dominate).
 * Legacy `durationMs` rows are ignored: that field covers the whole agent turn,
 * so using it here would silently relabel TTFT and tool time as decode speed.
 */
data class TextGenerationSpeed(
    val outputTokens: Long,
    val durationNanos: Long,
    val sampleCount: Int,
    val estimatedCount: Int = 0,
) {
    /** True when at least one contributing sample had no exact upstream counts. */
    val approximate: Boolean get() = estimatedCount > 0

    val tokensPerSecond: Double?
        get() = if (sampleCount > 0 && durationNanos > 0) {
            outputTokens.toDouble() * 1_000_000_000.0 / durationNanos
        } else {
            null
        }

    companion object {
        fun fromUsageJsons(usages: List<String>): TextGenerationSpeed {
            var tokens = 0L
            var ns = 0L
            var count = 0
            var estimated = 0
            for (raw in usages) try {
                val sample = TextGenerationSample.fromJson(JSONObject(raw).optJSONObject("generationTiming"))
                    ?: continue
                val nextTokens = Math.addExact(tokens, sample.timedTokens.toLong())
                val nextNs = Math.addExact(ns, sample.durationNanos)
                tokens = nextTokens
                ns = nextNs
                count++
                if (sample.estimated) estimated++
            } catch (_: Exception) { /* Bad/overflowed rows cannot poison valid samples. */ }
            return TextGenerationSpeed(tokens, ns, count, estimated)
        }
    }
}

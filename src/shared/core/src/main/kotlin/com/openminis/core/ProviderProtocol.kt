package com.openminis.core

import com.openminis.app.data.model.ThinkingLevel
import kotlinx.serialization.json.*

/** Shared wire codec; no Android, HTTP client or filesystem dependency. */
object ProviderProtocol {
    val json = Json { ignoreUnknownKeys = true }
    fun text(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    fun request(type: String, model: String, messages: JsonArray, soul: String = "", thinking: ThinkingLevel = ThinkingLevel.OFF): JsonObject = buildJsonObject {
        val modelName = model.substringAfterLast('/').lowercase()
        val budget = when (thinking) {
            ThinkingLevel.OFF -> 0
            ThinkingLevel.LOW -> 1024
            ThinkingLevel.MEDIUM -> 4096
            ThinkingLevel.HIGH -> 8192
            else -> 16384
        }
        when (type) {
            "anthropic" -> {
                put("model", model); put("stream", true); put("max_tokens", 4096)
                if (thinking.isEnabled && modelName.startsWith("claude-")) {
                    val adaptive = Regex("claude-(opus|sonnet)-(4-[6-9]|[5-9])|claude-fable-[5-9]").containsMatchIn(modelName)
                    put("max_tokens", budget + 4096)
                    putJsonObject("thinking") {
                        put("type", if (adaptive) "adaptive" else "enabled")
                        if (!adaptive) put("budget_tokens", budget)
                    }
                    if (adaptive) putJsonObject("output_config") {
                        put("effort", when (thinking) { ThinkingLevel.LOW -> "low"; ThinkingLevel.MEDIUM -> "medium"; else -> "high" })
                    }
                }
                if (soul.isNotBlank()) put("system", soul)
                put("messages", messages)
            }
            "gemini" -> {
                put("contents", JsonArray(messages.map { m ->
                    val o = m.jsonObject
                    buildJsonObject {
                        put("role", if (text(o, "role") == "assistant") "model" else "user")
                        putJsonArray("parts") { add(buildJsonObject { put("text", text(o, "content")) }) }
                    }
                }))
                if (soul.isNotBlank()) putJsonObject("systemInstruction") {
                    putJsonArray("parts") { add(buildJsonObject { put("text", soul) }) }
                }
                if (modelName.startsWith("gemini-2.5") || modelName.startsWith("gemini-3")) putJsonObject("generationConfig") {
                    putJsonObject("thinkingConfig") {
                        if (modelName.startsWith("gemini-3")) put("thinkingLevel", if (thinking.rank <= ThinkingLevel.LOW.rank) "LOW" else "HIGH")
                        else put("thinkingBudget", if (budget == 0 && modelName.contains("pro")) 128 else budget)
                    }
                }
            }
            else -> {
                put("model", model); put("stream", true)
                if (modelName.startsWith("gpt-5") || Regex("^o[1-9](?:-|$)").containsMatchIn(modelName)) {
                    put("reasoning_effort", when (thinking) {
                        ThinkingLevel.OFF, ThinkingLevel.LOW -> "low"
                        ThinkingLevel.MEDIUM -> "medium"
                        else -> "high"
                    })
                }
                put("stream_options", buildJsonObject { put("include_usage", true) })
                put("messages", JsonArray(buildList {
                    if (soul.isNotBlank()) add(buildJsonObject { put("role", "system"); put("content", soul) })
                    addAll(messages)
                }))
            }
        }
    }
    private fun selected(values: JsonElement?): JsonObject? {
        val candidates = values as? JsonArray ?: return null
        return candidates.mapNotNull { it as? JsonObject }.firstOrNull { candidate ->
            val index = candidate["index"]
            if (index == null) candidates.size == 1 else index is JsonPrimitive && !index.isString && index.intOrNull == 0
        }
    }
    class UpstreamError : IllegalStateException("Upstream reported an error")
    data class Delta(val text: String = "", val inputTokens: Long? = null, val outputTokens: Long? = null, val done: Boolean = false)
    fun delta(type: String, data: String): Delta {
        if (data.trim() == "[DONE]") return Delta(done = true)
        val o = json.parseToJsonElement(data).jsonObject
        if (o["error"] != null || text(o, "type") == "error") throw UpstreamError()
        return when (type) {
            "anthropic" -> {
                val d = o["delta"] as? JsonObject
                val u = (o["usage"] as? JsonObject) ?: ((o["message"] as? JsonObject)?.get("usage") as? JsonObject)
                Delta(d?.let { text(it, "text") }.orEmpty(), u?.get("input_tokens")?.jsonPrimitive?.longOrNull,
                    u?.get("output_tokens")?.jsonPrimitive?.longOrNull, text(o, "type") == "message_stop")
            }
            "gemini" -> {
                val c = selected(o["candidates"])
                val content = c?.get("content") as? JsonObject
                val parts = content?.get("parts") as? JsonArray
                val t = parts?.joinToString("") { p ->
                    val part = p.jsonObject
                    if (part["thought"]?.jsonPrimitive?.booleanOrNull == true) "" else text(part, "text")
                }.orEmpty()
                val u = o["usageMetadata"] as? JsonObject
                Delta(t, u?.get("promptTokenCount")?.jsonPrimitive?.longOrNull,
                    u?.get("candidatesTokenCount")?.jsonPrimitive?.longOrNull, c?.get("finishReason") != null)
            }
            else -> {
                val c = selected(o["choices"])
                val d = c?.get("delta") as? JsonObject
                val u = o["usage"] as? JsonObject
                Delta(d?.let { text(it, "content") }.orEmpty(), u?.get("prompt_tokens")?.jsonPrimitive?.longOrNull,
                    u?.get("completion_tokens")?.jsonPrimitive?.longOrNull, c?.get("finish_reason")?.let { it !is JsonNull } == true)
            }
        }
    }
}

/** SSE event accumulator, including multiline data and CRLF. Feed one decoded line at a time. */
class SseDecoder(private val onData: (String) -> Unit) {
    private val data = mutableListOf<String>()
    fun line(raw: String) {
        val line = raw.removeSuffix("\r")
        if (line.isEmpty()) flush()
        else if (line.startsWith("data:")) data += line.substring(5).removePrefix(" ")
    }
    fun flush() {
        if (data.isNotEmpty()) { val event = data.joinToString("\n"); data.clear(); onData(event) }
    }
}

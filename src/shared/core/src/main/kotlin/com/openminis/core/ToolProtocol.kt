package com.openminis.core

import com.openminis.app.data.model.ThinkingLevel
import kotlinx.serialization.json.*

/** Native tools only; text/thinking request settings remain owned by [ProviderProtocol]. */
object ToolProtocol {
    private const val MAX_CALLS = 8
    const val MAX_ARGUMENT_BYTES = 65536
    // Opted-in host writes need room for JSON escaping (32 KiB of LF can be 192 KiB).
    // Keep ordinary/read-only collector admission unchanged.
    const val MAX_HOST_ARGUMENT_BYTES = 256 * 1024
    private fun argumentLimit(calls: List<Call>) = if (calls.any { HostToolPolicy.isTool(it.name) }) MAX_HOST_ARGUMENT_BYTES else MAX_ARGUMENT_BYTES
    // Keep the original stream's UTF-16 capacity; this is NOT a UTF-8 byte limit.
    // Count authored text only, excluding the platform's inter-round separators.
    const val MAX_RESPONSE_TEXT_UNITS = 4 * 1024 * 1024
    // The old desktop bounded line admitted up to this many signature units.
    // One source of truth prevents a stricter history check after an approved read.
    const val MAX_SIGNATURE_UNITS = 2 * 1024 * 1024
    private val json = Json

    /** providerMetadata contains only opaque Gemini thoughtSignature, never thought text. */
    data class Call(val id: String, val name: String, val arguments: JsonObject,
                    val providerMetadata: JsonObject = JsonObject(emptyMap()))

    private fun invalid(): Nothing = throw IllegalArgumentException("Invalid tool protocol data")
    private inline fun <T> checked(block: () -> T): T = try { block() } catch (_: Exception) { invalid() }
    private fun obj(e: JsonElement?): JsonObject = e as? JsonObject ?: invalid()
    private fun str(e: JsonElement?): String = (e as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()
    private fun label(s: String): String = s.also { if (it.isBlank() || it.length > 128) invalid() }
    private fun parse(s: String): JsonObject = checked { obj(json.parseToJsonElement(s)) }
    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8).size
    fun validatedSignature(value: String): String {
        if (value.length > MAX_SIGNATURE_UNITS) invalid()
        return value // Opaque metadata: never decode, truncate or expose it as thought text.
    }
    private fun checkCalls(calls: List<Call>) {
        if (calls.size > MAX_CALLS || calls.map { it.id }.distinct().size != calls.size) invalid()
        var size = 0L
        calls.forEach { c ->
            label(c.id); label(c.name)
            size += bytes(c.arguments.toString())
            if (size > argumentLimit(calls)) invalid()
            if (c.providerMetadata.keys.any { it != "thoughtSignature" }) invalid()
            c.providerMetadata["thoughtSignature"]?.let { validatedSignature(str(it)) }
        }
    }

    fun assistant(text: String, calls: List<Call>): JsonObject {
        checkCalls(calls)
        return buildJsonObject {
            put("role", "assistant"); put("content", text)
            if (calls.isNotEmpty()) put("tool_calls", JsonArray(calls.map { c -> buildJsonObject {
                put("id", c.id); put("type", "function")
                putJsonObject("function") { put("name", c.name); put("arguments", c.arguments.toString()) }
                if (c.providerMetadata.isNotEmpty()) put("provider_metadata", c.providerMetadata)
            } }))
        }
    }

    fun result(call: Call, content: String): JsonObject {
        checkCalls(listOf(call))
        return buildJsonObject {
            put("role", "tool"); put("tool_call_id", call.id); put("name", call.name); put("content", content)
        }
    }

    private fun canonicalCalls(message: JsonObject): List<Call> {
        val array = message["tool_calls"] ?: return emptyList()
        return (array as? JsonArray ?: invalid()).map { e ->
            val c = obj(e); if (str(c["type"]) != "function") invalid()
            val f = obj(c["function"])
            Call(str(c["id"]), str(f["name"]), parse(str(f["arguments"])),
                c["provider_metadata"]?.let { obj(it) } ?: JsonObject(emptyMap()))
        }.also { checkCalls(it) }
    }

    fun request(type: String, model: String, messages: JsonArray, soul: String,
                thinking: ThinkingLevel, tools: JsonArray): JsonObject = checked {
        val hasHistory = messages.any { val m = obj(it); m["tool_calls"] != null || ProviderProtocol.text(m, "role") == "tool" }
        // This canonical history intentionally never retains Anthropic private thinking blocks.
        // Disable thinking for the entire native-tool exchange, including later history replay,
        // rather than synthesizing, dropping required opaque blocks, or exposing private thought.
        val effectiveThinking = if (type == "anthropic" && (tools.isNotEmpty() || hasHistory)) ThinkingLevel.OFF else thinking
        val base = ProviderProtocol.request(type, model, messages, soul, effectiveThinking)
        // Preserve the old wire shape exactly when no native tools/history are present.
        if (tools.isEmpty() && !hasHistory) return@checked base
        val definitions = tools.map { e ->
            val t = obj(e); if (str(t["type"]) != "function") invalid()
            obj(t["function"]).also { label(str(it["name"])); it["parameters"]?.let { p -> obj(p) } }
        }
        val additions = mutableMapOf<String, JsonElement>()
        if (type != "anthropic" && type != "gemini") {
            messages.forEach { canonicalCalls(obj(it)) }
            if (tools.isNotEmpty()) additions["tools"] = tools
            // Opaque Gemini metadata is local canonical data, not an OpenAI extension.
            val original = base["messages"] as JsonArray
            additions["messages"] = JsonArray(original.map { e ->
                val m = obj(e)
                if (m["tool_calls"] == null) m else JsonObject(m + ("tool_calls" to JsonArray(
                    (m["tool_calls"] as JsonArray).map { JsonObject(obj(it) - "provider_metadata") })))
            })
        } else {
            val converted = mutableListOf<JsonElement>()
            val known = mutableMapOf<String, Call>()
            messages.forEach { e ->
                val m = obj(e); val role = ProviderProtocol.text(m, "role")
                val calls = canonicalCalls(m)
                calls.forEach { known[it.id] = it }
                val parts = mutableListOf<JsonElement>()
                val isResult = role == "tool"
                if (isResult) {
                    val id = label(str(m["tool_call_id"])); val call = known[id] ?: invalid()
                    if (str(m["name"]) != call.name) invalid()
                    parts += buildJsonObject {
                        if (type == "anthropic") {
                            put("type", "tool_result"); put("tool_use_id", id); put("content", str(m["content"]))
                        } else putJsonObject("functionResponse") {
                            put("id", id); put("name", call.name)
                            putJsonObject("response") { put("result", str(m["content"])) }
                        }
                    }
                } else {
                    val text = ProviderProtocol.text(m, "content")
                    if (text.isNotEmpty() || calls.isEmpty()) parts += buildJsonObject {
                        if (type == "anthropic") put("type", "text")
                        put("text", text)
                    }
                    calls.forEach { c -> parts += buildJsonObject {
                        if (type == "anthropic") {
                            put("type", "tool_use"); put("id", c.id); put("name", c.name); put("input", c.arguments)
                        } else {
                            putJsonObject("functionCall") { put("id", c.id); put("name", c.name); put("args", c.arguments) }
                            c.providerMetadata["thoughtSignature"]?.let { put("thoughtSignature", it) }
                        }
                    } }
                }
                val outRole = if (role == "assistant") { if (type == "gemini") "model" else "assistant" } else "user"
                val key = if (type == "gemini") "parts" else "content"
                // Parallel results belong to one user turn, not alternating duplicate user messages.
                val last = converted.lastOrNull() as? JsonObject
                if (isResult && last != null && ProviderProtocol.text(last, "role") == "user") {
                    converted[converted.lastIndex] = JsonObject(last + (key to JsonArray((last[key] as JsonArray) + parts)))
                } else converted += buildJsonObject { put("role", outRole); put(key, JsonArray(parts)) }
            }
            additions[if (type == "gemini") "contents" else "messages"] = JsonArray(converted)
            if (definitions.isNotEmpty()) additions["tools"] = if (type == "anthropic") JsonArray(definitions.map { f ->
                buildJsonObject {
                    put("name", str(f["name"])); f["description"]?.let { put("description", it) }
                    put("input_schema", f["parameters"] ?: buildJsonObject { put("type", "object") })
                }
            }) else buildJsonArray { add(buildJsonObject { put("functionDeclarations", JsonArray(definitions.map { f ->
                JsonObject(f.filterKeys { it == "name" || it == "description" || it == "parameters" })
            })) }) }
        }
        JsonObject(base + additions)
    }

    /** Feed SSE data payloads (not lines). calls() is a final snapshot and validates JSON.
     * validate() additionally requires a successful provider finish reason / explicit terminal.
     * Once malformed, the collector remains failed; no partial calls can then escape.
     */
    class Collector(private val type: String, private val idPrefix: String = "",
                    private val rejectAnthropicThinking: Boolean = false,
                    private val allowHostTools: Boolean = false) {
        private data class Pending(var id: String = "", var name: String = "",
                                   val arguments: StringBuilder = StringBuilder(),
                                   var initial: JsonObject? = null, var metadata: JsonObject = JsonObject(emptyMap()))
        private val pending = sortedMapOf<Int, Pending>()
        private var argumentBytes = 0L
        private var observedCall = false
        private var failed = false
        private var terminal = false
        var completionReason: String? = null
            private set

        private fun slot(index: Int): Pending {
            if (index < 0 || index > 100000) invalid()
            return pending.getOrPut(index) { if (pending.size >= MAX_CALLS) invalid(); Pending() }
        }
        private fun append(p: Pending, s: String) {
            argumentBytes += bytes(s)
            if (argumentBytes > if (allowHostTools) MAX_HOST_ARGUMENT_BYTES else MAX_ARGUMENT_BYTES) invalid()
            p.arguments.append(s)
        }
        private fun finish(reason: String) {
            val allowed = when (type) {
                "anthropic" -> setOf("end_turn", "tool_use", "stop_sequence")
                "gemini" -> setOf("STOP")
                else -> setOf("stop", "tool_calls")
            }
            if (reason !in allowed) invalid()
            if (completionReason != null && completionReason != reason) invalid()
            completionReason = reason
        }
        private fun index(o: JsonObject, default: Int? = null): Int {
            val value = o["index"] ?: return default ?: invalid()
            val p = value as? JsonPrimitive ?: invalid()
            if (p.isString) invalid()
            return p.intOrNull ?: invalid()
        }
        /** Observe only structured native signals before envelope/routing checks can fail.
         * Ambiguous routing consumes fallback safety, never permission to accept/execute a call.
         * Explicit other candidates and Gemini thought parts remain ignored as before.
         */
        private fun observeBeforeValidation(o: JsonObject) {
            if (type == "anthropic") {
                val kind = ProviderProtocol.text(o, "type")
                if (kind == "content_block_start" &&
                    (o["content_block"] as? JsonObject)?.let { ProviderProtocol.text(it, "type") } == "tool_use" ||
                    kind == "content_block_delta" &&
                    (o["delta"] as? JsonObject)?.let { ProviderProtocol.text(it, "type") } == "input_json_delta") {
                    observedCall = true
                }
                return
            }
            val key = if (type == "gemini") "candidates" else "choices"
            val candidates = o[key] as? JsonArray ?: return
            for (element in candidates) {
                val candidate = element as? JsonObject ?: continue
                val route = candidate["index"] as? JsonPrimitive
                if (route != null && !route.isString && route.intOrNull?.let { it != 0 } == true) continue
                if (type == "gemini") {
                    val parts = (candidate["content"] as? JsonObject)?.get("parts") as? JsonArray ?: continue
                    if (parts.any { item ->
                        val part = item as? JsonObject
                        part != null && (part["thought"] as? JsonPrimitive)?.booleanOrNull != true &&
                            part["functionCall"] != null
                    }) observedCall = true
                } else {
                    val calls = (candidate["delta"] as? JsonObject)?.get("tool_calls")
                    if (calls != null && (calls !is JsonArray || calls.isNotEmpty())) observedCall = true
                }
            }
        }
        fun accept(data: String) {
            if (failed) invalid()
            try {
                if (data.trim() == "[DONE]") { terminal = true; return }
                val o = parse(data)
                observeBeforeValidation(o)
                if (o["error"] != null || ProviderProtocol.text(o, "type") == "error") invalid()
                when (type) {
                    "anthropic" -> anthropic(o)
                    "gemini" -> gemini(o)
                    else -> openai(o)
                }
            } catch (_: Exception) { failed = true; invalid() }
        }
        private fun openai(o: JsonObject) {
            val choices = o["choices"]?.let { it as? JsonArray ?: invalid() } ?: return
            choices.forEach { e ->
                val c = obj(e); if (index(c, if (choices.size == 1) 0 else null) != 0) return@forEach
                val observed = (c["delta"] as? JsonObject)?.get("tool_calls")
                if (observed != null && (observed !is JsonArray || observed.isNotEmpty())) observedCall = true
                c["finish_reason"]?.takeUnless { it is JsonNull }?.let { finish(str(it)) }
                val d = c["delta"]?.let { obj(it) } ?: return@forEach
                val tools = d["tool_calls"] ?: return@forEach
                (tools as? JsonArray ?: invalid()).forEach { entry ->
                    val t = obj(entry); val p = slot(index(t))
                    t["type"]?.let { if (str(it) != "function") invalid() }
                    t["id"]?.let { p.id += str(it); if (p.id.length > 128) invalid() }
                    t["function"]?.let { function ->
                        val f = obj(function)
                        f["name"]?.let { p.name += str(it); if (p.name.length > 128) invalid() }
                        f["arguments"]?.let { append(p, str(it)) }
                    }
                }
            }
        }
        private fun anthropic(o: JsonObject) {
            when (ProviderProtocol.text(o, "type")) {
                "content_block_start" -> {
                    val b = obj(o["content_block"])
                    if (rejectAnthropicThinking && ProviderProtocol.text(b, "type") in setOf("thinking", "redacted_thinking")) invalid()
                    if (ProviderProtocol.text(b, "type") != "tool_use") return
                    observedCall = true
                    val i = index(o); if (pending.containsKey(i)) invalid()
                    val p = slot(i); p.id = label(str(b["id"])); p.name = label(str(b["name"]))
                    p.initial = obj(b["input"])
                    append(p, if (p.initial!!.isEmpty()) "" else p.initial.toString())
                }
                "content_block_delta" -> {
                    val d = obj(o["delta"])
                    if (rejectAnthropicThinking && ProviderProtocol.text(d, "type") in setOf("thinking_delta", "signature_delta")) invalid()
                    if (ProviderProtocol.text(d, "type") != "input_json_delta") return
                    // Even a malformed first tool-argument fragment consumes fallback safety.
                    // Observe before checking its index/start/payload, not after parsing it.
                    observedCall = true
                    val p = pending[index(o)] ?: invalid()
                    if (p.initial?.isNotEmpty() == true) invalid()
                    append(p, str(d["partial_json"]))
                }
                "message_delta" -> obj(o["delta"])["stop_reason"]?.takeUnless { it is JsonNull }?.let { finish(str(it)) }
                "message_stop" -> terminal = true
            }
        }
        private fun gemini(o: JsonObject) {
            val feedback = o["promptFeedback"] as? JsonObject
            if (feedback?.get("blockReason") != null) invalid()
            val candidates = o["candidates"]?.let { it as? JsonArray ?: invalid() } ?: return
            candidates.forEach { e ->
                val c = obj(e); if (index(c, if (candidates.size == 1) 0 else null) != 0) return@forEach
                val observedParts = ((c["content"] as? JsonObject)?.get("parts") as? JsonArray)
                if (observedParts?.any { element ->
                    val part = element as? JsonObject
                    part != null && (part["thought"] as? JsonPrimitive)?.booleanOrNull != true && part["functionCall"] != null
                } == true) observedCall = true
                c["finishReason"]?.let { finish(str(it)) }
                val content = c["content"]?.let { obj(it) } ?: return@forEach
                val parts = content["parts"]?.let { it as? JsonArray ?: invalid() } ?: return@forEach
                parts.forEach parts@ { element ->
                    val part = obj(element)
                    if ((part["thought"] as? JsonPrimitive)?.booleanOrNull == true) return@parts
                    if (part["functionCall"] != null) observedCall = true
                    val f = part["functionCall"]?.let { obj(it) } ?: return@parts
                    val i = pending.size; val p = slot(i)
                    p.id = label(f["id"]?.let { str(it) } ?: "${idPrefix}gemini_call_$i")
                    p.name = label(str(f["name"]))
                    append(p, (f["args"]?.let { obj(it) } ?: JsonObject(emptyMap())).toString())
                    part["thoughtSignature"]?.let {
                        validatedSignature(str(it)); p.metadata = buildJsonObject { put("thoughtSignature", it) }
                    }
                }
            }
        }
        fun calls(): List<Call> {
            if (failed) invalid()
            return try {
                pending.values.map { p ->
                    val args = if (p.arguments.isEmpty() && p.initial != null) p.initial!! else parse(p.arguments.toString())
                    Call(p.id, p.name, args, p.metadata)
                }.also { checkCalls(it) }
            } catch (_: Exception) { failed = true; invalid() }
        }
        /** True even for an unfinished call; callers can disable text fallback immediately. */
        fun hasCalls(): Boolean = observedCall || pending.isNotEmpty()

        fun validateCompletion() {
            calls()
            // A bare transport terminal cannot prove a tool call was not truncated.
            if (completionReason == null && (hasCalls() || !terminal)) { failed = true; invalid() }
            val validReason = when (type) {
                "anthropic" -> if (hasCalls()) completionReason == "tool_use" else completionReason != "tool_use"
                "gemini" -> true // STOP is the sole accepted Gemini finish reason.
                else -> if (hasCalls()) completionReason == "tool_calls" else completionReason != "tool_calls"
            }
            if (!validReason) { failed = true; invalid() }
        }

        /** Alias retained for callers that validate the collector as a whole. */
        fun validate() = validateCompletion()
    }
}

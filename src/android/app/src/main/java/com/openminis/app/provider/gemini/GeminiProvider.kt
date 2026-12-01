package com.openminis.app.provider.gemini

import android.util.Base64
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.isQuotaExhaustedResponse
import com.openminis.app.data.model.parseRetryAfterMs
import com.openminis.app.provider.applyUserAgentOverride
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.LLMMediaAttachment
import com.openminis.app.data.model.LLMResponse
import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.data.model.LLMUsage
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.provider.LLMProvider
import com.openminis.app.provider.safeOptString
import com.openminis.app.provider.sanitizeToolPairing
import com.openminis.app.provider.clampOutboundMaxTokens
import com.openminis.app.provider.clampOutboundTemperature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import com.openminis.app.sandbox.offload.FirstChunkTimeoutPolicy
import java.util.concurrent.TimeUnit
import com.openminis.app.provider.failOnSilentEmptyCompletion
import com.openminis.app.provider.thinking.ThinkingRuleResolver

class GeminiProvider(
    private val apiKey: String,
    override var model: LLMModel = LLMModel.gemini25Flash,
    private val basePath: String = "https://generativelanguage.googleapis.com/v1beta",
) : LLMProvider, com.openminis.app.network.NetworkTagged {
    override val name = "Google"
    override var instanceContext: com.openminis.app.data.model.ProviderInstance? = null
    // Gemini contents: a final role="model" content part is a valid prefill —
    // continueContent / partial model turn is natively supported.
    override val supportsPrefill: Boolean get() = true

    private val baseClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(FirstChunkTimeoutPolicy.GENERATION_TIMEOUT_SEC.toLong(), TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        // [OPT1-h2-ping] Shared with OpenAIProvider — rationale there.
        .pingInterval(30, TimeUnit.SECONDS)
        // [T-android-stale-conn-retry-hang] Shared pool — see NetworkMonitor.
        // Network-transition eviction must reach provider connections.
        .connectionPool(com.openminis.app.network.NetworkMonitor.sharedLLMConnectionPool)
        // [OPT-restore-doh] Shared DoH resolver when enabled in settings (null =
        // system DNS). Localhost names always bypass DoH.
        .dns(com.openminis.app.network.NetworkMonitor.buildDns())
        // [OPT6-request-gzip] Generative Language API accepts gzipped JSON
        // request bodies; custom bases (proxies) → opt out (raw bodies).
        // [FIX-audit-P2-whitelist] Exact Google API host (the former
        // `*.googleapis.com` wildcard covered unrelated Google services).
        .addInterceptor(
            com.openminis.app.network.GzipRequestInterceptor(
                shouldCompress = { req -> req.url.host.lowercase() == "generativelanguage.googleapis.com" },
            )
        )
        // [P2-9-brotli] Transparent Brotli response decoding (see OpenAIProvider).
        .addInterceptor(okhttp3.brotli.BrotliInterceptor)
        .build()

    /** [T-net-android-phase3] Policy tag (prov:<instanceId>), set by ProviderFactory. */
    override var netTag: String? = null

    /**
     * [T-net-android-phase3] The client for this request: [baseClient] itself
     * unless Settings > Network routes this provider through the local entry
     * (NetworkHttp). Read per request, so a route change applies to the next
     * request without rebuilding the provider.
     */
    private val client: OkHttpClient get() = com.openminis.app.network.NetworkHttp.client(netTag, baseClient)

    override suspend fun sendMessageClamped(
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart>,
        tools: List<AgentToolDefinition>,
        thinkingLevel: ThinkingLevel,
    ): LLMResponse = withContext(Dispatchers.IO) {
        val response = executeWithThinkingRetry("generateContent") { format ->
            buildRequestBody(messages, systemPrompt, maxTokens, temperature, imageParts, tools, thinkingLevel, format)
        }
        val responseBody = response.body?.string() ?: ""

        if (!response.isSuccessful) {
            throw mapHttpError(
                response.code,
                responseBody,
                parseRetryAfterMs(response.headers["Retry-After"], System.currentTimeMillis()),
            )
        }

        val json = JSONObject(responseBody)
        val text = extractText(json)
        val finishReason = extractFinishReason(json)
        val usage = extractUsage(json)
        val mediaAttachments = extractInlineMedia(json)
        LLMResponse(text, finishReason ?: "end_turn", usage, mediaAttachments)
    }

    override fun streamMessageClamped(
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart>,
        tools: List<AgentToolDefinition>,
        thinkingLevel: ThinkingLevel,
    ): Flow<LLMStreamChunk> = rawStreamMessage(
        messages, systemPrompt, maxTokens, temperature, imageParts, tools, thinkingLevel,
    ).failOnSilentEmptyCompletion(name)

    /**
     * [T-android-image-upload-format] One inline image as a Gemini part. Goes
     * through [ImageBudget.prepareForUpload] like every other provider: the
     * user-image and legacy image paths here used to inline the stored bytes
     * with their stored MIME — no byte budget at all — and the tool-result
     * path only had the budget. An image that cannot be made sendable becomes
     * a text part.
     */
    private fun inlinePart(data: ByteArray, declaredMime: String?): JSONObject {
        val upload = ImageBudget.prepareForUpload(data, declaredMime)
            ?: return JSONObject().put("text", ImageBudget.UNSENDABLE_IMAGE_PLACEHOLDER)
        return JSONObject().put("inlineData", JSONObject().apply {
            put("mimeType", upload.mimeType)
            put("data", upload.base64())
        })
    }

    /**
     * [OpenMinis#470] POSTs the body [bodyFor] builds to `models/<id>:<method>`.
     * A 400 whose text is about the thinking parameter (see
     * [GeminiThinkingRetry.formatFor]) is sent once more in the other shape;
     * when that succeeds the shape is remembered for this instance and model.
     * Never a second retry, and never through the group fallback chain: the
     * caller gets the retry's response (or the first 400) like any other.
     */
    private fun executeWithThinkingRetry(
        method: String,
        bodyFor: (ThinkingRuleResolver.GeminiThinkingFormat?) -> JSONObject,
    ): okhttp3.Response {
        val separator = if ('?' in method) "&" else "?"
        val url = "$basePath/models/${model.id}:$method${separator}key=$apiKey"
        fun post(body: JSONObject) = client.newCall(
            Request.Builder()
                .url(url)
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                // [T-android-default-ua] Brand the outbound UA so server logs
                // can trace the request back to the Minis build. Gemini has no
                // SDK-specific UA requirement, so the helper's default kicks in.
                .applyUserAgentOverride(null)
                .build(),
        ).execute()

        val instance = netTag ?: basePath
        val modelId = model.id
        val first = bodyFor(GeminiThinkingRetry.preferred(instance, modelId))
        val response = post(first)
        if (response.code != 400) return response
        val sent = GeminiThinkingRetry.thinkingConfigOf(first) ?: return response
        val errorBody = response.body?.string() ?: ""
        response.close()
        val format = GeminiThinkingRetry.formatFor(errorBody) ?: throw mapHttpError(400, errorBody)
        val second = bodyFor(format)
        val resent = GeminiThinkingRetry.thinkingConfigOf(second)
        // The other shape would send the same thing again: nothing to try.
        if (resent == sent) throw mapHttpError(400, errorBody)
        com.openminis.app.logging.AppLogger.info(
            "Thinking",
            "[GeminiThinkingRetry] model=$modelId 400 on thinkingConfig " +
                "${GeminiThinkingRetry.describe(sent)} -> retrying as $format ${GeminiThinkingRetry.describe(resent)}",
        )
        val retried = post(second)
        if (retried.isSuccessful) GeminiThinkingRetry.remember(instance, modelId, format)
        return retried
    }

    private fun rawStreamMessage(
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart>,
        tools: List<AgentToolDefinition>,
        thinkingLevel: ThinkingLevel,
    ): Flow<LLMStreamChunk> = callbackFlow {
        // [OpenMinis#470] A thinking-parameter 400 arrives before any byte of the
        // stream, so the retry inside never follows output already sent.
        val response = executeWithThinkingRetry("streamGenerateContent?alt=sse") { format ->
            buildRequestBody(messages, systemPrompt, maxTokens, temperature, imageParts, tools, thinkingLevel, format)
        }
        if (!response.isSuccessful) {
            val errorBody = response.body?.string() ?: ""
            val retryAfterMs = parseRetryAfterMs(response.headers["Retry-After"], System.currentTimeMillis())
            response.close()
            throw mapHttpError(response.code, errorBody, retryAfterMs)
        }

        val reader = BufferedReader(InputStreamReader(response.body!!.byteStream()))
        try {
            var started = false
            var lastFinishReason: String? = null
            // [RC2-truncated-detection] Accumulated text+thinking chars. Used to
            // distinguish "server cut a partial reply" (EOF, no finish_reason,
            // content present → truncated) from a genuinely empty EOF (left to
            // failOnSilentEmptyCompletion).
            var contentChars = 0
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val l = line ?: continue
                if (!l.startsWith("data: ")) continue
                val payload = l.removePrefix("data: ")

                val json = try { JSONObject(payload) } catch (_: Exception) { continue }

                if (!started) {
                    send(LLMStreamChunk.Started)
                    started = true
                }

                // Separate thought parts from text parts
                val (text, thinking) = extractTextAndThinking(json)
                if (thinking.isNotEmpty()) {
                    contentChars += thinking.length
                    send(LLMStreamChunk.ThinkingDelta(thinking))
                }
                if (text.isNotEmpty()) {
                    contentChars += text.length
                    send(LLMStreamChunk.Text(text))
                }

                // Extract function calls from streaming response
                val functionCalls = extractFunctionCalls(json)
                for ((fcName, fcArgs, fcSignature) in functionCalls) {
                    val toolId = "gemini_${System.nanoTime()}"
                    send(LLMStreamChunk.ToolUseStart(toolId, fcName))
                    send(LLMStreamChunk.ToolCallComplete(toolId, fcName, fcArgs, fcSignature))
                }

                extractUsage(json)?.let { usage ->
                    send(LLMStreamChunk.Usage(usage))
                }

                extractFinishReason(json)?.let { reason ->
                    lastFinishReason = reason
                }
            }
            // [RC2-truncated-detection] EOF without a finish_reason but with
            // accumulated content = the server cut the reply mid-stream.
            // Previously this fell through to `Finished("end_turn")`, making
            // ChatViewModel treat a partial answer as a clean finish. Now we
            // signal truncated so the turnTruncated retry path owns it. A fully
            // empty EOF (contentChars == 0) is left to failOnSilentEmptyCompletion
            // and is not flagged here.
            if (lastFinishReason == null && contentChars > 0) {
                send(LLMStreamChunk.Finished(null, truncated = true))
            } else {
                send(LLMStreamChunk.Finished(lastFinishReason ?: "end_turn"))
            }
        } catch (e: Exception) {
            cancel("Stream error", mapError(e))
        } finally {
            reader.close()
            response.close()
        }
        channel.close()
        awaitClose()
    }

    private fun buildRequestBody(
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart>,
        tools: List<AgentToolDefinition> = emptyList(),
        // [T-android-thinking-level-arch] Already clamped to the model ceiling by
        // LLMProvider.streamMessage/sendMessage before reaching here.
        thinkingLevel: ThinkingLevel = ThinkingLevel.OFF,
        // [OpenMinis#470] Set only by executeWithThinkingRetry.
        thinkingFormat: ThinkingRuleResolver.GeminiThinkingFormat? = null,
    ): JSONObject {
        val body = JSONObject()

        // Defense-in-depth: strip orphan tool_use/tool_result pairing before
        // serialization. Gemini rejects a `functionCall` with no following
        // `functionResponse` (and vice versa) with a deterministic 400.
        val sanitizedMessages = sanitizeToolPairing(messages) { detail ->
            android.util.Log.i("GeminiProvider", detail)
        }

        val contents = JSONArray()
        val lastUserIndex = sanitizedMessages.indexOfLast { it.role == LLMMessage.Role.USER }
        for ((index, msg) in sanitizedMessages.withIndex()) {
            val role = if (msg.role == LLMMessage.Role.USER) "user" else "model"
            val content = JSONObject()
            content.put("role", role)

            val parts = JSONArray()

            if (msg.contentParts.isNotEmpty()) {
                // [T-404-summary-after-tool-results] In a user turn that carries tool
                // results, emit the results (each with its image) before anything
                // else, so every functionResponse follows its functionCall; a text
                // part ahead of them (#404: a compaction summary) breaks that.
                // Other turns keep their order.
                val ordered = if (msg.role == LLMMessage.Role.USER && msg.contentParts.any { it is AgentContentPart.ToolResult }) {
                    msg.contentParts.filter { it is AgentContentPart.ToolResult } +
                        msg.contentParts.filter { it !is AgentContentPart.ToolResult }
                } else msg.contentParts
                for (part in ordered) {
                    when (part) {
                        is AgentContentPart.Text -> {
                            // Gemini rejects {"text": ""} with oneof 400; skip empty text parts.
                            if (part.text.isNotEmpty()) {
                                parts.put(JSONObject().put("text", part.text))
                            }
                        }
                        is AgentContentPart.ToolUse -> {
                            if (part.id in unsignedToolCallIds) {
                                // [T-android-gemini3-thoughtsig / #179] No signature
                                // to replay → downgrade to text rather than send a
                                // bare functionCall (which gemini-3.x 400s on).
                                // [T-gemini-unsigned-narration] As plain prose, not a
                                // bracketed marker the model would imitate.
                                parts.put(JSONObject().put("text", narratedToolCall(part.name, part.input)))
                            } else {
                                parts.put(JSONObject().apply {
                                    // [T-android-gemini3-thoughtsig / #179] The
                                    // signature is a sibling of functionCall on the
                                    // part object, not nested inside it.
                                    if (requiresSig && !part.thoughtSignature.isNullOrEmpty()) {
                                        put("thoughtSignature", part.thoughtSignature)
                                    }
                                    put("functionCall", JSONObject().apply {
                                        put("name", part.name)
                                        put("args", part.input)
                                    })
                                })
                                // [fix-antigravity-thought-signature-v2] Part
                                // level — Gemini proto rejects unknown fields
                                // inside function_call itself.
                                part.thoughtSignature?.takeIf { it.isNotEmpty() }?.let {
                                    put("thoughtSignature", it)
                                }
                            })
                        }
                        is AgentContentPart.ToolResult -> {
                            if (part.id in unsignedToolCallIds) {
                                // [T-android-gemini3-thoughtsig / #179] Its paired
                                // functionCall became text, so this result must too —
                                // a functionResponse with no matching functionCall is
                                // itself a 400.
                                // [T-gemini-unsigned-narration] Prose again (see
                                // narratedToolResult), and the image a result
                                // carried still goes along, as on the signed path.
                                parts.put(JSONObject().put("text", narratedToolResult(part.content, part.isError)))
                                val trBytes = part.imageData
                                if (trBytes != null && trBytes.isNotEmpty()) {
                                    parts.put(inlinePart(trBytes, part.imageMimeType))
                                }
                            } else {
                                val responseObj = JSONObject()
                                responseObj.put("name", part.name)
                                val responseContent = JSONObject()
                                val safeContent = part.content.ifEmpty { " " }
                                responseContent.put("result", safeContent)
                                if (part.isError) responseContent.put("error", true)
                                responseObj.put("response", responseContent)
                                parts.put(JSONObject().put("functionResponse", responseObj))
                                // [T-android-toolresult-image-dropped] functionResponse
                                // carries only the `result` string, so read_image's
                                // pixels were dropped here exactly as in the OpenAI
                                // paths. Gemini takes heterogeneous parts in one turn,
                                // so the bytes go straight after as inlineData.
                                val trBytes = part.imageData
                                if (trBytes != null && trBytes.isNotEmpty()) {
                                    parts.put(inlinePart(trBytes, part.imageMimeType))
                                }
                            }
                        }
                        is AgentContentPart.ImageData -> {
                            parts.put(inlinePart(part.data, part.mimeType))
                        }
                    }
                }
            } else {
                // Legacy: plain text with optional images
                if (index == lastUserIndex && imageParts.isNotEmpty()) {
                    for (part in imageParts) {
                        parts.put(inlinePart(part.data, part.mimeType))
                    }
                }
                val legacyText = msg.content.ifEmpty { " " }
                parts.put(JSONObject().put("text", legacyText))
            }
            // [T-gemini-empty-part-oneof-400] Parity with iOS convertMessages: a
            // turn whose only content was an empty .Text (skipped above) would
            // otherwise emit an empty parts[] → Gemini 400 ("contents[N].parts
            // must not be empty"). Fall back to a placeholder so parts is never
            // empty. Matches iOS's "(empty)" fallback.
            if (parts.length() == 0) {
                parts.put(JSONObject().put("text", "(empty)"))
            }
            content.put("parts", parts)
            contents.put(content)
        }
        body.put("contents", contents)

        // [OpenMinis#226] Audio-output models reject systemInstruction with 400
        // "Developer instruction is not enabled for this model", the same way they reject
        // a thinking config. Keyed off the declared output modality (the property actually
        // responsible) rather than the model id. Dropping it costs nothing: the preamble
        // is guidance for a text responder, and a TTS model speaks `contents` verbatim.
        val rejectsSystemInstruction = "audio" in model.outputModalities.orEmpty()
        if (systemPrompt != null && !rejectsSystemInstruction) {
            body.put("systemInstruction", JSONObject().put(
                "parts", JSONArray().put(JSONObject().put("text", systemPrompt))
            ))
        }

        // Tools
        //
        // [T-android-gemini-tool-field] The wrapper key is `functionDeclarations`,
        // camelCase — the REST JSON spelling. `function_declarations` is the
        // proto/gRPC field name; Google's own endpoint accepts either, which is
        // why this went unnoticed, but relays that transcode the request do not:
        // a control-variable probe against the same Flash model returned a real
        // `functionCall` for camelCase and TOOL_UNAVAILABLE for snake_case, and
        // one native streaming request came back HTTP 200 with `parts: []` and
        // finishReason STOP — the "model returned an empty response" the user
        // sees. iOS has always sent camelCase (GeminiProvider.swift:193, :262),
        // which is why the same account works there and not here.
        //
        // toolConfig goes with it for the same reason: iOS sends an explicit
        // AUTO functionCallingConfig on both the streaming and non-streaming
        // paths. Omitting it leaves the calling mode to the endpoint's default,
        // and a relay that defaults differently can decline to call tools at all
        // while still answering 200.
        if (tools.isNotEmpty()) {
            val funcDecls = JSONArray()
            for (tool in tools) {
                funcDecls.put(tool.toGeminiJson())
            }
            body.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", funcDecls)))
            body.put(
                "toolConfig",
                JSONObject().put("functionCallingConfig", JSONObject().put("mode", "AUTO")),
            )
        }

        val config = JSONObject()
        // Defense-in-depth clamp (see AnthropicProvider) — an over-range
        // maxOutputTokens is a deterministic 400 on Gemini.
        config.put("maxOutputTokens", clampOutboundMaxTokens(maxTokens, effectiveMaxOutputTokens(model)))
        if (temperature != null) {
            config.put("temperature", clampOutboundTemperature(temperature))
        }

        // Thinking configuration (model-specific)
        buildThinkingConfig(thinkingLevel, thinkingFormat)?.let { thinkingConfig ->
            config.put("thinkingConfig", thinkingConfig)
        }

        // Response modalities — required for Gemini to actually emit inlineData
        // image/audio parts. Without this, image-generation models return only
        // text tokens and the caller's --output file stays empty. Mirrors iOS
        // GeminiProvider.swift:401-407.
        val outputs = model.outputModalities.orEmpty()
        when {
            "audio" in outputs -> config.put("responseModalities", JSONArray().put("AUDIO"))
            "image" in outputs -> config.put(
                "responseModalities",
                JSONArray().put("TEXT").put("IMAGE"),
            )
        }

        body.put("generationConfig", config)

        return body
    }

    /**
     * Build model-specific thinking config.
     * - Gemini 3.x and later (by major version): uses thinkingLevel string + includeThoughts
     * - Gemini 2.5 Pro: uses thinkingBudget (128-16384)
     * - Gemini 2.5 Flash: uses thinkingBudget (0-8192)
     * - Gemini 2.5 Flash Lite: no thinking support
     */
    private fun buildThinkingConfig(
        level: ThinkingLevel,
        format: ThinkingRuleResolver.GeminiThinkingFormat? = null,
    ): JSONObject? {
        // [T-thinking-rules-phase2] The per-family rules now live in
        // ThinkingRuleResolver.geminiThinkingConfig so every vendor's thinking contract
        // is described in ONE place. Behaviour is byte-for-byte unchanged — verified by
        // a reflection cross-check against this method's previous body (0 diffs across
        // 10 models x 7 levels) and pinned by ThinkingWireGeminiAnthropicSnapshotTest.
        val cfg = ThinkingRuleResolver.geminiThinkingConfig(model.id, level, format)
        com.openminis.app.logging.AppLogger.info(
            "Thinking",
            "[resolve] provider=gemini model=${model.id} level=${level.name} " +
                "keys=[${cfg?.keys()?.asSequence()?.sorted()?.joinToString(",") ?: ""}]",
        )
        return cfg
    }

    /** Extract text from all non-thought parts. */
    private fun extractText(json: JSONObject): String {
        return extractTextAndThinking(json).first
    }

    /** Separate thought parts (thought=true) from regular text parts. */
    private fun extractTextAndThinking(json: JSONObject): Pair<String, String> {
        val candidates = json.optJSONArray("candidates") ?: return "" to ""
        val first = candidates.optJSONObject(0) ?: return "" to ""
        val content = first.optJSONObject("content") ?: return "" to ""
        val parts = content.optJSONArray("parts") ?: return "" to ""

        val textBuilder = StringBuilder()
        val thinkingBuilder = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            val text = part.safeOptString("text", "")
            if (text.isEmpty()) continue
            if (part.optBoolean("thought", false)) {
                thinkingBuilder.append(text)
            } else {
                textBuilder.append(text)
            }
        }
        return textBuilder.toString() to thinkingBuilder.toString()
    }

    /**
     * Extract inline binary media (images/audio) from response candidate parts.
     * Mirrors iOS GeminiProvider.extractResponseContent (GeminiProvider.swift:529-549) —
     * Gemini returns generated images as `inlineData: { mimeType, data (base64) }`.
     */
    private fun extractInlineMedia(json: JSONObject): List<LLMMediaAttachment> {
        val candidates = json.optJSONArray("candidates") ?: return emptyList()
        val first = candidates.optJSONObject(0) ?: return emptyList()
        val content = first.optJSONObject("content") ?: return emptyList()
        val parts = content.optJSONArray("parts") ?: return emptyList()

        val out = mutableListOf<LLMMediaAttachment>()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val inline = part.optJSONObject("inlineData") ?: continue
            val mime = inline.safeOptString("mimeType", "")
            val b64 = inline.safeOptString("data", "")
            if (mime.isEmpty() || b64.isEmpty()) continue
            val bytes = try {
                Base64.decode(b64, Base64.DEFAULT)
            } catch (e: Throwable) {
                android.util.Log.d("ModelUseImage", "gemini inlineData base64 decode failed: ${e.message}")
                continue
            }
            val type = when {
                mime.startsWith("image/") -> LLMMediaAttachment.MediaType.IMAGE
                mime.startsWith("audio/") -> LLMMediaAttachment.MediaType.AUDIO
                mime.startsWith("video/") -> LLMMediaAttachment.MediaType.VIDEO
                else -> LLMMediaAttachment.MediaType.IMAGE  // iOS fallback
            }
            android.util.Log.d("ModelUseImage", "gemini inlineData received: mime=$mime bytes=${bytes.size}")
            out.add(LLMMediaAttachment(type, mime, bytes))
        }
        return out
    }

    private fun extractFunctionCalls(json: JSONObject): List<Triple<String, JSONObject, String?>> {
        val candidates = json.optJSONArray("candidates") ?: return emptyList()
        val first = candidates.optJSONObject(0) ?: return emptyList()
        val content = first.optJSONObject("content") ?: return emptyList()
        val parts = content.optJSONArray("parts") ?: return emptyList()

        val calls = mutableListOf<Triple<String, JSONObject, String?>>()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            val fc = part.optJSONObject("functionCall") ?: continue
            val name = fc.safeOptString("name", "")
            val args = fc.optJSONObject("args") ?: JSONObject()
            if (name.isNotEmpty()) {
                calls.add(
                    Triple(
                        name,
                        args,
                        part.safeOptString("thoughtSignature", "")
                            .ifEmpty { part.safeOptString("thought_signature", "") }
                            .ifEmpty { null },
                    ),
                )
            }
        }
        return calls
    }

    private fun extractFinishReason(json: JSONObject): String? {
        val candidates = json.optJSONArray("candidates") ?: return null
        val first = candidates.optJSONObject(0) ?: return null
        val reason = first.safeOptString("finishReason", "").ifEmpty { return null }
        return when (reason) {
            "STOP" -> "end_turn"
            "MAX_TOKENS" -> "max_tokens"
            else -> reason.lowercase()
        }
    }

    /**
     * Parse `usageMetadata` into [LLMUsage]. [GH#384]
     *
     * Google's shape differs from this app's convention in two ways:
     *
     * 1. `candidatesTokenCount` counts ONLY the visible answer. Gemini 3.x
     *    bills thinking separately in `thoughtsTokenCount`, the API keeping
     *    `totalTokenCount = prompt + candidates + thoughts`, so reading
     *    candidates alone drops every thinking token. Captured on
     *    gemini-3.8-flash: prompt 11, candidates 20, thoughts 310 — 94% of the
     *    output went unreported.
     *
     * 2. `promptTokenCount` is the FULL input, cache included, while
     *    `inputTokens` here means the FRESH part and the cached part travels in
     *    `cacheReadInputTokens` (same as [OpenAIProvider]'s extractUsage).
     *    Reporting the full prompt AND the cache double-counts it: hit rate is
     *    `cacheRead / (input + cacheRead)`, so a real 91.8% hit (45026 of
     *    49016) would render as 47.8%. `latestContextTokens` keeps the full
     *    prompt, since that IS the context size.
     *
     * `cachedContentTokenCount` appears only on the FINAL chunk of a stream, so
     * most chunks legitimately report no cache; null (not 0) marks "this chunk
     * said nothing about caching".
     */
    private fun extractUsage(json: JSONObject): LLMUsage? {
        val usage = json.optJSONObject("usageMetadata") ?: return null
        val totalInput = usage.optInt("promptTokenCount", 0)
        val cacheRead = usage.optInt("cachedContentTokenCount").takeIf { it > 0 }
        val freshInput = (totalInput - (cacheRead ?: 0)).coerceAtLeast(0)
        return LLMUsage(
            inputTokens = freshInput,
            outputTokens = usage.optInt("candidatesTokenCount", 0),
            cacheCreationInputTokens = null,
            cacheReadInputTokens = cacheRead,
            latestContextTokens = totalInput,
        )
    }

    private fun mapHttpError(statusCode: Int, body: String, retryAfterMs: Long? = null): LLMError {
        // [T-provider-verbatim-errors] Gemini's own message text is the banner
        // text; the status stays structured on the error object.
        val detail = com.openminis.app.data.model.providerErrorMessage(body)
        // [T-multi-api-key] Gemini reports a spent key as 429 RESOURCE_EXHAUSTED
        // with `quota` / `billing` in the status. Classify before the 429 rung
        // so a hard quota wall (which no amount of waiting clears) is not
        // mistaken for a per-minute rate limit.
        if (isQuotaExhaustedResponse(statusCode, body)) {
            return LLMError.QuotaExhausted(detail, httpStatus = statusCode)
        }
        if (statusCode == 401 || statusCode == 403) {
            return LLMError.InvalidApiKey(detail, httpStatus = statusCode)
        }
        if (statusCode == 429) {
            return LLMError.RateLimited(detail, retryAfterMs = retryAfterMs, httpStatus = statusCode)
        }
        val transientCodes = setOf(500, 502, 503, 504, 529)
        // [OPT2-retry-after] Carry Retry-After on transient 5xx bodies.
        if (statusCode in transientCodes) {
            return LLMError.TransientError(detail, retryAfterMs, httpStatus = statusCode)
        }
        return LLMError.ProviderError(detail, httpStatus = statusCode)
    }

    private fun mapError(error: Throwable): LLMError {
        if (error is LLMError) return error
        // [T-android-tls-trust-error] A rejected certificate is not a network
        // blip: named, not retried on the same model, explained to the user.
        com.openminis.app.provider.TlsFailure.toLLMError(error, basePath)?.let { return it }
        if (error is java.io.IOException) return LLMError.NetworkError(error)
        return LLMError.Unknown(error)
    }
}

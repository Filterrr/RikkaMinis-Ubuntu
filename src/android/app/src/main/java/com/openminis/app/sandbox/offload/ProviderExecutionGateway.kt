package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.LLMResponse
import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.model.ThinkingLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Main-process SINGLE entry point for every LLM / provider call.
 *
 * TF-D core: the app process (`:app`) must NEVER create a provider or call
 * `provider.sendMessage` / `provider.streamMessage` / `generateImage`
 * directly. All such calls route through [ModelExecutionService] living in
 * the short-lived `:modelservice` process, whose native heap (DirectByteBuffer
 * response buffers, JSON/image decode) returns to the OS when the worker
 * self-reaps — the only reliable leak containment that in-process GC cannot
 * achieve.
 *
 * Responsibilities (single chokepoint):
 *   - build the serialised request (TF-A observation, TF-B lifecycle protocol,
 *     TF-C file-reference pressure are all consumed here)
 *   - start `:modelservice` and read back the streamed chunks / result file
 *   - classify failures into a typed result — NEVER silently fall back to a
 *     main-process provider call.
 *
 * The only legal place that instantiates a provider is [ModelExecutionService]
 * (the worker). This file deliberately holds no reference to any concrete
 * `LLMProvider` implementation and never imports `ProviderFactory`.
 *
 * A request that cannot be dispatched returns [SendResult.Unavailable] /
 * throws a typed stream exception — the caller retries / switches provider /
 * surfaces the error. It does NOT drop back into in-process execution.
 */
object ProviderExecutionGateway {

    /**
     * Typed non-streaming outcome. There is deliberately NO "fallback to
     * in-process provider" branch — a failure here is surfaced to the caller
     * so it can retry via the gateway again, switch provider, or show an error.
     */
    sealed class SendResult {
        /** The worker wrote a result.json we could parse. */
        data class Success(
            val response: LLMResponse,
            val rawJson: String,
        ) : SendResult()

        /**
         * The worker ran but produced a typed error (missing_api_key,
         * model_use_failed, audio_input_unsupported_provider, …).
         * [exitCode] matches the protocol's non-zero exit codes.
         */
        data class RemoteFailure(
            val code: String,
            val message: String,
            val exitCode: Int,
        ) : SendResult()

        /**
         * The worker could not even be dispatched / its result could not be
         * read before timeout (staging dir issue, startService failed, the
         * result never materialised, or an unparseable result). The caller
         * may retry via the gateway.
         */
        data class Unavailable(val reason: String) : SendResult()
    }

    /**
     * Build the serialised request JSON for a non-streaming (or streaming)
     * run, routing through [ModelExecutionDispatcher.buildRequestJson] so all
     * four-way-synced fields / TF-A observation / TF-B protocol stay in one
     * place. Pure function — JVM-testable, no Context needed.
     */
    fun buildRequest(
        instance: ProviderInstance,
        model: LLMModel,
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart>,
        inputJson: String,
        outputExt: String?,
        tools: List<AgentToolDefinition> = emptyList(),
        thinkingLevel: ThinkingLevel = ThinkingLevel.OFF,
        streaming: Boolean = false,
        firstChunkBudgetMs: Long? = null,
        oauthAccessToken: String? = null,
        workBuddyAuth: org.json.JSONObject? = null,
        credentialIndex: Int = 0,
    ): String = ModelExecutionDispatcher.buildRequestJson(
        instance = instance,
        model = model,
        messages = messages,
        systemPrompt = systemPrompt,
        maxTokens = maxTokens,
        temperature = temperature,
        imageParts = imageParts,
        inputJson = inputJson,
        outputExt = outputExt,
        tools = tools,
        thinkingLevel = thinkingLevel,
        streaming = streaming,
        firstChunkBudgetMs = firstChunkBudgetMs,
        oauthAccessToken = oauthAccessToken,
        workBuddyAuth = workBuddyAuth,
        credentialIndex = credentialIndex,
    )

    /**
     * Non-streaming send: dispatch to `:modelservice` and parse the worker's
     * result into an [LLMResponse]. Returns a typed [SendResult].
     *
     * On success the worker already committed result.json atomically and
     * (per TF-B) waited for our client.ack before self-reaping, so the native
     * heap is returning to the OS. On any dispatch failure we return
     * [SendResult.Unavailable] — the caller must NOT fabricate an in-process
     * provider call.
     */
    suspend fun send(
        context: Context,
        instance: ProviderInstance,
        model: LLMModel,
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart> = emptyList(),
        inputJson: String = "",
        outputExt: String? = null,
        tools: List<AgentToolDefinition> = emptyList(),
        thinkingLevel: ThinkingLevel = ThinkingLevel.OFF,
        firstChunkBudgetMs: Long? = null,
        credentialIndex: Int = 0,
    ): SendResult {
        // [fix-encrypted-prefs-wipe-multiprocess] Resolve OAuth credentials
        // HERE, in the app process, before serializing the request. The
        // worker (:modelservice) cannot read EncryptedSharedPreferences or
        // AntigravityCredentialStore — per-process AndroidKeystore makes the
        // worker's create() fail, and its old self-healing path then WIPED
        // the store. The token rides inline in request.json (app-private
        // cacheDir, same uid) instead.
        val inlineCredential = resolveInlineCredential(context, instance, credentialIndex)
        // [T-workbuddy-oauth] WorkBuddy needs more than a bearer token across
        // the process boundary (tenant headers), so it travels separately.
        val workBuddyAuth = resolveWorkBuddyInlineCredential(context, instance)
        // [feat/desensitize-mode] 脱敏模式：发往 :modelservice 之前先把敏感内容
        // 换成占位符；回答回来后在下面还原。
        val redactedRequest = if (com.openminis.app.data.DesensitizeModeStore.isEnabled) {
            com.openminis.app.data.SensitiveDataRedactor.protect(messages, systemPrompt)
        } else {
            null
        }
        val requestJson = buildRequest(
            instance = instance,
            model = model,
            messages = redactedRequest?.messages ?: messages,
            systemPrompt = redactedRequest?.systemPrompt ?: systemPrompt,
            maxTokens = maxTokens,
            temperature = temperature,
            imageParts = imageParts,
            inputJson = redactedRequest?.let { com.openminis.app.data.SensitiveDataRedactor.redactJsonText(it.session, inputJson) } ?: inputJson,
            outputExt = outputExt,
            tools = tools,
            thinkingLevel = thinkingLevel,
            streaming = false,
            firstChunkBudgetMs = firstChunkBudgetMs,
            oauthAccessToken = inlineCredential,
            workBuddyAuth = workBuddyAuth,
            credentialIndex = credentialIndex,
        )
        val raw = ModelExecutionDispatcher.dispatch(context, requestJson)
            ?: return SendResult.Unavailable("model service dispatch failed or timed out")
        val result = parseNonStreamingResult(raw)
        if (redactedRequest != null && result is SendResult.Success) {
            return result.copy(
                response = result.response.copy(text = redactedRequest.session.restore(result.response.text)),
            )
        }
        return result
    }

    /**
     * App-process credential resolution for OAuth-backed provider instances.
     * Returns the fresh access token to embed in the request JSON, or null
     * when the instance is not OAuth-backed (API-key instances keep the
     * worker's own read path) or no valid token exists (the worker will then
     * surface the typed missing-credential error).
     * [T-multi-api-key] [credentialIndex] is accepted for signature symmetry
     * with the API-key path, but Antigravity is OAuth-only by construction: it
     * has exactly one credential (the logged-in account), so no index other
     * than 0 addresses anything. The parameter is deliberately NOT used to
     * select a token — silently returning some other account's token for a
     * bogus index would be worse than resolving the single real one.
     */
    private suspend fun resolveInlineCredential(
        context: Context,
        instance: ProviderInstance,
        credentialIndex: Int,
    ): String? {
        if (instance.providerType != com.openminis.app.data.model.ProviderType.antigravity) return null
        return try {
            com.openminis.app.provider.antigravity.AntigravityCredentialStore
                .validAccessToken(context, instance.id)
        } catch (t: Throwable) {
            android.util.Log.w("ProviderExecGateway", "inline antigravity credential resolve failed: ${t.message}")
            null
        }
    }

    /**
     * [T-workbuddy-oauth] App-process resolution of the WorkBuddy credential
     * bundle (bearer token plus the tenant identity fields the backend routes
     * by). Returns null when the instance is not WorkBuddy-backed or has never
     * signed in — the worker then reports the ordinary missing-credential error.
     *
     * An expired token is rotated HERE, in the app process, because the worker
     * can neither reach the refresh token nor the encrypted store it lives in.
     */
    private suspend fun resolveWorkBuddyInlineCredential(
        context: Context,
        instance: ProviderInstance,
    ): org.json.JSONObject? {
        if (instance.providerType != com.openminis.app.data.model.ProviderType.workBuddy) return null
        return try {
            val store = com.openminis.app.provider.workbuddy.WorkBuddyCredentialStore
            val stored = store.loadTokens(context, instance.id) ?: return null
            val tokens = if (stored.isExpired && stored.hasRefreshToken) {
                store.refreshAccessToken(context, instance.id) ?: stored
            } else {
                stored
            }
            org.json.JSONObject().apply {
                put("accessToken", tokens.accessToken)
                put("refreshToken", tokens.refreshToken)
                put("expiresAt", tokens.expiresAt)
                put("uid", tokens.uid)
                put("enterpriseId", tokens.enterpriseId)
                put("nickname", tokens.nickname ?: "")
                put("domain", tokens.domain)
                put("region", tokens.region)
            }
        } catch (t: Throwable) {
            android.util.Log.w("ProviderExecGateway", "inline workbuddy credential resolve failed: ${t.message}")
            null
        }
    }

    /**
     * Parse a worker result.json string into a typed [SendResult].
     * Standalone pure function so JVM tests can pin failure classification
     * without a Context / worker.
     */
    fun parseNonStreamingResult(raw: String): SendResult {
        val obj = try { JSONObject(raw) } catch (_: Throwable) {
            return SendResult.Unavailable("result JSON unparseable")
        }
        val errorCode = obj.optString("error", "")
        if (errorCode.isNotEmpty()) {
            return SendResult.RemoteFailure(
                code = errorCode,
                message = obj.optString("message", ""),
                exitCode = obj.optInt("exit_code", 1),
            )
        }
        val media = (obj.optJSONArray("media_files") ?: JSONArray()).let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val m = arr.optJSONObject(i) ?: return@mapNotNull null
                val b64 = m.optString("data", "")
                if (b64.isEmpty()) return@mapNotNull null
                com.openminis.app.data.model.LLMMediaAttachment(
                    type = com.openminis.app.data.model.LLMMediaAttachment.MediaType.values()
                        .firstOrNull { it.value == m.optString("type", "") }
                        ?: com.openminis.app.data.model.LLMMediaAttachment.MediaType.IMAGE,
                    mimeType = m.optString("mime_type", "application/octet-stream"),
                    data = java.util.Base64.getDecoder().decode(b64),
                )
            }
        }
        val usage = obj.optJSONObject("usage")?.let { u ->
            com.openminis.app.data.model.LLMUsage(
                inputTokens = u.optInt("input_tokens", 0),
                outputTokens = u.optInt("output_tokens", 0),
            )
        }
        return SendResult.Success(
            response = LLMResponse(
                text = obj.optString("text", ""),
                stopReason = obj.optString("stop_reason", "").ifEmpty { null },
                usage = usage,
                mediaAttachments = media,
            ),
            rawJson = raw,
        )
    }

    /**
     * Streaming send: dispatch a `"streaming":true` request to `:modelservice`
     * and return its chunks as a [Flow]. Failures surface as typed
     * [ModelExecutionStreamException] subclasses (0-chunk → caller MAY retry;
     * has-chunk → caller MUST NOT re-send). There is no in-process fallback:
     * a remote failure is a real failure.
     */
    fun stream(
        context: Context,
        instance: ProviderInstance,
        model: LLMModel,
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart> = emptyList(),
        tools: List<AgentToolDefinition> = emptyList(),
        thinkingLevel: ThinkingLevel = ThinkingLevel.OFF,
        inputJson: String = "",
        outputExt: String? = null,
        firstChunkBudgetMs: Long? = null,
        credentialIndex: Int = 0,
    ): Flow<LLMStreamChunk> {
        // [fix-encrypted-prefs-wipe-multiprocess] Same app-process credential
        // resolution as send() — the worker must never touch EncryptedPrefs.
        // The suspend resolve runs inside the flow builder (collection is
        // always on a coroutine, so this is a legal suspend context).
        return flow {
            val inlineCredential = resolveInlineCredential(context, instance, credentialIndex)
            // [T-workbuddy-oauth] Same reasoning as send(): the tenant identity
            // fields cannot be recovered worker-side.
            val workBuddyAuth = resolveWorkBuddyInlineCredential(context, instance)
            // [feat/desensitize-mode] 脱敏模式：请求送进 :modelservice 前先脱敏，
            // 流式回来的文本在下面逐块还原（占位符可能被拆在相邻 delta 里）。
            val redactedRequest = if (com.openminis.app.data.DesensitizeModeStore.isEnabled) {
                com.openminis.app.data.SensitiveDataRedactor.protect(messages, systemPrompt)
            } else {
                null
            }
            val requestJson = buildRequest(
                instance = instance,
                model = model,
                messages = redactedRequest?.messages ?: messages,
                systemPrompt = redactedRequest?.systemPrompt ?: systemPrompt,
                maxTokens = maxTokens,
                temperature = temperature,
                imageParts = imageParts,
                inputJson = redactedRequest?.let { com.openminis.app.data.SensitiveDataRedactor.redactJsonText(it.session, inputJson) } ?: inputJson,
                outputExt = outputExt,
                tools = tools,
                thinkingLevel = thinkingLevel,
                streaming = true,
                firstChunkBudgetMs = firstChunkBudgetMs,
                oauthAccessToken = inlineCredential,
                workBuddyAuth = workBuddyAuth,
                credentialIndex = credentialIndex,
            )
            val session = redactedRequest?.session
            if (session == null || !session.changed) {
                emitAll(ChatStreamOffloadHandler.stream(context, requestJson, thinkingLevel.isEnabled))
                return@flow
            }
            // 嵌套类只能通过**类名**引用 —— Kotlin 不支持经由实例取值
            // 引用 companion/嵌套类，所以写全名而不是先存进 val。
            val textRestorer = com.openminis.app.data.SensitiveDataRedactor.StreamingRestorer(session)
            val thinkingRestorer = com.openminis.app.data.SensitiveDataRedactor.StreamingRestorer(session)
            // `flow { }` 的 block receiver 是本流的 FlowCollector；`collect { }`
            // 的 lambda 没有 receiver（signature 是 suspend (T) -> Unit），所以
            // 下面统一用显式别名 downstream 发事件，读起来不依赖作用域推断。
            val downstream = this
            ChatStreamOffloadHandler.stream(context, requestJson, thinkingLevel.isEnabled).collect { chunk ->
                when (chunk) {
                    is LLMStreamChunk.Text -> {
                        // 文字里的占位符还原成原值；可能被拆在相邻 delta 里的
                        // 占位符前缀由 StreamingRestorer 先扣住，下一块到了再定。
                        val out = textRestorer.push(chunk.text)
                        if (out.isNotEmpty()) downstream.emit(LLMStreamChunk.Text(out))
                    }
                    is LLMStreamChunk.ThinkingDelta -> {
                        val out = thinkingRestorer.push(chunk.text)
                        if (out.isNotEmpty()) downstream.emit(LLMStreamChunk.ThinkingDelta(out))
                    }
                    is LLMStreamChunk.ReasoningContent -> {
                        downstream.emit(LLMStreamChunk.ReasoningContent(session.restore(chunk.content)))
                    }
                    is LLMStreamChunk.ToolInputDelta -> {
                        // 工具参数是「累积快照」，直接整段还原即可（未闭合的
                        // 占位符 restore 不会动它，等 ToolCallComplete 再收起）。
                        downstream.emit(chunk.copy(accumulated = session.restore(chunk.accumulated)))
                    }
                    is LLMStreamChunk.ToolCallComplete -> {
                        downstream.emit(chunk.copy(args = session.restoreJson(chunk.args)))
                    }
                    else -> downstream.emit(chunk)
                }
            }
            // 流干净结束：把扣住的尾巴吐出来，不丢字。
            val tailText = textRestorer.flush()
            if (tailText.isNotEmpty()) downstream.emit(LLMStreamChunk.Text(tailText))
            val tailThinking = thinkingRestorer.flush()
            if (tailThinking.isNotEmpty()) downstream.emit(LLMStreamChunk.ThinkingDelta(tailThinking))
        }
    }

    /**
     * Image-generation send: dispatch an OpenAI-Compat image request to
     * `:modelservice` (which routes to /v1/images/generations when the request
     * carries a media outputExt) and return the generated attachments wrapped
     * in an [LLMResponse] (media-first), or a typed failure. No main-process
     * provider creation.
     */
    suspend fun generateImage(
        context: Context,
        instance: ProviderInstance,
        model: LLMModel,
        prompt: String,
        n: Int = 1,
        size: String? = null,
        quality: String? = null,
        aspectRatio: String? = null,
        imageSize: String? = null,
        generationConfig: Map<String, String> = emptyMap(),
        credentialIndex: Int = 0,
    ): SendResult {
        val genInput = JSONObject().apply {
            put("prompt", prompt)
            put("n", n.coerceIn(1, 4))
            size?.takeIf { it.isNotBlank() }?.let { put("size", it) }
            quality?.takeIf { it.isNotBlank() }?.let { put("quality", it) }
            if (!aspectRatio.isNullOrBlank() || !imageSize.isNullOrBlank() || generationConfig.isNotEmpty()) {
                put("generation_config", JSONObject().apply {
                    aspectRatio?.takeIf { it.isNotBlank() }?.let { put("aspect_ratio", it) }
                    imageSize?.takeIf { it.isNotBlank() }?.let { put("image_size", it) }
                    for ((key, value) in generationConfig) put(key, value)
                })
            }
        }.toString()
        return send(
            context = context,
            instance = instance,
            model = model,
            messages = listOf(LLMMessage(role = LLMMessage.Role.USER, content = prompt)),
            systemPrompt = null,
            maxTokens = 4096,
            temperature = null,
            imageParts = emptyList(),
            inputJson = genInput,
            outputExt = "png",
            credentialIndex = credentialIndex,
            // [R4-budget-parity] Image generation queues server-side for a
            // long time; same adaptive budget treatment as chat.
            firstChunkBudgetMs = com.openminis.app.diagnostics.ProviderHealthTracker
                .AdaptiveTtfbBudget.budgetMs(
                    com.openminis.app.diagnostics.ProviderHealthTracker
                        .AdaptiveTtfbBudget.recordedTtfbs(model.id),
                    com.openminis.app.sandbox.offload.FirstChunkTimeoutPolicy
                        .GENERATION_TIMEOUT_SEC * 1000L,
                ),
        )
    }
}
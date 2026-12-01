package com.openminis.app.provider.openai

import android.util.Base64
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.isQuotaExhaustedResponse
import com.openminis.app.data.model.parseRetryAfterMs
import com.openminis.app.data.model.providerErrorMessage
import com.openminis.app.network.GzipRequestInterceptor
import com.openminis.app.data.model.LLMMediaAttachment
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.LLMResponse
import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.data.model.LLMUsage
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.data.model.WireToolIdMap
import com.openminis.app.data.model.isKimiNativeToolId
import com.openminis.app.data.model.logWireToolIds
import com.openminis.app.data.model.wireToolIdWithSuffix
import com.openminis.app.data.model.hasImageInput
import com.openminis.app.provider.thinking.ThinkingResolveContext
import com.openminis.app.provider.thinking.ThinkingRuleResolver
import com.openminis.app.provider.LLMProvider
import com.openminis.app.sandbox.offload.FirstChunkTimeoutPolicy
import com.openminis.app.provider.applyUserAgentOverride
import com.openminis.app.provider.safeOptString
import com.openminis.app.provider.normalizeToolPairing
import com.openminis.app.provider.clampOutboundMaxTokens
import com.openminis.app.provider.clampOutboundTemperature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import com.openminis.app.provider.failOnSilentEmptyCompletion

// -- Think-tag extraction (case-insensitive, multi-format) --

/**
 * Defines a think-tag format pair: [open] marks the start of thinking
 * content, [close] marks the end. Matching is case-insensitive.
 * [altClose] is an alternative terminator for the same [open] (e.g.
 * DeepSeek R1 closes `<thinking>` with `<response>` instead of `</thinking>`).
 */
internal data class ThinkTagDef(
    val open: String,
    val close: String,
    val altClose: String? = null,
)

/**
 * Explicit think-tag formats. Matching is case-insensitive, so `<thinking>`
 * and `<THINKING>` both match the `<thinking>` entry. These are safe to scan
 * for on ALL models — an explicit tag can't collide with plain prose.
 */
internal val THINK_TAG_FORMATS: List<ThinkTagDef> = listOf(
    ThinkTagDef("<thinking>", "</thinking>", altClose = "<response>"), // DeepSeek R1 style
    ThinkTagDef("<reasoning>", "</reasoning>", altClose = "<response>"),
    ThinkTagDef("[think]", "[/think]"),
    ThinkTagDef("[reasoning]", "[/reasoning]"),
    // [T-think-tag-catalog-expand] Common third-party/self-consistent labels
    // some OpenAI-compatible relays emit inside `content` (half of the
    // "thinking leaked into body" bug): explicit symmetric tags are safe to
    // scan for — an explicit tag can't collide with plain prose. `<Thought>`
    // is seen from several argoshas (case-insensitive, so `<thought>` also
    // matches); `<analysis>` from reflect-style models. altClose handles the
    // common "ends at next <response>" legacy terminator used by gateways
    // that strip `</...>` closers.
    ThinkTagDef("<Thought>", "</Thought>", altClose = "<response>"),
    ThinkTagDef("<analysis>", "</analysis>", altClose = "<response>"),
)

/**
 * Result of a single [scanThinkTags] call.
 */
internal data class ThinkTagScanResult(
    val visible: String,
    val thinking: String,
    val remainingBuffer: String,
    val insideTag: Boolean,
    val currentFormat: ThinkTagDef?,
)

/**
 * Scans [buffer] for think-tag markers (case-insensitive) using [formats].
 *
 * When [insideTag] is true, searches for the [currentFormat] close tag.
 * When false, searches for any open tag from [formats].
 *
 * This is a pure scanner — it does not mutate any state. Callers are
 * responsible for updating their own state from the result.
 *
 * Fast path: when no tag is found, only the trailing partial-tag-prefix
 * (e.g. `<th` of `<thinking>`) is kept buffered — plain text streams
 * through immediately without accumulating (streaming UX must not lag).
 */
internal fun scanThinkTags(
    buffer: String,
    insideTag: Boolean,
    currentFormat: ThinkTagDef?,
    formats: List<ThinkTagDef>,
): ThinkTagScanResult {
    val bufLower = buffer.lowercase()
    val visibleBuilder = StringBuilder()
    val thinkingBuilder = StringBuilder()
    var i = 0
    var tagActive = insideTag
    var activeFormat = currentFormat

    /** Longest tail of [bufLower] that is a prefix of some open tag. */
    fun maxOpenTagPrefixLen(): Int {
        var best = 0
        for (fmt in formats) {
            val open = fmt.open.lowercase()
            val maxLen = minOf(open.length - 1, bufLower.length) // full tag is found by indexOf, never a prefix here
            for (len in maxLen downTo 1) {
                if (open.startsWith(bufLower.substring(bufLower.length - len))) {
                    if (len > best) best = len
                    break
                }
            }
        }
        return best
    }

    while (i < buffer.length) {
        if (!tagActive) {
            // Search for the EARLIEST open tag in the whole (remaining) buffer,
            // across all formats (case-insensitive). We pick by index, not by
            // FORMAT ORDER — the previous directory-order scan could latch onto
            // a `<thinking>` that appears LATER than a `<response>` that precedes
            // it, wrongly swallowing text and letting true thinking leak into
            // the visible body.
            var bestFmt: ThinkTagDef? = null
            var bestIdx = -1
            for (fmt in formats) {
                val openLower = fmt.open.lowercase()
                val idx = bufLower.indexOf(openLower, i)
                if (idx != -1 && (bestIdx == -1 || idx < bestIdx)) {
                    bestIdx = idx
                    bestFmt = fmt
                }
            }
            if (bestFmt != null) {
                // Found a real open tag: emit the preceding visible text, enter
                // the thinking region, and CONSUME the open tag. Continue the
                // loop so a region closed in this same buffer (e.g.
                // <thinking>…</thinking>) can open the next one — previously a
                // single scan returned after the first open tag and dropped
                // everything between it and the close, leaking it to visible.
                val openLen = bestFmt.open.length
                visibleBuilder.append(buffer, i, bestIdx)
                tagActive = true
                activeFormat = bestFmt
                i = bestIdx + openLen
            } else {
                // No open tag anywhere ahead: emit everything except a possible
                // open-tag PREFIX at the tail (kept buffered across chunks).
                val prefixLen = maxOpenTagPrefixLen()
                val keepFrom = buffer.length - prefixLen
                visibleBuilder.append(buffer, i, keepFrom)
                val remaining = buffer.substring(keepFrom)
                return ThinkTagScanResult(visibleBuilder.toString(), thinkingBuilder.toString(), remaining, false, null)
            }
        } else {
            val fmt = activeFormat
            if (fmt != null) {
                // Close candidates: primary close + altClose (e.g. <thinking>
                // can end with either </thinking> or <response>); take the
                // earliest.
                val closes = listOfNotNull(fmt.close, fmt.altClose).map { it.lowercase() }
                var bestIdx = -1
                var bestLen = 0
                for (c in closes) {
                    val idx = bufLower.indexOf(c, i)
                    if (idx != -1 && (bestIdx == -1 || idx < bestIdx)) {
                        bestIdx = idx
                        bestLen = c.length
                    }
                }
                if (bestIdx == -1) {
                    // Close tag not yet arrived — emit thinking text except a
                    // possible close-tag prefix at the tail (any close candidate).
                    var best = 0
                    for (c in closes) {
                        val maxLen = minOf(c.length - 1, bufLower.length)
                        for (len in maxLen downTo 1) {
                            if (c.startsWith(bufLower.substring(bufLower.length - len))) {
                                if (len > best) best = len
                                break
                            }
                        }
                    }
                    val keepFrom = buffer.length - best
                    thinkingBuilder.append(buffer, i, keepFrom)
                    val remaining = buffer.substring(keepFrom)
                    return ThinkTagScanResult(visibleBuilder.toString(), thinkingBuilder.toString(), remaining, true, activeFormat)
                } else {
                    thinkingBuilder.append(buffer, i, bestIdx)
                    i = bestIdx + bestLen
                    tagActive = false
                    activeFormat = null
                    // Loop continues scanning for the next open tag in this
                    // same buffer (handles multiple consecutive regions and
                    // the text between them).
                }
            } else {
                // Defensive: activeFormat should never be null while tagActive.
                // Treat as no-op so the stream never spins.
                break
            }
        }
    }

    return ThinkTagScanResult(visibleBuilder.toString(), thinkingBuilder.toString(), "", false, null)
}

// -- End of think-tag extraction --

class OpenAIProvider constructor(
    private val apiKey: String?,
    override var model: LLMModel = LLMModel.gpt4oMini,
    private val basePath: String = "https://api.openai.com/v1",
    private val extraHeaders: Map<String, String> = emptyMap(),
    /** When true, route through /v1/responses even on API-key providers. */
    private val useResponsesAPI: Boolean = false,
    /**
     * [T-provider-custom-user-agent] Per-provider User-Agent override.
     * null/blank → default UA; non-blank → replaces User-Agent on every
     * outbound request (chat + responses). Only set for custom-base
     * OpenAI-compat instances.
     */
    private val customUserAgent: String? = null,
    /**
     * [T-android-azure-openai] Azure OpenAI mode. When true, requests auth with
     * the `api-key:` header (not `Authorization: Bearer`) and the URL is built
     * as {azureBase}/openai/deployments/{model.id}/{path}?api-version=… from
     * [azureBase] (the raw user endpoint, which carries the ?api-version query).
     * Defaults false so every non-Azure path is byte-for-byte unchanged.
     */
    private val isAzure: Boolean = false,
    /**
     * Raw Azure endpoint the user pasted (with any ?api-version query). Only
     * used when [isAzure]; the factory passes instance.customBaseURL verbatim
     * here because [basePath] has been normalized (/v1 appended, query dropped)
     * which is wrong for Azure's deployments-path routing.
     */
    private val azureBase: String? = null,
) : LLMProvider, com.openminis.app.network.NetworkTagged {
    override val name = "OpenAI"
    override var instanceContext: com.openminis.app.data.model.ProviderInstance? = null

    companion object {
        /** [T-android-max-tokens-default] iOS OpenAIAgentProvider.defaultMaxTokens. */
        const val CHAT_COMPLETIONS_DEFAULT_MAX_TOKENS = 16_384
        const val RESPONSES_DEFAULT_MAX_TOKENS = 32_768

        internal fun defaultMaxOutputTokensFor(chatCompletions: Boolean): Int =
            if (chatCompletions) CHAT_COMPLETIONS_DEFAULT_MAX_TOKENS else RESPONSES_DEFAULT_MAX_TOKENS

        /**
         * [T-codex-gpt-image25-android] The 2.5 image variants, which name
         * themselves inside the image_generation tool object.
         *
         * Separate from [CODEX_IMAGE_MODEL_IDS] because the two questions are
         * different: that one asks "does this route through the Codex image
         * path", this one asks "does the tool object need an explicit model".
         * gpt-image-2 answers yes to the first and no to the second.
         */
        private val CODEX_IMAGE_25_MODEL_IDS = setOf(
            "gpt-image-2.5-sunburst",
            "gpt-image-2.5-flare",
        )

        /**
         * [T-codex-gpt-image2-oauth-android] Every model that goes through the
         * Codex OAuth image_generation path rather than the ordinary
         * Chat Completions / Responses APIs. Must stay in step with the entries
         * OpenAIModelsApi appends after enrichModels.
         */
        private val CODEX_IMAGE_MODEL_IDS = setOf("gpt-image-2") + CODEX_IMAGE_25_MODEL_IDS

        /**
         * [T-android-stale-conn-retry-hang] Streaming time-to-first-byte
         * budget: response HEADERS must arrive within this window. Does NOT
         * bound the SSE body — a flowing stream stays unlimited. This is a REAL
         * dead-upstream signal: a wedged tunnel never reaches headers at all,
         * so 30s here is safe (headers arrive fast even for slow generations).
         */
        private const val STREAM_TTFB_TIMEOUT_MS = 120_000L

        /**
         * [T-android-ttfb-upload-split / #188] Overall ceiling for the UPLOAD
         * phase (call start → requestBodyEnd). Keeps the watchdog effective if
         * the body upload itself wedges (writeTimeout is 30s per write op, but a
         * trickling proxy can dribble bytes forever without tripping it). Chosen
         * generous so a legitimately large body over a slow link isn't cut off:
         * the writeTimeout(30s) already bounds a fully-stalled socket; this only
         * catches the slow-but-never-idle case. Once upload completes the tighter
         * [STREAM_TTFB_TIMEOUT_MS] takes over.
         */
        private const val STREAM_UPLOAD_CAP_MS = 120_000L

        /**
         * First-data-row watchdog budget. A response whose headers arrived but
         * whose first `data:` event never does is considered wedged after this
         * window. 2026-08-26 (fix/long-generation-timeouts): this is now the
         * generous generation backstop for EVERY stream — a long NON-thinking
         * generation can sit silent on the SSE body for many minutes (long
         * deliverables, big-context late turns), and provider silence is not a
         * reliable dead-signal. The former 45s/thinking-split re-exposed
         * non-thinking long generations to a false kill; a genuinely hung
         * upstream still surfaces at this 30-min ceiling.
         */
        private const val STREAM_FIRST_DATA_TIMEOUT_MS =
            com.openminis.app.sandbox.offload.FirstChunkTimeoutPolicy.GENERATION_TIMEOUT_SEC * 1000L
    }

    // MARK: - Image passthrough [T-android-model-use-image-passthrough GH#62]

    /**
     * Arbitrary extra fields merged into the /images/generations JSON body, so
     * `minis-model-use` can pass provider-specific params our fixed schema never
     * modeled (e.g. Volcengine Seedream's `image` for image-to-image,
     * `watermark`, `tools`). User keys WIN over our defaults (response_format)
     * but never replace the resolved `model`. Empty = no passthrough. Set
     * per-call by ModelUseOffloadHandler on a freshly-built provider; never
     * persisted. Values are raw JSON (String/Number/Boolean/JSONObject/JSONArray).
     */
    var imageExtraBody: Map<String, Any?> = emptyMap()

    /**
     * Extra HTTP headers merged into the /images/generations request (added, not
     * replacing the ctor extraHeaders). Per-call, never persisted.
     */
    var imageExtraHeaders: Map<String, String> = emptyMap()

    /**
     * Optional endpoint-path override for the image request (e.g. a non-standard
     * `/api/v3/images/generations`). When set, replaces the hardcoded
     * `/images/generations` path (base URL + this verbatim). null = default path.
     */
    var imagePathOverride: String? = null

    // MARK: - Chat passthrough [T-android-model-use-passthrough-mode / GH#72]

    /**
     * Arbitrary extra fields merged into the chat/completions AND responses
     * request bodies, mirroring [imageExtraBody] on the image path. Populated
     * per-call by ModelUseOffloadHandler from the input JSON's explicit
     * `extra_body` / `passthrough.body` envelope (never from implicit top-level
     * keys — the chat schema owns its top level). User keys WIN over our
     * defaults (e.g. `plugins`, `web_search_options`, provider-specific knobs)
     * but `model` is force-restored after the merge. Empty = no passthrough.
     * Mirrors iOS OpenAIProvider.chatExtraBody.
     */
    var chatExtraBody: Map<String, Any?> = emptyMap()

    /**
     * Extra HTTP headers merged into chat/completions and /responses requests,
     * applied AFTER the default set → same-name REPLACE semantics over every
     * default (including Authorization/Content-Type). Per-call, never persisted.
     * Mirrors iOS OpenAIProvider.extraHeaders (promoted to all endpoints).
     */
    var chatExtraHeaders: Map<String, String> = emptyMap()

    // MARK: - Per-request headers [T-android-copilot-per-request-headers]

    /**
     * Headers DERIVED from the outgoing body, applied to every chat/responses
     * request. Null (the default) for every provider that does not need them.
     *
     * Exists because some headers are only correct per request and are wrong
     * the moment they are pinned at construction. GitHub Copilot is the case
     * that forced it: `X-Initiator` must say `agent` when the loop is feeding
     * tool results back and `user` when a person typed, and
     * `Copilot-Vision-Request` must be set only when images are actually
     * attached. Both were fixed at build time to `user` / absent, so every
     * agent turn was labelled as human traffic — which is the specific thing
     * that gets a Copilot account flagged — and `X-Request-Id` repeated one
     * UUID for the whole life of the provider instead of identifying a request.
     *
     * A lambda rather than a subclass hook, so the shared request builder stays
     * free of provider-specific branching; the same reason iOS keeps it a
     * closure. Applied in [buildRequest], which is the single choke point every
     * chat and responses call already passes through.
     */
    var perRequestHeaders: ((org.json.JSONObject) -> Map<String, String>)? = null

    /**
     * [T-android-opencode-session-header] Id of the conversation this provider
     * is serving, used only to derive OpenCode Go's `x-opencode-session`
     * header (see [com.openminis.app.provider.OpenCodeSessionHeader]).
     *
     * A `var` read at request time rather than a constructor value, because a
     * provider outlives the event this id changes on: a brand-new chat builds
     * its provider while still a draft (`ChatViewModel.loadSession`), and the
     * real UUID only exists once `ensureSession()` persists the row on the
     * first send. Capturing at construction would leave that first turn — the
     * one that opens the upstream cache entry — without the header, and the
     * turn after it with one, which is precisely the instability OpenCode
     * asks clients to avoid. Reading late means the promotion is picked up
     * with no provider rebuild.
     *
     * Written from the chat ViewModel's main-thread flow and read on the
     * request-building coroutine; `@Volatile` publishes that hand-off. Only
     * ever a whole-reference assignment, so no further synchronisation is
     * needed.
     */
    @Volatile
    var sessionId: String? = null

    /**
     * Absolute-path endpoint override. When set (must start with "/"), it
     * replaces the ENTIRE URL path after scheme+host — unlike [imagePathOverride],
     * which is joined after `basePath` and therefore can never escape a base-URL
     * prefix like `/compatible-mode/v1` (proven by iOS device baseline p03).
     * Applies to chat/completions, responses, and images/generations builders.
     * Never applies to Codex OAuth (hardcoded backend). Per-call, never
     * persisted. Mirrors iOS OpenAIProvider.absoluteEndpointOverride.
     */
    var absoluteEndpointOverride: String? = null

    /**
     * [T-android-model-use-passthrough-mode] Build a URL from the provider's
     * scheme+host(+port) ONLY, with [path] replacing the entire URL path.
     * [path] must start with "/" and may carry a query string. Credentials stay
     * bound to the instance's host — callers can never point this at a different
     * host. Returns null if the base URL can't be parsed. Mirrors iOS
     * OpenAIProvider.hostRootURL.
     */
    fun hostRootURL(path: String): String? {
        val base = basePath.toHttpUrlOrNull() ?: return null
        val qIdx = path.indexOf('?')
        val pathPart = if (qIdx >= 0) path.substring(0, qIdx) else path
        val queryPart = if (qIdx >= 0) path.substring(qIdx + 1) else null
        val builder = base.newBuilder()
            .encodedPath(pathPart)
            .fragment(null)
        builder.encodedQuery(queryPart)
        return builder.build().toString()
    }

    /**
     * Resolve the effective URL for a modeled endpoint, honoring the
     * absolute-path override when present. [defaultPath] is joined after
     * [basePath] (which is already normalized to base + /v1). Mirrors iOS
     * OpenAIProvider.endpointURL.
     */
    private fun endpointURL(defaultPath: String): String {
        val abs = absoluteEndpointOverride
        if (abs != null && abs.startsWith("/")) {
            hostRootURL(abs)?.let { return it }
        }
        return "$basePath$defaultPath"
    }

    // MARK: - Azure helpers [T-android-azure-openai]

    /**
     * Set the API-key auth header on a request builder. Azure uses the `api-key`
     * header; every other OpenAI-compatible endpoint uses `Authorization:
     * Bearer`. Centralized so the Azure branch can't accidentally set the wrong
     * one. Mirrors iOS OpenAIProvider.applyKeyAuth.
     */
    private fun Request.Builder.applyKeyAuth(token: String): Request.Builder =
        // [T-empty-key-compat-endpoints] A keyless third-party endpoint
        // (ollama, LM Studio, LiteLLM, private relays) is a supported
        // configuration. Send NO auth header rather than a malformed
        // `Authorization: Bearer ` / empty `api-key:` — strict gateways
        // reject the empty form, an absent header is universally fine.
        if (token.isEmpty()) this
        else if (isAzure) header("api-key", token)
        else header("Authorization", "Bearer $token")

    /**
     * Build the request URL for Azure OpenAI, mirroring the official AzureOpenAI
     * SDK shape (and iOS azureURL, T-ios-azure-openai-deployments):
     *
     *   {azure_endpoint}/openai/deployments/{model.id}/{path}?api-version=…
     *
     * The user pastes the resource endpoint as the custom base — typically the
     * bare `https://x.openai.azure.com`, optionally already including `/openai`,
     * with the `?api-version=…` query on it. We (1) split off the query, (2)
     * strip a trailing `/`, a stray `/v1` (Azure has no /v1), and a trailing
     * `/openai` (re-added), then (3) assemble the deployments path. [path] is
     * e.g. "/chat/completions". Returns null when no Azure base is configured.
     */
    private fun azureUrl(path: String): String? {
        val raw = azureBase?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val qIdx = raw.indexOf('?')
        val query = if (qIdx >= 0) raw.substring(qIdx) else ""
        var p = (if (qIdx >= 0) raw.substring(0, qIdx) else raw).trimEnd('/')
        if (p.endsWith("/v1")) p = p.dropLast(3).trimEnd('/')
        if (p.endsWith("/openai")) p = p.dropLast("/openai".length).trimEnd('/')
        val endpointPath = path.removePrefix("/")
        return "$p/openai/deployments/${model.id}/$endpointPath$query"
    }

    /**
     * Whether this provider uses Chat Completions API (vs Responses API).
     * Responses API is used when the user explicitly flipped the per-instance
     * `useResponsesAPI` switch.
     */
    private val usesChatCompletionsAPI: Boolean get() = !useResponsesAPI

    /**
     * [T-ctx-count-reasoning] Same gate as `echoReasoning` in [buildRequestBody]
     * (Chat Completions only; Mistral / Cerebras reject the field).
     */
    override fun echoesReasoningContent(thinkingLevel: ThinkingLevel): Boolean {
        if (!usesChatCompletionsAPI) return false
        val level = clampThinkingLevel(thinkingLevel)
        val modelAlwaysReasons = model.supportsReasoning == true
        val modelMayReason = model.supportsReasoning ?: true
        return (level.isEnabled || modelAlwaysReasons) && modelMayReason && !(isMistral || isCerebras)
    }

    /**
     * [T-android-max-tokens-default] Output budget when the model declares no
     * maxOutputTokens. Port of iOS OpenAIAgentProvider.defaultMaxTokens:
     * 16K on Chat Completions, 32K on the Responses API (OAuth / Codex, or
     * the per-instance switch). Android used the global 16K for both.
     */
    override val defaultMaxOutputTokens: Int
        get() = defaultMaxOutputTokensFor(usesChatCompletionsAPI)

    /**
     * [T-android-tool-splits-reply-fix] Chat Completions streams ONE
     * monolithic `content` string per assistant response — qwen endpoints
     * flush trailing content chunks AFTER tool_calls deltas (chunking
     * artifact), and those must merge back into the single pre-tool text
     * block instead of becoming a post-tool block (which split sentences
     * mid-word in the chat UI). The Responses API streams genuinely ordered
     * output items, so it keeps chronological reconstruction.
     */
    override val streamTextIsMonolithic: Boolean get() = usesChatCompletionsAPI

    /**
     * [T-codex-gpt-image2-oauth-android] gpt-image-2 is a special image-
     * generation model driven through the Codex OAuth backend's built-in
     * image_generation tool (wire model gpt-5.5, tools=[{type:image_generation}]).
     * Only meaningful on the Codex OAuth path; everything else (the GPT-5.x
     * Codex models and their existing OAuth flow) is untouched by this gate.
     *
     * [T-codex-gpt-image25-android] The 2.5 variants route identically — the
     * only difference is that they name themselves inside the tool object
     * (see [buildCodexImageBody]). Membership lives in
     * [CODEX_IMAGE_MODEL_IDS] so the routing gate and the body builder cannot
     * disagree about which ids are image models: a model listed in the picker
     * but missing from this gate would silently take the ordinary Responses
     * path and fail as an unknown model.
     */
    private suspend fun getToken(): String {
        return apiKey ?: throw LLMError.InvalidApiKey()
    }

    // T-android-openai-codex-timeout: readTimeout defaults to the generation
    // backstop (FirstChunkTimeoutPolicy.GENERATION_TIMEOUT_SEC = 30 min) — the
    // single source of truth for how long a stream may sit silent before it is
    // classified as wedged. Historically this was 180s then 600s "to match
    // iOS", but the Codex Responses OAuth path on gpt-5.5 with a real-world
    // agent body (440KB, 20 messages, 8 tools) routinely sits silent on the
    // SSE stream for 2:50-3:10 between the reasoning
    // `response.output_item.added` event and the burst of text deltas after
    // the reasoning step completes — server-side it's still working, no
    // keep-alive bytes arrive in between, and OkHttp's idle-data-read counter
    // trips. A short cap turned that normal reasoning silence into a hard
    // SocketTimeoutException. Defaulting to the 30min generation backstop
    // leaves room for the longest realistic reasoning bursts; per-call callers
    // that need a shorter budget override readTimeout explicitly. The
    // cancel-race concern T171 hedged against (OkHttp call.cancel() racing a
    // thread inside execute()) is covered by the outer coroutine cancellation
    // chain — Job.cancel propagates down through the agent loop and the socket
    // gets closed via Call.cancel() from the coroutine's invokeOnCancellation,
    // so a stuck OAuth read never lingers past the agent turn.
    //
    // T-android-openai-codex-timeout: also attach an OkHttp EventListener
    // so future timeout reports show WHICH leg of the network path
    // stalled — DNS, proxy connect, TLS handshake, idle-after-headers,
    // or mid-stream silence. Previous OAuth-streaming logs only printed
    // request/response envelopes; when a SocketTimeoutException fired
    // we had no way to tell whether the upstream proxy went away
    // (idle-close after 3min, common with clash/v2ray), TLS renegotiated,
    // or the server itself stopped emitting bytes. Each milestone goes
    // through AppLogger.info at the OkHttpEvents tag with the call's
    // identity hash so concurrent streams can be disambiguated.
    private val baseClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(FirstChunkTimeoutPolicy.GENERATION_TIMEOUT_SEC.toLong(), TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        // [OPT1-h2-ping] HTTP/2 connection-level liveness. Reasoning streams can
        // sit silent for MINUTES at the DATA-frame layer (Codex: 2:50-3:10 with
        // no keep-alive bytes) — but PING frames are answered by the connection
        // itself, independent of stream activity. Without this, a half-open h2
        // tunnel (proxy restart, upstream cut, network flap the pool survived)
        // is only detected by the passive TTFB / first-data watchdogs AFTER a
        // request has been written into it; with it, OkHttp fails the call the
        // moment PING goes unanswered (~2x interval), surfacing a retryable
        // NetworkError instead of a silent multi-minute hang. 30s: 2x the TTFB
        // watchdog, well under the line-idle budget; no effect on healthy
        // long-silence generations (server answers PINGs even while reasoning).
        .pingInterval(30, TimeUnit.SECONDS)
        // [T-android-stale-conn-retry-hang] Shared pool so NetworkMonitor's
        // network-transition eviction reaches THIS client's connections —
        // a per-client pool was never evicted, and a dead h2 tunnel through
        // a local proxy got reused on every retry (silent infinite hang).
        .connectionPool(com.openminis.app.network.NetworkMonitor.sharedLLMConnectionPool)
        // [OPT-restore-doh] Shared DoH resolver when enabled in settings (null =
        // system DNS). Localhost names always bypass DoH.
        .dns(com.openminis.app.network.NetworkMonitor.buildDns())
        .eventListenerFactory { OkHttpNetTraceListener() }
        // [OPT6-request-gzip] Compress large JSON request bodies (agent loops
        // ship 100s of KB of tool output). Route-gated: official OpenAI hosts
        // accept gzip; unknown relays are opted OUT by default (a relay that
        // 400s on Content-Encoding would otherwise poison every big request).
        .addInterceptor(
            GzipRequestInterceptor(
                shouldCompress = { req -> gzipEligibleHost(req.url.host) },
            )
        )
        // [P2-9-brotli] Transparent Brotli response decoding — official
        // endpoints and large registries (models.dev) advertise br; SSE
        // streams are never compressed so streaming is untouched.
        .addInterceptor(okhttp3.brotli.BrotliInterceptor)
        .build()

    /**
     * [OPT6-request-gzip] Route gate for request-body compression. Official /
     * first-party endpoints only — gzip request bodies are RFC-standard but
     * some relay implementations mangle or reject Content-Encoding on input.
     * [FIX-audit-P2-whitelist] Exact known API hosts (no wildcard subdomains:
     * `*.openai.com` would have covered non-API properties too, and a
     * wildcard on any base domain is a policy-inconsistent footgun).
     */
    private fun gzipEligibleHost(host: String): Boolean =
        host.lowercase() in setOf(
            "api.openai.com",
            "api.anthropic.com",
            "api.deepseek.com",
            "dashscope.aliyuncs.com",
            "api.x.ai",
        )

    /** Detect OpenRouter base URL. */
    private val isOpenRouter: Boolean = basePath.contains("openrouter.ai")

    /**
     * [T-kimi-native-tool-id] The request goes to a Kimi model: Moonshot's
     * own endpoint, or a Kimi model id on any OpenAI-compatible host (K2 on
     * OpenRouter, Groq, ...). Read per request: the model can change.
     */
    private val keepsKimiToolIds: Boolean
        get() = basePath.lowercase().contains("moonshot") || model.id.lowercase().contains("kimi")

    /**
     * [OpenMinis#191] OpenRouter does NOT enable Anthropic prompt caching
     * automatically — unlike the OpenAI / Grok / Moonshot / Groq models it
     * hosts, which cache with no opt-in. Claude requests must carry an explicit
     * `cache_control` breakpoint or nothing is cached at all, which is why the
     * reporter measured `cache_read_input_tokens` / `cache_write_tokens` pinned
     * at 0 across every turn and a 3-6x cost overrun.
     *
     * Matched on the `anthropic/` model-id prefix, OpenRouter's namespace for
     * the Claude family (`anthropic/claude-sonnet-4.5`, `anthropic/claude-opus-4.1`,
     * …). Scoped to OpenRouter AND that prefix so every other model on the
     * gateway keeps a byte-identical request body.
     *
     * Note the gate is the HOST-matched [isOpenRouter], never a compat flag:
     * on iOS the equivalent `useOpenRouterCompat` only selects the legacy
     * `max_tokens` / no-`stream_options` body shape and Mistral sets it too, so
     * keying on it would have leaked the field into Mistral requests. Android's
     * [isOpenRouter] is already host-matched, the same way [isDashScope] is.
     *
     * Carries the same caveat as [isMistral]: a relay or vanity domain without
     * `openrouter.ai` in its URL is not recognised, which fails safe — the
     * request simply goes out unchanged, i.e. today's behaviour.
     */
    private val needsOpenRouterAnthropicCacheControl: Boolean
        get() = isOpenRouter && model.id.lowercase().startsWith("anthropic/")

    /** Detect DashScope (Alibaba Qwen) base URL. */
    private val isDashScope: Boolean = basePath.contains("dashscope")

    /**
     * [T-android-mistral-reasoning-422] (GH OpenMinis#87, iOS 29065ca0)
     * Detect Mistral's OpenAI-compatible endpoint.
     *
     * Mistral's AssistantMessage is a CLOSED schema
     * (`additionalProperties: false`; only role/content/tool_calls/prefix), so
     * `reasoning_content` on a prior assistant turn is rejected outright with
     * HTTP 422 `extra_forbidden`. Their native reasoning representation is a
     * different, Mistral-signed mechanism (content ThinkChunks), not this
     * field. Note the REQUEST schema has no additionalProperties:false, which
     * is why only multi-turn history carrying reasoning_content ever 422'd
     * while spec-external top-level params went through fine.
     *
     * Case-insensitive to match iOS (LLMProviderFactory lowercases before the
     * same `contains("mistral.ai")` test) — hosts are case-insensitive, so a
     * user typing `API.Mistral.AI` must still be recognised.
     *
     * Known limits, both inherited from iOS's identical predicate: a relay that
     * proxies Mistral models under its own hostname is not detected (still
     * 422s), and a URL that merely mentions mistral.ai in a query string would
     * over-suppress (harmless — the field is optional for everyone else).
     */
    private val isMistral: Boolean = basePath.lowercase().contains("mistral.ai")

    /**
     * [T-android-cerebras-reasoning-400] Talking to Cerebras' inference API
     * (OpenMinis#361). Mirrors iOS OpenAIProvider.isCerebras.
     *
     * Cerebras validates strictly in two ways that both bite us:
     *  - its assistant message is a CLOSED schema, exactly like Mistral's, so
     *    echoing a captured `reasoning_content` in history answers
     *    `400 … property 'messages.N.assistant.reasoning_content' is unsupported`
     *    — turn 1 succeeds and every turn after it fails;
     *  - it re-hosts Qwen-named models (`qwen-3.8-27b`) that would otherwise
     *    match the `*qwen*` thinking rule and be handed Qwen's native
     *    `enable_thinking`, which Cerebras does not accept. Their documented
     *    control is root `reasoning_effort`.
     *
     * Same known limit as [isMistral]: a relay under its own hostname is not
     * detected, which fails safe — the request goes out as it does today.
     */
    private val isCerebras: Boolean = basePath.lowercase().contains("cerebras.ai")

    /**
     * [OpenMinis#163] Talking to xAI's own API (api.x.ai), as opposed to a relay
     * that merely serves grok-named models. Mirrors iOS OpenAIProvider.isXAI.
     *
     * Scopes the "catalog declares no effort tiers → omit reasoning_effort" skip
     * to first-party xAI. The bundled catalog marks 2090 entries across many
     * vendors with the same empty-tier shape (relay-hosted Claude, GPT-5, Qwen,
     * and grok itself behind poe / fastrouter / anyapi); while omitting the
     * field is arguably more correct for some of those too, none of those routes
     * has been verified, so the skip stays where the 400 was actually observed.
     *
     * URL matching alone is sufficient: ProviderFactory always populates a base
     * for xAI, defaulting to https://api.x.ai/v1 when the user set no override.
     */
    private val isXAI: Boolean = basePath.lowercase().let {
        it.contains("api.x.ai") || it.contains("//x.ai")
    }

    /**
     * [T-unified-reasoning-effort] Whether this endpoint applies OpenAI's
     * `reasoning_effort` (Chat) / `reasoning.effort` (Responses) uniformly to
     * EVERY model it hosts — including third-party families (GLM / Kimi /
     * DeepSeek / MiniMax) that, at their vendor-native endpoint, would instead
     * use a `thinking:{}` object or self-reason with no toggle.
     *
     * Three known such gateways (mirrors iOS OpenAIProvider.usesUnifiedReasoningEffort):
     *   • Volcengine Ark (`ark.` / `volces` in the base URL) — re-exposes
     *     doubao/deepseek/glm/kimi through a single OpenAI-compatible surface
     *     where thinking is controlled ONLY by `reasoning_effort` (min tier
     *     `minimal`); the vendor-native `thinking:{}` shape is not honored.
     *   • Azure OpenAI ([isAzure]) — reasoning is `reasoning_effort` for every
     *     model surfaced through the deployment.
     *   • Venice.ai (`api.venice.ai`) — [OpenMinis#86] resells deepseek / claude /
     *     aion behind one OpenAI-compatible surface. Its ChatCompletionRequest
     *     schema is `additionalProperties: false`, so an unknown root key is
     *     rejected at validation time — BEFORE model dispatch — with
     *     `400 Unrecognized key(s) in object: 'thinking'`. That is why every
     *     model failed and why turning thinking OFF did not help: the
     *     `{"type":"disabled"}` branch still sends the key. Venice natively
     *     accepts root `reasoning_effort`, a superset of the tiers the generic
     *     path emits, so no value mapping is needed.
     *
     * Gated tightly so official direct endpoints (DeepSeek/GLM/Kimi native,
     * which DO want their own thinking shape) are never mis-routed. Caveat (same
     * class as [isMistral]): a relay or vanity domain that does not carry these
     * hosts in its URL is still exposed.
     */
    private val usesUnifiedReasoningEffort: Boolean =
        isAzure || basePath.lowercase().let {
            it.contains("volces") || it.contains("ark.") || it.contains("api.venice.ai")
        }

    /**
     * [T-deepseek-v4-official-only] Whether this instance is the official
     * DeepSeek gateway. Only the official `api.deepseek.com` backend
     * understands the vendor-native `thinking:{}` object
     * (`thinking:{type:enabled,reasoning_effort}`). Third-party OpenAI-compatible
     * relays that re-host `deepseek-v4-*` (e.g. tokenrhythm) reject that
     * vendor-internal field with `UNKNOWN_FIELD: thinking.reasoning_effort` and
     * instead control thinking via the standard top-level `reasoning_effort`.
     * Mirrors how [isOpenRouter]/[usesUnifiedReasoningEffort] already special-case
     * relay surfaces: here the official gateway keeps the native `thinking:{}`
     * object while any other basePath routes through the generic reasoning_effort
     * path. (2026-08-27, tokenrhythm deepseek-v4 thinking-toggle fix.)
     */
    private val isOfficialDeepSeek: Boolean =
        basePath.lowercase().contains("api.deepseek.com")

    /**
     * [T-length-wall-prefill] Whether this OpenAI-compatible endpoint accepts
     * an ASSISTANT message as the final message (prefill continuation of a
     * truncated reply). Official OpenAI + Azure + the known OpenAI-compatible
     * gateways (OpenRouter / DashScope / Volcengine Ark / official DeepSeek)
     * all honor a trailing assistant prefill. STRICT third-party relays that
     * require the last message to be USER (e.g. tokenrhythm-class proxies)
     * reject it with a 400 — those fall back to the reminder + seam-trim path,
     * so the allowlist is deliberately conservative: unknown bases default to
     * NO prefill (behaviour unchanged from before this flag existed).
     */
    override val supportsPrefill: Boolean
        get() = supportsPrefillForOpenAIBase(basePath, isAzure)

    /**
     * [T-thinking-off-explicit] The wire value for "thinking OFF", or null to
     * keep the historical omit-the-field behavior. ALLOWLIST, not blanket
     * (mirrors iOS OpenAIAgentProvider.explicitOffEffort): only vendors whose
     * off tier is DOCUMENTED get an explicit value —
     *   • official OpenAI base (non-Azure) → "none" (documented off tier);
     *   • Volcano Ark (volces/ark bases, seed/doubao families) → "minimal"
     *     (their smallest tier — Ark's non-off default is what motivated this).
     * Everyone else (relays, NIM, xAI, MiMo, …) keeps field omission = the
     * vendor's own default. Azure stays omission too: its off tier is
     * model-dependent ('none' on gpt-5.1+, 'minimal' on original gpt-5,
     * unsupported on o1/o3), so an explicit value risks a 400.
     */
    private fun explicitOffEffort(): String? {
        if (isAzure) return null
        val base = basePath.lowercase()
        if (base.startsWith("https://api.openai.com")) return "none"
        val lid = model.id.lowercase()
        if (base.contains("volces") || base.contains("ark.") ||
            lid.contains("seed-") || lid.contains("doubao")
        ) {
            return "minimal"
        }
        return null
    }

    /**
     * Non-streaming entry point. Some providers (e.g. GPT-5.x via certain
     * gateways, Codex Responses backend) reject `stream=false` outright with
     * `[400] Stream must be set to true`. To keep this method usable across
     * all providers we always issue a streaming request internally and
     * concatenate the deltas back into a single [LLMResponse]. Callers that
     * actually want incremental delivery should use [streamMessage] instead.
     */
    override suspend fun sendMessageClamped(
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart>,
        tools: List<AgentToolDefinition>,
        thinkingLevel: ThinkingLevel,
    ): LLMResponse = withContext(Dispatchers.IO) {
        val textBuf = StringBuilder()
        var stopReason: String? = null
        var usage: LLMUsage? = null
        // [T-codex-gpt-image2-oauth-android] Collect model-generated media
        // (gpt-image-2 images) so non-streaming callers — notably
        // minis-model-use (ModelUseOffloadHandler) — get them on
        // LLMResponse.mediaAttachments and can write the image to --output.
        val media = mutableListOf<LLMMediaAttachment>()
        streamMessage(
            messages = messages,
            systemPrompt = systemPrompt,
            maxTokens = maxTokens,
            temperature = temperature,
            imageParts = imageParts,
            tools = tools,
            thinkingLevel = thinkingLevel,
        ).collect { chunk ->
            when (chunk) {
                is LLMStreamChunk.Text -> textBuf.append(chunk.text)
                is LLMStreamChunk.Usage -> usage = chunk.usage
                is LLMStreamChunk.Finished -> stopReason = chunk.stopReason
                is LLMStreamChunk.MediaAttachment -> media.add(chunk.attachment)
                else -> Unit
            }
        }
        LLMResponse(textBuf.toString(), stopReason, usage, media)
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

    private fun rawStreamMessage(
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart>,
        tools: List<AgentToolDefinition>,
        thinkingLevel: ThinkingLevel,
    ): Flow<LLMStreamChunk> = callbackFlow {
        val body = if (usesChatCompletionsAPI) {
            buildRequestBody(messages, systemPrompt, maxTokens, stream = true, temperature = temperature, imageParts = imageParts, tools = tools, thinkingLevel = thinkingLevel)
        } else {
            buildResponsesAPIBody(messages, systemPrompt, maxTokens, stream = true, imageParts = imageParts, tools = tools, thinkingLevel = thinkingLevel)
        }
        // [T-speed-tier] What this request asked for, to compare with the tier
        // response.completed echoes back.
        val requestedServiceTier = body.optString("service_tier", "").takeIf { it.isNotEmpty() }
        // T302: serialize the request body exactly once. Pre-T302 we called
        // body.toString() three times per request (debug log + OAuth byte
        // build + non-OAuth RequestBody), each materialising a fresh 30+ MB
        // string for long agent loops with heavy tool outputs. Stacked, that
        // pushed memory-tight devices (HONOR PTP-AN00) past the OOM line.
        // [T-android-mem-probe-trust] Bracket the serialisation itself. The
        // 2026-08-15 field log recorded `bodyLen=2342987` on the request before
        // a process death but nothing about its memory cost, so "did building
        // this body kill us?" could not be answered from the log. We measure
        // around the call and report the realised length, so an OOM thrown here
        // now arrives with an attributed stack instead of anonymously.
        val memBefore = com.openminis.app.diagnostics.MemorySnapshot.capture()
        val serStartNs = System.nanoTime()
        val bodyStr = try {
            body.toString()
        } catch (t: Throwable) {
            com.openminis.app.diagnostics.LargeAllocProbe.report(
                "openai.body.toString", -1, "model=${model.id} messages=${messages.size}",
                memBefore, serStartNs, failure = t,
            )
            throw t
        }
        if (bodyStr.length >= com.openminis.app.diagnostics.LargeAllocProbe.NOTABLE_BYTES) {
            com.openminis.app.diagnostics.LargeAllocProbe.report(
                "openai.body.toString", bodyStr.length.toLong(),
                "model=${model.id} messages=${messages.size}",
                memBefore, serStartNs, failure = null,
            )
        }
        // [T-codex-routing-hint] Derived from the FINAL body, so the header can
        // never disagree with the model / tier actually sent.
        // [T-android-codex-prompt-cache-headers] The cache key is read back
        // from the same final body, so the conversation headers can never
        // disagree with `prompt_cache_key`.
        val request = buildRequest(
            bodyStr,
            codexRoutingHint(body.optString("model"), body.optString("service_tier")),
            promptCacheKey = body.optString("prompt_cache_key"),
        )
        val headerMap = mutableMapOf<String, String>()
        for (name in request.headers.names()) {
            headerMap[name] = request.headers[name] ?: ""
        }
        val startTime = System.currentTimeMillis()

        // T321: request-side diagnostic log. Header *keys* + Authorization
        // presence (no token values), and a body summary (counts only — never
        // the message text/images/tool-result bytes).
        run {
            val authPresent = request.headers["Authorization"] != null
            val msgsLen = body.optJSONArray("messages")?.length()
                ?: body.optJSONArray("input")?.length() ?: 0
            val toolsLen = body.optJSONArray("tools")?.length() ?: 0
            val temp = if (body.has("temperature")) body.optDouble("temperature") else null
            val maxTok = body.optInt("max_completion_tokens", body.optInt("max_tokens", -1))
            val hasSystem = body.has("instructions") ||
                (body.optJSONArray("messages")?.let { arr ->
                    var found = false
                    for (i in 0 until arr.length()) {
                        if (arr.optJSONObject(i)?.optString("role") == "system") { found = true; break }
                    }
                    found
                } ?: false)
            com.openminis.app.logging.AppLogger.info(
                "OpenAIProvider",
                "[T321] → REQ url=${request.url} model=${model.id} stream=${body.optBoolean("stream", false)} " +
                    "headerKeys=${request.headers.names()} authPresent=$authPresent " +
                    "messages=$msgsLen tools=$toolsLen temp=$temp maxTokens=$maxTok hasSystem=$hasSystem " +
                    "useResponsesAPI=${!usesChatCompletionsAPI} bodyLen=${bodyStr.length}"
            )
        }

        // [generation-read-timeout] The OkHttp readTimeout is the idle-read
        // budget for the whole SSE body. A long generation — thinking or not —
        // can sit silent for minutes between rows (Codex Responses is silent
        // 2:50–3:10 with NO keep-alive bytes; long deliverables and big-context
        // late turns do the same). 2026-08-26
        // (fix/long-generation-timeouts): widen the idle-read budget to the
        // generous generation ceiling for EVERY generation stream so the socket
        // never pre-empts a healthy slow generation; a genuinely wedged upstream
        // is owned by the TTFB / first-data watchdogs, not the socket.
        val call = client.newBuilder()
            .readTimeout(FirstChunkTimeoutPolicy.GENERATION_TIMEOUT_SEC.toLong(), TimeUnit.SECONDS)
            .build()
            .newCall(request)
        // [T-android-stale-conn-retry-hang] Time-to-first-byte watchdog. A
        // request written into a dead pooled h2 tunnel (local proxy socket
        // survives a network flap) produces NO further events — no headers,
        // no failure — until the 600s read timeout, so the UI showed
        // "thinking" forever.
        //
        // [T-android-ttfb-upload-split / #188] The window is split in two so
        // slow-but-healthy uploads aren't mistaken for a dead connection:
        //   1. UPLOAD phase (call start → requestBodyEnd): bounded loosely by
        //      STREAM_UPLOAD_CAP_MS. writeTimeout(30s) already catches a fully
        //      stalled socket; this only catches slow-trickle-forever.
        //   2. TTFB phase (requestBodyEnd → response headers): the tight
        //      STREAM_TTFB_TIMEOUT_MS budget, measured FROM upload completion.
        // On timeout we cancel the call AND evict just this connection so the
        // auto-retry gets a fresh one (a sibling session's connection is never
        // touched — no evictAll). Once headers arrive the watchdog stops and a
        // flowing SSE stream has NO total-duration limit, as before.
        val ttfbTimedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        val headersArrived = java.util.concurrent.atomic.AtomicBoolean(false)
        val callStartNanos = System.nanoTime()
        val ttfbWatchdog = launch {
            val pollMs = 250L
            var timedOutPhase: String? = null
            while (!headersArrived.get()) {
                val uploadDoneAt = watchState.uploadDoneAtNanos.get()
                val nowNanos = System.nanoTime()
                if (uploadDoneAt == 0L) {
                    // Still uploading (or connecting) — loose upload-phase cap.
                    val elapsedMs = (nowNanos - callStartNanos) / 1_000_000L
                    if (elapsedMs >= STREAM_UPLOAD_CAP_MS) { timedOutPhase = "upload"; break }
                } else {
                    // Upload finished — tight TTFB budget measured from that point.
                    val sinceUploadMs = (nowNanos - uploadDoneAt) / 1_000_000L
                    if (sinceUploadMs >= ttfbBudgetMs) { timedOutPhase = "ttfb"; break }
                }
                delay(pollMs)
            }
            if (timedOutPhase != null && !headersArrived.get()) {
                ttfbTimedOut.set(true)
                val budgetS = if (timedOutPhase == "ttfb") ttfbBudgetMs / 1000 else STREAM_UPLOAD_CAP_MS / 1000
                com.openminis.app.logging.AppLogger.warning(
                    "OpenAIProvider",
                    "[T-android-ttfb-upload-split] no response headers ($timedOutPhase phase, ${budgetS}s) — cancelling call + evicting connection (stale pooled connection?)",
                )
                call.cancel()
                // Targeted eviction: close ONLY this call's physical connection so
                // the retry can't reuse it. Never evictAll — concurrent sessions
                // may hold healthy connections in the shared pool.
                try {
                    watchState.connection.get()?.socket()?.close()
                } catch (_: Throwable) {
                    // Best-effort; call.cancel() already unblocks execute().
                }
            }
        }
        val response = try {
            call.execute()
        } catch (e: IOException) {
            if (ttfbTimedOut.get()) {
                throw LLMError.TransientError(
                    "no response from server (${ttfbBudgetMs / 1000}s TTFB) — check network/proxy",
                )
            }
            throw e
        } finally {
            headersArrived.set(true)
            ttfbWatchdog.cancel()
        }
        // [T-quota-codex-subscription] Codex replies, errors included.
        if (isOAuth && !forceChatCompletions) {
            com.openminis.app.quota.QuotaObservationSink.recordCodexResponse(quotaInstanceId, response.headers)
        }
        // T321: response-side diagnostic log (status + select header values).
        run {
            val rh = response.headers
            val ct = rh["content-type"] ?: ""
            val rid = rh["x-request-id"] ?: rh["openai-request-id"] ?: ""
            val openAiHdrs = rh.names().filter { it.lowercase().startsWith("openai-") }
            com.openminis.app.logging.AppLogger.info(
                "OpenAIProvider",
                "[T321] ← RSP status=${response.code} content-type=$ct x-request-id=$rid " +
                    "headerKeys=${rh.names()} openAiHeaders=${openAiHdrs.associateWith { rh[it] ?: "" }}"
            )
        }
        if (!response.isSuccessful) {
            val errorBody = response.body?.string() ?: ""
            // T321: full error body — debug-only, but kept unconditional here
            // since non-2xx is rare and the body is critical for diagnosis.
            com.openminis.app.logging.AppLogger.error(
                "OpenAIProvider",
                "[T321] ← HTTP ${response.code} error body: $errorBody"
            )
            response.close()
            // T302: skip the LLMRequestLog write entirely on release builds —
            // not just to avoid the (already-truncated) retention cost, but to
            // dodge constructing the Entry / headerMap copies that go with it.
            if (com.openminis.app.BuildConfig.DEBUG) {
                com.openminis.app.debug.LLMRequestLog.add(
                    com.openminis.app.debug.LLMRequestLog.Entry(
                        provider = "openai",
                        requestURL = request.url.toString(),
                        requestHeaders = headerMap,
                        requestBody = bodyStr,
                        durationMs = System.currentTimeMillis() - startTime,
                        responseStatusCode = response.code,
                        responseBody = errorBody.take(2000),
                    )
                )
            }
            throw mapHttpError(
                response.code,
                errorBody,
                parseRetryAfterMs(response.headers["Retry-After"], System.currentTimeMillis()),
            )
        }
        if (com.openminis.app.BuildConfig.DEBUG) {
            com.openminis.app.debug.LLMRequestLog.add(
                com.openminis.app.debug.LLMRequestLog.Entry(
                    provider = "openai",
                    requestURL = request.url.toString(),
                    requestHeaders = headerMap,
                    requestBody = bodyStr,
                    durationMs = System.currentTimeMillis() - startTime,
                    responseStatusCode = response.code,
                )
            )
        }

        val reader = BufferedReader(InputStreamReader(response.body!!.byteStream()))

        // Chat Completions: tool calls are streamed as deltas keyed by index.
        data class ToolCallAccumulator(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder(), var started: Boolean = false)
        val toolCallAccumulators = mutableMapOf<Int, ToolCallAccumulator>()
        // Responses API: function_call items are keyed by their item_id (fc_…). We store
        // the call_id separately because the agent loop needs the call_id to correlate
        // tool results, but the next request must echo back the item_id verbatim — so we
        // emit a combined "callId|fcId" identifier that splitResponsesAPIIds() unpacks.
        data class ResponsesToolCallAccumulator(var callId: String = "", var name: String = "", val args: StringBuilder = StringBuilder(), var started: Boolean = false)
        val responsesToolCalls = mutableMapOf<String, ResponsesToolCallAccumulator>()
        // One-shot info log the first time the Responses API streams a reasoning
        // delta — useful for confirming the Thinking pipeline is wired up when
        // diagnosing "I set thinking high but see nothing" reports.
        var sawReasoningDelta = false
        // Accumulates the opaque reasoning_content blob across SSE deltas so we
        // can echo the exact server-emitted value back on the next turn. Tracked
        // separately from ThinkingDelta concatenation because DeepSeek V4 emits
        // `reasoning_content: ""` legitimately (non-thinking turns) and the
        // empty string must round-trip — fabricating placeholder text causes
        // the model to in-context-learn it (see T249 / T257 history).
        val reasoningAccum = StringBuilder()
        var sawReasoningField = false
        val hasThinkTags = true  // safe: extractThinkTags is a no-op when no tags are present
        // [T-thinking-fold-leak] Per-STREAM think-tag state. Created here,
        // inside rawStreamMessage, so a cancelled/errored/reused provider can
        // never bleed a half-open tag into the next stream. Cleared on every
        // exit path (see catch / channel.close / awaitClose below).
        val thinkState = ThinkTagState()

        // T321: turn-level SSE counters for empty-response triage.
        var sseEventCount = 0
        var contentLen = 0
        // [T-android-incomplete-keep-partial] True once a text delta carried at
        // least one non-whitespace character. See the response.incomplete handler.
        var sawNonBlankText = false
        var reasoningLen = 0
        // [T-android-openrouter-reasoning-details] Opaque `reasoning.encrypted`
        // items seen: they carry no text, so reasoningLen alone would read 0.
        var encryptedReasoningChunks = 0
        var toolCallEventCount = 0
        var sawFinishReason = false
        var sawUsageBlock = false
        var lastUsageJson: JSONObject? = null
        // [RC2-truncated-detection] True once the stream sent its terminal
        // Finished (the [DONE] branch). If the loop exits by EOF (connection
        // drop / server cut) before [DONE], this stays false and we emit a
        // truncated Finished below so ChatViewModel's turnTruncated retry
        // path owns the partial reply instead of silently saving it.
        var finishedSent = false

        try {
            send(LLMStreamChunk.Started)
            // [first-data-row-watchdog] Arms after HTTP Started. A response
            // whose HEADERS arrived (so the TTFB watchdog already disarmed)
            // but whose first `data:` event never does leaves the synchronous
            // reader.readLine() blocking until OkHttp's 600s readTimeout.
            // That hangs the :modelservice worker far past the client's death
            // grace, misclassifying the live-but-wedged worker as DEAD and
            // forcing a pointless retry loop (2026-08-23 agent-loop rounds).
            // Cancel the call once the first SSE payload row proves the stream
            // is alive; a stalled first row cancels the call, interrupting
            // readLine (IOException→retryable error) instead of hanging.
            val firstDataArrived = java.util.concurrent.atomic.AtomicBoolean(false)
            val firstDataWatchdog = launch {
                // [generation-first-data] A generation may not emit a `data:`
                // row for minutes — not only when reasoning: long deliverables
                // and big-context late-turn calls do so too, and provider silence
                // is not a reliable dead-signal (2026-08-26,
                // fix/long-generation-timeouts). The watchdog only races the
                // first payload row to detect a wedged (headers-ok-but-no-body)
                // stream, so use the same generous generation backstop as the
                // outer first-chunk guard for EVERY stream instead of
                // force-cancelling a healthy slow generation at 45s. A genuinely
                // hung upstream still surfaces at this 30-min ceiling, which
                // bounds the worst case without false-killing long work.
                val firstDataBudgetMs = STREAM_FIRST_DATA_TIMEOUT_MS
                delay(firstDataBudgetMs)
                if (!firstDataArrived.get()) {
                    com.openminis.app.logging.AppLogger.warning(
                        "OpenAIProvider",
                        "[first-data-row] no SSE data row after ${firstDataBudgetMs / 1000}s (headers ok) — cancelling call",
                    )
                    call.cancel()
                }
            }
            var line: String?

            // Branch streaming parser based on API format
            val isResponsesAPI = !usesChatCompletionsAPI

            while (reader.readLine().also { line = it } != null) {
                val l = line ?: continue
                if (l.startsWith("data:")) {
                    // First SSE payload row proves the stream is live — disarm
                    // the first-data watchdog before we parse the row.
                    firstDataArrived.set(true)
                    firstDataWatchdog.cancel()
                }
                // Tolerate `data:` with or without the optional space — the
                // HTML5 SSE spec only treats one leading space as ignorable,
                // and some OpenAI-compatible servers (e.g. China Telecom's
                // eaichat.ctyun.cn deepseek-v4-oc endpoint) emit `data:{...}`
                // with no space. Strict `data: ` matching dropped every
                // chunk on those providers, surfacing as empty-stream errors.
                if (!l.startsWith("data:")) continue
                val payload = l.removePrefix("data:").let {
                    if (it.startsWith(" ")) it.removePrefix(" ") else it
                }
                if (payload == "[DONE]") {
                    // Flush any remaining buffered content from think tag extraction
                    if (hasThinkTags) {
                        flushThinkTags(thinkState)?.let { remaining ->
                            if (thinkState.insideTag) {
                                send(LLMStreamChunk.ThinkingDelta(remaining))
                            } else {
                                send(LLMStreamChunk.Text(remaining))
                            }
                        }
                        if (fin.visible.isNotEmpty()) send(LLMStreamChunk.Text(fin.visible))
                    }
                    // [T-android-think-prefix-stream] Persist reasoning captured
                    // EITHER from the `reasoning_content` field or from a
                    // `<think>` prefix. Gating solely on sawReasoningField would
                    // stream think-tag reasoning live and then drop it — the
                    // thinking bubble would vanish on session reload.
                    if (sawReasoningField || reasoningAccum.isNotEmpty()) {
                        send(LLMStreamChunk.ReasoningContent(reasoningAccum.toString()))
                    }
                    send(LLMStreamChunk.Finished(finishReason, truncated = !sawFinishReason))
                    finishedSent = true
                    break
                }

                val event = try { JSONObject(payload) } catch (e: Exception) {
                    com.openminis.app.logging.AppLogger.warning(
                        "OpenAIProvider",
                        "[T321] SSE JSON parse failed: ${e.message} payload=${payload.take(300)}"
                    )
                    continue
                }
                if (com.openminis.app.BuildConfig.DEBUG) {
                    android.util.Log.d("ToolChain[Provider]", "RAW SSE: $payload")
                }
                sseEventCount++

                // T321: per-event delta-field summary. Only counts/lengths,
                // never the actual delta text — keeps log volume bounded.
                run {
                    val ev = event
                    val delta = ev.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                    val type = ev.optString("type", "")
                    if (delta != null) {
                        val cLen = delta.optString("content", "").length
                        val rcLen = delta.optString("reasoning_content", "").length
                        val rLen = delta.optString("reasoning", "").length
                            .coerceAtLeast(delta.optString("reasoning_text", "").length)
                        val tcLen = delta.optJSONArray("tool_calls")?.length() ?: 0
                        val role = delta.optString("role", "")
                        if (cLen + rcLen + rLen + tcLen > 0 || delta.has("role")) {
                            // [T-android-log-hotpath] Per SSE event: built only
                            // when someone can read it (debug build / Verbose).
                            com.openminis.app.logging.AppLogger.trace("OpenAIProvider") {
                                "[T321] SSE delta: contentLen=$cLen rcLen=$rcLen rLen=$rLen toolCalls=$tcLen role='$role'"
                            }
                        }
                        contentLen += cLen
                        reasoningLen += rcLen + rLen
                        if (tcLen > 0) toolCallEventCount += tcLen
                    } else if (type.isNotEmpty()) {
                        // Responses API event-typed diagnostics
                        val dLen = ev.optString("delta", "").length
                        if (type.contains("delta") || type == "response.completed" || type == "response.output_item.added" || type == "response.output_item.done") {
                            com.openminis.app.logging.AppLogger.trace("OpenAIProvider") {
                                "[T321] SSE responses type=$type deltaLen=$dLen"
                            }
                        }
                        if (type == "response.output_text.delta") {
                            contentLen += dLen
                            // [T-android-incomplete-keep-partial] contentLen alone
                            // can't distinguish " " from real text, and the
                            // response.incomplete handler needs that difference to
                            // decide between keeping a truncated answer and failing
                            // the turn. Track it here, where the delta text is in
                            // hand, rather than buffering the whole response.
                            if (!sawNonBlankText && ev.optString("delta", "").isNotBlank()) {
                                sawNonBlankText = true
                            }
                        }
                        if (type.startsWith("response.reasoning_")) reasoningLen += dLen
                    }
                }

                if (isResponsesAPI) {
                    // Responses API SSE parsing
                    val type = event.optString("type", "")
                    when {
                        // Reasoning text deltas — both event variants the API emits.
                        // For Codex OAuth the actual content is encrypted (echoed via
                        // include=reasoning.encrypted_content), so the .delta value
                        // is typically empty; for non-Codex Responses (forceResponsesAPI
                        // or custom base) it streams plaintext we can render.
                        // Mirrors iOS OpenAIAgentProvider.swift:374-382.
                        type == "response.reasoning_text.delta" ||
                            type == "response.reasoning_summary_text.delta" -> {
                            val delta = event.optString("delta", "")
                            if (delta.isNotEmpty()) {
                                if (!sawReasoningDelta) {
                                    com.openminis.app.logging.AppLogger.info(
                                        "OpenAIProvider",
                                        "Responses API: first reasoning delta arrived (type=$type) — streaming Thinking content"
                                    )
                                    sawReasoningDelta = true
                                }
                                send(LLMStreamChunk.ThinkingDelta(delta))
                            }
                        }
                        type == "response.output_text.delta" -> {
                            val delta = event.optString("delta", "")
                            if (delta.isNotEmpty()) send(LLMStreamChunk.Text(delta))
                        }
                        // function_call item announced — capture call_id + name, start accumulator.
                        type == "response.output_item.added" -> {
                            val item = event.optJSONObject("item") ?: continue
                            val itemType = item.optString("type", "")
                            if (itemType == "function_call") {
                                val itemId = item.optString("id", "")
                                val callId = item.optString("call_id", "")
                                val name = item.optString("name", "")
                                if (itemId.isNotEmpty() && callId.isNotEmpty() && name.isNotEmpty()) {
                                    responsesToolCalls[itemId] = ResponsesToolCallAccumulator(callId = callId, name = name)
                                    val combined = combineResponsesAPIIds(callId, itemId)
                                    android.util.Log.d("ToolChain[Provider]", "→ ToolUseStart (Responses) id=$combined name=$name")
                                    send(LLMStreamChunk.ToolUseStart(combined, name))
                                    responsesToolCalls[itemId]?.started = true
                                }
                            }
                        }
                        type == "response.function_call_arguments.delta" -> {
                            val itemId = event.optString("item_id", "")
                            val delta = event.optString("delta", "")
                            val acc = responsesToolCalls[itemId]
                            if (acc != null && delta.isNotEmpty()) {
                                acc.args.append(delta)
                                val combined = combineResponsesAPIIds(acc.callId, itemId)
                                send(LLMStreamChunk.ToolInputDelta(combined, acc.args.toString()))
                            } else if (acc == null) {
                                // Pre-T107 this branch silently dropped the entire tool call
                                // because no accumulator was set up — leaving the model with
                                // no real tool channel and provoking <tool_call>{...} text
                                // hallucinations. Keep a warn so any future regression here
                                // surfaces in the daily log instead of a silent failure.
                                com.openminis.app.logging.AppLogger.warning(
                                    "OpenAIProvider",
                                    "Responses API: function_call_arguments.delta for unknown item_id=$itemId — dropping"
                                )
                            }
                        }
                        // The accumulator is finalized at response.output_item.done, when the
                        // arguments stream has flushed. The completed item carries `arguments`
                        // as a JSON string — we prefer that authoritative value over our own
                        // streamed buffer in case the API ever emits a corrected payload.
                        type == "response.output_item.done" -> {
                            val item = event.optJSONObject("item") ?: continue
                            val itemType = item.optString("type", "")
                            if (itemType == "function_call") {
                                val itemId = item.optString("id", "")
                                val acc = responsesToolCalls.remove(itemId) ?: continue
                                val argsStr = item.optString("arguments", acc.args.toString())
                                val args = try { JSONObject(argsStr) } catch (_: Exception) { JSONObject() }
                                val combined = combineResponsesAPIIds(acc.callId, itemId)
                                android.util.Log.d("ToolChain[Provider]", "→ ToolCallComplete (Responses) id=$combined name=${acc.name} args=${args.toString().take(300)}")
                                send(LLMStreamChunk.ToolCallComplete(combined, acc.name, args))
                            }
                        }
                        type == "response.failed" -> {
                            // [T-responses-terminal-events] Explicit terminal
                            // handling instead of the generic fallthrough: pull
                            // the structured error off the response object so
                            // the thrown LLMError carries the real reason (and
                            // so retry/fallback classification can act on it).
                            // Official shape: response.status == "failed",
                            // response.error = {code, message}. Mirrors iOS 637cd890.
                            //
                            // [T-provider-verbatim-errors] The provider's
                            // `message` is thrown VERBATIM — no "[code] "
                            // prefix. The code is neither part of the
                            // provider's sentence nor needed for
                            // classification (the transient family is decided
                            // by the same `code` comparison right here), so
                            // prefixing it only put app-authored noise in
                            // front of the text the user has to read.
                            val resp = event.optJSONObject("response")
                            val err = resp?.optJSONObject("error")
                            val code = err?.optString("code")?.takeIf { it.isNotEmpty() } ?: "unknown"
                            val message = err?.optString("message")?.takeIf { it.isNotEmpty() }
                                ?: "response.failed with no error detail"
                            com.openminis.app.logging.AppLogger.error(
                                "OpenAIProvider",
                                "Responses API response.failed — code=$code message=$message"
                            )
                            if (code == "server_error" || code == "rate_limit_exceeded") {
                                // Transient family: retry on the same model
                                // rather than falling back through the group.
                                throw LLMError.TransientError(message)
                            }
                            throw LLMError.ProviderError(message)
                        }
                        type == "response.incomplete" -> {
                            // [T-responses-terminal-events] The server ended the
                            // response early; incomplete_details.reason is
                            // "max_output_tokens" or "content_filter".
                            val reason = event.optJSONObject("response")
                                ?.optJSONObject("incomplete_details")
                                ?.optString("reason")?.takeIf { it.isNotEmpty() }
                                ?: "unknown"

                            // [T-android-model-refusal] The safety system blocked
                            // the response. A DECLINE, not a truncation and not a
                            // transport error: finish with content_filter (with or
                            // without partial text) so the agent loop surfaces
                            // "the model declined" on the reply instead of a
                            // truncated-reply mark or a generic incomplete error.
                            // iOS OpenAIAgentProvider maps incomplete +
                            // content_filter to .refusal the same way.
                            if (reason == com.openminis.app.provider.StopReasons.CONTENT_FILTER) {
                                com.openminis.app.logging.AppLogger.warning(
                                    "OpenAIProvider",
                                    "[OpenAIStream] response.incomplete reason=content_filter — " +
                                        "OpenAI safety system blocked this response (contentLen=$contentLen)"
                                )
                                finishReason = com.openminis.app.provider.StopReasons.CONTENT_FILTER
                                sawFinishReason = true
                                break
                            }

                            // [T-android-incomplete-keep-partial] Only fail the
                            // turn when there is genuinely nothing to show.
                            //
                            // The old code threw unconditionally, and the comment
                            // above it ("Partial output has already been streamed
                            // — surface WHY") described an intent the code did not
                            // implement: throwing here discards the streamed text,
                            // so a truncated-but-useful answer was reported to the
                            // user as a hard failure with nothing rendered.
                            //
                            // Reported against a Responses-format relay proxying
                            // Claude: the model spent its whole budget in the
                            // reasoning phase and emitted one space of visible
                            // text, then `response.incomplete
                            // reason=max_output_tokens` with
                            // `usage.output_tokens=0`. Raising the setting could
                            // not help (the budget went to reasoning, and the
                            // relay reports output_tokens=0 regardless), so every
                            // retry failed the same way and the turn was lost.
                            //
                            // Truncation is a normal terminal condition, not an
                            // error: Chat Completions already models it as
                            // `finish_reason=length` and ends the stream
                            // normally. Treating the Responses spelling the same
                            // way keeps the two API flavours consistent and lets
                            // the agent loop persist what did arrive.
                            //
                            // `contentLen` counts text deltas actually forwarded
                            // downstream, so it is the honest test for "does the
                            // user have something to read". Whitespace-only output
                            // (the reported case) counts as nothing, since a bubble
                            // containing one space is indistinguishable from a bug.
                            val hasUsableOutput = sawNonBlankText
                            if (hasUsableOutput) {
                                com.openminis.app.logging.AppLogger.warning(
                                    "OpenAIProvider",
                                    "Responses API response.incomplete — reason=$reason; " +
                                        "keeping ${contentLen}ch of partial output (finish_reason=length)"
                                )
                                // Same terminal shape Chat Completions uses for a
                                // budget-truncated answer, so downstream code needs
                                // no new branch: the loop stops, the text persists,
                                // and the UI can mark it truncated.
                                finishReason = "length"
                                sawFinishReason = true
                                break
                            }

                            com.openminis.app.logging.AppLogger.error(
                                "OpenAIProvider",
                                "Responses API response.incomplete — reason=$reason (no usable output)"
                            )
                            throw LLMError.ProviderError(
                                "Response ended incomplete (reason: $reason)" +
                                    if (reason == "max_output_tokens") {
                                        // The old text told the user to raise Max
                                        // Output Tokens. When reasoning consumed
                                        // the budget that advice is actively
                                        // misleading — this user tried 128k, 32k
                                        // and 16k, all identical — so name the
                                        // real lever too.
                                        " — the model used its entire output budget before producing a reply" +
                                            " (often the thinking phase on a reasoning model). Try turning off or" +
                                            " lowering Deep Thinking, shortening the request, or raising the model's" +
                                            " Max Output Tokens."
                                    } else ""
                            )
                        }
                        type == "response.completed" -> {
                            val resp = event.optJSONObject("response")
                            val status = resp?.optString("status", "")
                            // When the model emitted tool calls the API returns status=completed
                            // with no stop_reason; surface "tool_use" so the agent loop knows to
                            // dispatch the calls instead of treating the turn as final.
                            val sawToolCalls = responsesToolCalls.isNotEmpty() ||
                                (resp?.optJSONArray("output")?.let { out ->
                                    var found = false
                                    for (i in 0 until out.length()) {
                                        if (out.optJSONObject(i)?.optString("type") == "function_call") { found = true; break }
                                    }
                                    found
                                } ?: false)
                            finishReason = when {
                                sawToolCalls -> "tool_use"
                                status == "completed" -> "stop"
                                else -> status
                            }
                            if (!sawFinishReason) {
                                sawFinishReason = true
                                // [T-codex-fast-mode] The response object inside
                                // response.completed echoes a service_tier.
                                // [T-ultrafast-no-false-downgrade] Logged only, never
                                // read as proof either way: on ChatGPT auth the
                                // server routes the tier itself and may echo
                                // "default" while a faster tier was honoured
                                // (openai/codex issue #14204; CLIProxyAPI #6090).
                                val echoedTier = resp?.optString("service_tier", "")?.takeIf { it.isNotEmpty() }
                                val serviceTier = echoedTier ?: "n/a"
                                com.openminis.app.logging.AppLogger.info(
                                    "OpenAIProvider",
                                    "[T321] Responses finish_reason=$finishReason status=$status service_tier=$serviceTier requested_tier=${requestedServiceTier ?: "none"} contentLen=$contentLen reasoningLen=$reasoningLen toolCallAccumulators=${responsesToolCalls.size}"
                                )
                                if (requestedServiceTier != null && echoedTier != requestedServiceTier) {
                                    com.openminis.app.logging.AppLogger.info(
                                        "OpenAIProvider",
                                        "[SpeedTier] requested service_tier=$requestedServiceTier, server echoed service_tier=${echoedTier ?: "n/a"} (not verifiable for ChatGPT auth) model=${model.id}",
                                    )
                                }
                            }
                            resp?.optJSONObject("usage")?.let { usage ->
                                sawUsageBlock = true
                                lastUsageJson = usage
                                send(LLMStreamChunk.Usage(parseResponsesAPIUsage(usage)))
                            }
                        }
                        type == "response.output_text.done" -> {
                            // Text output complete, no action needed
                        }
                    }
                } else {
                    // Chat Completions API SSE parsing
                    // [T-provider-verbatim-errors] An inline SSE error carries its own
                    // message; mapHttpError forwards it verbatim. The status it is
                    // classified with is the nested `code` of a stream that opened with
                    // HTTP 200 — that is the only status present in this shape, and it is
                    // what the relay uses to say WHY it aborted (429 / 503 inside an
                    // accepted SSE stream).
                    val inlineError = event.optJSONObject("error")
                    if (inlineError != null) {
                        val code = inlineError.optInt("code", 0)
                        throw mapHttpError(code, event.toString())
                    }
                    val choices = event.optJSONArray("choices")
                    if (choices != null && choices.length() > 0) {
                        val choice = choices.getJSONObject(0)
                        val delta = choice.optJSONObject("delta")

                        // Reasoning / thinking content (DeepSeek, Kimi, etc.)
                        delta?.let { d ->
                            // Track presence of either field — even an empty string
                            // counts so we can round-trip DeepSeek V4's `reasoning_content: ""`.
                            val hasRcKey = d.has("reasoning_content")
                            val hasReasoningKey = d.has("reasoning")
                            // [T-android-copilot-reasoning-text] GitHub Copilot
                            // streams reasoning as `delta.reasoning_text`, a
                            // third spelling this parser did not know. Captured
                            // stream, claude-sonnet-5 via api.githubcopilot.com:
                            //
                            //   "delta":{"content":null,"role":"assistant",
                            //            "reasoning_text":" this is a standard mod"}
                            //
                            // 274 such deltas arrived and every one was dropped —
                            // `reasoningLen=0` at stream end — so Deep Thinking
                            // was on, the model really did reason, and the user
                            // saw no thinking text. The name already existed in
                            // this file for the Responses API
                            // (`response.reasoning_text.delta`); only the
                            // chat-completions branch had never seen it.
                            val hasReasoningTextKey = d.has("reasoning_text")
                            if (hasRcKey || hasReasoningKey || hasReasoningTextKey) {
                                sawReasoningField = true
                            }
                            val rc = d.safeOptString("reasoning_content", "")
                                .ifEmpty { d.safeOptString("reasoning", "") }
                                .ifEmpty { d.safeOptString("reasoning_text", "") }
                            if (rc.isNotEmpty()) {
                                reasoningAccum.append(rc)
                                if (!sawReasoningDelta) {
                                    sawReasoningDelta = true
                                    com.openminis.app.logging.AppLogger.info(
                                        "OpenAIProvider",
                                        "Chat Completions: first reasoning_content delta arrived on ${model.id} — streaming Thinking content"
                                    )
                                }
                                send(LLMStreamChunk.ThinkingDelta(rc))
                            }
                            // [T-android-openrouter-reasoning-details] OpenRouter's
                            // structured `reasoning_details` array, which some
                            // models send INSTEAD of the string fields above.
                            // Skipped when this chunk already had string
                            // reasoning (same text twice); see ReasoningDetails.
                            ReasoningDetails.parse(d)?.let { rd ->
                                sawReasoningField = true
                                encryptedReasoningChunks += rd.encryptedCount
                                if (rd.text.isNotEmpty()) {
                                    reasoningAccum.append(rd.text)
                                    reasoningLen += rd.text.length
                                    if (!sawReasoningDelta) {
                                        sawReasoningDelta = true
                                        com.openminis.app.logging.AppLogger.info(
                                            "OpenAIProvider",
                                            "Chat Completions: first reasoning_details delta arrived on ${model.id} — streaming Thinking content"
                                        )
                                    }
                                    send(LLMStreamChunk.ThinkingDelta(rd.text))
                                }
                            }
                        }

                        // Text content (with think-tag extraction — enabled for
                        // all models; extractThinkTags is a no-op when no tags
                        // are present, so this path is safe for plain text)
                        delta?.safeOptString("content", "")?.let { text ->
                            if (text.isNotEmpty()) {
                                val extracted = extractThinkTags(text, thinkState)
                                if (extracted.thinking.isNotEmpty()) send(LLMStreamChunk.ThinkingDelta(extracted.thinking))
                                if (extracted.visible.isNotEmpty()) send(LLMStreamChunk.Text(extracted.visible))
                            }
                        }

                        // Tool calls (parallel: keyed by index)
                        val toolCalls = delta?.optJSONArray("tool_calls")
                        if (toolCalls != null) {
                            for (i in 0 until toolCalls.length()) {
                                val tc = toolCalls.getJSONObject(i)
                                val idx = tc.optInt("index", 0)
                                val acc = toolCallAccumulators.getOrPut(idx) { ToolCallAccumulator() }

                                tc.safeOptString("id", "").let { if (it.isNotEmpty()) acc.id = it }
                                tc.optJSONObject("function")?.let { fn ->
                                    fn.safeOptString("name", "").let { if (it.isNotEmpty()) acc.name = it }
                                    fn.safeOptString("arguments", "").let { if (it.isNotEmpty()) acc.args.append(it) }
                                }

                                // Emit start exactly once per tool call
                                if (!acc.started && acc.id.isNotEmpty() && acc.name.isNotEmpty()) {
                                    acc.started = true
                                    android.util.Log.d("ToolChain[Provider]", "→ ToolUseStart id=${acc.id} name=${acc.name}")
                                    send(LLMStreamChunk.ToolUseStart(acc.id, acc.name))
                                }
                                // Emit input delta
                                if (acc.id.isNotEmpty() && acc.args.isNotEmpty()) {
                                    // [T-android-log-hotpath] Fires per tool-argument chunk.
                                    if (com.openminis.app.logging.AppLogger.traceEnabled) {
                                        android.util.Log.d("ToolChain[Provider]", "→ ToolInputDelta id=${acc.id} accumulated=${acc.args.length}chars")
                                    }
                                    send(LLMStreamChunk.ToolInputDelta(acc.id, acc.args.toString()))
                                }
                            }
                        }

                        // Finish reason
                        choice.safeOptString("finish_reason", "").let {
                            if (it.isNotEmpty()) {
                                finishReason = it
                                if (it == com.openminis.app.provider.StopReasons.CONTENT_FILTER && !sawFinishReason) {
                                    com.openminis.app.logging.AppLogger.warning(
                                        "OpenAIProvider",
                                        "[OpenAIStream] finish_reason=content_filter — OpenAI safety system blocked this response",
                                    )
                                }
                                if (!sawFinishReason) {
                                    sawFinishReason = true
                                    com.openminis.app.logging.AppLogger.info(
                                        "OpenAIProvider",
                                        "[T321] finish_reason=$it contentLen=$contentLen reasoningLen=$reasoningLen encryptedReasoningChunks=$encryptedReasoningChunks toolCallEvents=$toolCallEventCount accumulators=${toolCallAccumulators.size}"
                                    )
                                }
                            }
                        }
                    }

                    event.optJSONObject("usage")?.let { usage ->
                        sawUsageBlock = true
                        lastUsageJson = usage
                        send(LLMStreamChunk.Usage(parseChatCompletionsUsage(usage)))
                    }
                }
            }

            // Flush any remaining buffered content
            if (hasThinkTags) {
                flushThinkTags(thinkState)?.let { remaining ->
                    if (thinkState.insideTag) {
                        send(LLMStreamChunk.ThinkingDelta(remaining))
                    } else {
                        send(LLMStreamChunk.Text(remaining))
                    }
                }
                if (fin.visible.isNotEmpty()) send(LLMStreamChunk.Text(fin.visible))
            }

            // Emit ToolCallComplete for all accumulated tool calls
            for ((_, acc) in toolCallAccumulators) {
                if (acc.id.isNotEmpty() && acc.name.isNotEmpty()) {
                    val args = try { JSONObject(acc.args.toString()) } catch (_: Exception) { JSONObject() }
                    android.util.Log.d("ToolChain[Provider]", "→ ToolCallComplete id=${acc.id} name=${acc.name} args=${args.toString().take(300)}")
                    send(LLMStreamChunk.ToolCallComplete(acc.id, acc.name, args))
                }
            }
            // Drain Responses-API tool accumulators that didn't get an output_item.done
            // before the stream closed. Without this, mid-tool-call truncation (server
            // closes connection while function_call_arguments is still streaming) leaves
            // ChatViewModel.toolCalls empty: the agent loop sees no tool calls, exits,
            // and the UI hangs with the tool thumbnail spinning while the stop button
            // disappears (T247 root cause; same path hit by T237 DeepSeek truncation).
            for ((itemId, acc) in responsesToolCalls) {
                if (acc.callId.isNotEmpty() && acc.name.isNotEmpty()) {
                    val args = try { JSONObject(acc.args.toString()) } catch (_: Exception) { JSONObject() }
                    val combined = combineResponsesAPIIds(acc.callId, itemId)
                    com.openminis.app.logging.AppLogger.warning(
                        "OpenAIProvider",
                        "Stream ended mid-tool-call id=$combined name=${acc.name} argsLen=${acc.args.length} — flushing as ToolCallComplete (T248)",
                    )
                    send(LLMStreamChunk.ToolCallComplete(combined, acc.name, args))
                }
            }
            responsesToolCalls.clear()

            // [RC2-truncated-detection] EOF without [DONE] / finish_reason but
            // with accumulated content — the model reply was cut mid-stream
            // (connection drop / server truncation). The `[DONE]` branch above
            // already signalled a (possibly truncated) finish; reaching here via
            // EOF means NO Finished was emitted, which would otherwise let
            // ChatViewModel treat the stub as a clean finish (finishedCleanly=true)
            // and silently save a half answer. Signal truncated so the
            // turnTruncated retry owns it. Only fires for non-empty EOF: a fully
            // empty EOF is already handled by failOnSilentEmptyCompletion.
            if (!finishedSent && (contentLen > 0 || reasoningLen > 0)) {
                send(LLMStreamChunk.Finished(finishReason, truncated = !sawFinishReason))
            }

            // Final usage summary — printed once at stream end instead of per-delta.
            if (lastUsageJson != null) {
                com.openminis.app.logging.AppLogger.info(
                    "OpenAIProvider",
                    "[T321] usage final: $lastUsageJson"
                )
            }

            // T321: stream ended — final tally + warning if we never saw a
            // finish_reason. The latter is the strongest signal of a server-
            // side truncation / connection-dropped scenario.
            // [T-android-responses-missing-finished] Emit the terminal chunk for
            // streams that end without a `data: [DONE]` sentinel.
            //
            // Finished was only ever sent from the [DONE] branch. Chat
            // Completions always sends that sentinel, but the Responses API
            // terminates with `response.completed` and many relays simply close
            // the socket afterwards — no [DONE] ever arrives. The read loop then
            // exits normally, the channel closes, and no Finished is emitted.
            //
            // Downstream, ChatViewModel.runAgentLoop only ever assigns
            // turnFinishReason from a Finished chunk, so it stayed null and the
            // turn was reported as "stream closed without a finish reason" —
            // the red "连接中断，此回复可能不完整" banner on a reply that was in
            // fact complete. It looked intermittent because it depends on the
            // relay: those that do append [DONE] worked, the rest did not, which
            // is why the same model on the same account failed only sometimes,
            // and why Chat Completions models (deepseek) never showed it.
            //
            // Gated on sawFinishReason: reaching here WITHOUT one is a genuine
            // truncation, and must keep falling through to the warning below so
            // the interrupted-reply UI still fires for real drops.
            if (sawFinishReason && !sentFinished) {
                // Mirror the [DONE] branch's ordering: flush the think-tag
                // parser and reasoning blob before the terminal chunk, or a
                // trailing <think> tail would be dropped and reasoning would
                // vanish on reload.
                thinkParser.finishTurn().let { fin ->
                    if (fin.thinking.isNotEmpty()) {
                        reasoningAccum.append(fin.thinking)
                        send(LLMStreamChunk.ThinkingDelta(fin.thinking))
                    }
                    if (fin.visible.isNotEmpty()) send(LLMStreamChunk.Text(fin.visible))
                }
                if (sawReasoningField || reasoningAccum.isNotEmpty()) {
                    send(LLMStreamChunk.ReasoningContent(reasoningAccum.toString()))
                }
                send(LLMStreamChunk.Finished(finishReason))
                sentFinished = true
                com.openminis.app.logging.AppLogger.info(
                    "OpenAIProvider",
                    "[T321] stream ended without [DONE] — emitted Finished(finishReason=$finishReason) from tail"
                )
            }

            if (!sawFinishReason) {
                com.openminis.app.logging.AppLogger.warning(
                    "OpenAIProvider",
                    "[T321] stream ended WITHOUT finish_reason: events=$sseEventCount " +
                        "contentLen=$contentLen reasoningLen=$reasoningLen " +
                        "encryptedReasoningChunks=$encryptedReasoningChunks " +
                        "toolCallEvents=$toolCallEventCount sawUsage=$sawUsageBlock model=${model.id}"
                )
                // [T-android-fallback-providererror] A stream that produced
                // NOTHING AT ALL — no SSE event, no content, no tool call, no
                // usage — did not "finish early", it never started. Completing
                // the flow normally reports an empty successful turn, so the
                // group-fallback decision is never reached and a dead endpoint
                // keeps its turn instead of handing off to the next model.
                // TransientError (no httpStatus: there was no HTTP failure, the
                // body was simply empty) puts it on the same-provider retry
                // ladder first, and group fallback picks it up if that is
                // exhausted.
                //
                // Deliberately NARROW. The two richer cases keep their existing,
                // better-suited recovery and must NOT be converted to throws:
                //   * partial content then a drop  -> ChatViewModel's
                //     [T-android-silent-stream-drop] interrupted-reply banner,
                //     which preserves the text the user already read;
                //   * an empty turn that still had events -> the
                //     <system-reminder> one-round retry + empty-response hint.
                // Throwing for either would discard those recoveries.
                if (sseEventCount == 0 && contentLen == 0 && reasoningLen == 0 &&
                    toolCallEventCount == 0 && !sawUsageBlock
                ) {
                    throw LLMError.TransientError(
                        "stream closed without producing any data (model=${model.id})"
                    )
                }
            } else {
                com.openminis.app.logging.AppLogger.info(
                    "OpenAIProvider",
                    "[T321] stream complete: events=$sseEventCount contentLen=$contentLen " +
                        "reasoningLen=$reasoningLen toolCallEvents=$toolCallEventCount sawUsage=$sawUsageBlock"
                )
            }
        } catch (e: Exception) {
            // T321: never silently swallow — log message + top-3 stack frames.
            val frames = e.stackTrace.take(3).joinToString(" | ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
            com.openminis.app.logging.AppLogger.error(
                "OpenAIProvider",
                "[T321] stream parse exception: ${e.javaClass.simpleName}: ${e.message} @ $frames " +
                    "(events=$sseEventCount contentLen=$contentLen reasoningLen=$reasoningLen)"
            )
            cancel("Stream error", mapError(e))
        } finally {
            reader.close()
            response.close()
            // [T-thinking-fold-leak] Always drop the per-stream tag state on
            // every exit (normal, error, cancellation) so a half-open tag can
            // never leak into the next stream served by this provider instance.
            thinkState.reset()
        }
        channel.close()
        // T171: when the coroutine is cancelled (user tapped stop), the
        // reader loop above is suspended inside the OkHttp source — only
        // call.cancel() will tear the socket down promptly. response.close()
        // is also explicit so connection-pool leaks are impossible if cancel
        // races with the finally block.
        awaitClose {
            try { call.cancel() } catch (_: Exception) {}
            try { response.close() } catch (_: Exception) {}
            // [T-thinking-fold-leak] Belt-and-braces: some cancellation paths
            // tear down via awaitClose only; reset the state again so the
            // next stream always starts clean.
            thinkState.reset()
        }
    }

    // MARK: - Raw Passthrough [T-android-model-use-passthrough-mode]

    /**
     * Result of a raw passthrough call: unparsed response bytes + HTTP status +
     * the fully-assembled URL that was actually hit (surfaced to the caller per
     * the passthrough-mode contract). Mirrors iOS RawPassthroughResult.
     */
    class RawPassthroughResult(
        val data: ByteArray,
        val status: Int,
        val contentType: String?,
        val url: String,
    )

    /**
     * Execute a verbatim request against this provider instance's base URL with
     * the instance's credentials. The response is returned UNPARSED — passthrough
     * mode's output contract is raw bytes; the caller (agent or follow-up script)
     * owns interpretation. Mirrors iOS OpenAIProvider.rawPassthroughRequest.
     *
     * - endpoint: absolute path ("/x/y?q=1", replaces the whole URL path) or
     *   relative segment (joined after basePath like modeled endpoints). null →
     *   the default chat/completions path.
     * - headers: applied LAST → same-name REPLACE semantics over every default
     *   (including Authorization/Content-Type), per design.
     */
    suspend fun rawPassthroughRequest(
        endpoint: String?,
        method: String,
        headers: Map<String, String>,
        bodyObject: JSONObject?,
    ): RawPassthroughResult = withContext(Dispatchers.IO) {
        val url: String = when {
            endpoint != null && endpoint.startsWith("/") ->
                hostRootURL(endpoint)
                    ?: throw LLMError.ProviderError("Invalid passthrough endpoint: $endpoint")
            endpoint != null -> "$basePath/${endpoint.trimStart('/')}"
            else -> endpointURL("/chat/completions")
        }

        val verb = method.uppercase()
        val builder = Request.Builder().url(url)
        if (verb != "GET" && bodyObject != null) {
            val jsonMediaType = "application/json".toMediaType()
            val bodyBytes = bodyObject.toString().toByteArray(Charsets.UTF_8)
            val requestBody = object : okhttp3.RequestBody() {
                override fun contentType() = jsonMediaType
                override fun contentLength() = bodyBytes.size.toLong()
                override fun writeTo(sink: okio.BufferedSink) { sink.write(bodyBytes) }
            }
            builder.method(verb, requestBody)
        } else {
            builder.method(verb, null)
        }
        val token = getToken()
        builder.applyKeyAuth(token)
        builder.header("Content-Type", "application/json")
        // [T-android-provider-entry-rules] Provider rules and User-Agent first,
        // then the caller's headers LAST - replace semantics, as documented.
        builder.applyProviderHeaders(url, bodyObject?.toString())
        builder.applyProviderUserAgent()
        for ((k, v) in headers) builder.header(k, v)

        com.openminis.app.logging.AppLogger.info(
            "OpenAIProvider",
            "[ModelUseRoute] route=raw-passthrough method=$verb url=$url " +
                "bodyKeys=[${bodyObject?.keys()?.asSequence()?.sorted()?.joinToString(",") ?: ""}] " +
                "headerOverrides=[${headers.keys.sorted().joinToString(",")}]",
        )

        val response = client.newCall(builder.build()).execute()
        response.use { resp ->
            RawPassthroughResult(
                data = resp.body?.bytes() ?: ByteArray(0),
                status = resp.code,
                contentType = resp.header("Content-Type"),
                url = url,
            )
        }
    }

    /**
     * [T-android-image-endpoint-mode] Generate an image via the OpenAI Images
     * API (`POST $basePath/images/generations`). Mirrors iOS
     * OpenAIProvider.generateImage. Used only by ModelUseOffloadHandler's
     * image-output routing for API-key OpenAI-compat instances — the Codex
     * [T-gpt-image2-normal-route] gpt-image-2 on the normal (non-Codex)
     * path goes through the existing image-generation handling.
     * and never reaches here.
     *
     * Request body: `{ model, prompt, n, size?, quality?, response_format:
     * "b64_json" }`. Some gateways (e.g. xAI) reject `response_format` — on a
     * 400 mentioning it, we retry once without the field (iOS parity).
     *
     * On a non-2xx response throws [mapHttpError]'s result. A route-missing
     * error (404 / "got chat completions response") surfaces as
     * LLMError.ProviderError whose message the handler matches with
     * looksLikeEndpointMissing() to drive the auto-mode fallback.
     */
    suspend fun generateImage(
        prompt: String,
        n: Int = 1,
        size: String? = null,
        quality: String? = null,
    ): LLMResponse = withContext(Dispatchers.IO) {
        val token = getToken()
        // [T-android-model-use-image-passthrough GH#62] Honor an explicit
        // endpoint-path override (non-standard providers); default otherwise.
        val imagePath = imagePathOverride?.takeIf { it.isNotBlank() } ?: "/images/generations"
        // [T-android-model-use-passthrough-mode] The absolute-path override wins
        // over the legacy relative imagePathOverride (which is joined after
        // basePath and can't escape base prefixes — iOS baseline p03).
        // [T-android-azure-openai] Azure image generation routes via the
        // deployments path + api-key header; falls back to basePath otherwise.
        val abs = absoluteEndpointOverride
        val url = when {
            abs != null && abs.startsWith("/") -> hostRootURL(abs) ?: "$basePath$imagePath"
            isAzure -> azureUrl(imagePath) ?: "$basePath$imagePath"
            else -> "$basePath$imagePath"
        }

        // [T-android-model-use-image-passthrough GH#62] When the user explicitly
        // supplies response_format, respect it and skip the b64_json auto-probe.
        val userSetResponseFormat = imageExtraBody.containsKey("response_format")
        var triedWithoutFormat = userSetResponseFormat
        while (true) {
            val body = JSONObject()
                .put("model", model.id)
                .put("prompt", prompt)
                .put("n", n)
            if (size != null) body.put("size", size)
            if (quality != null) body.put("quality", quality)
            if (!triedWithoutFormat) body.put("response_format", "b64_json")
            // [T-android-model-use-image-passthrough GH#62] Merge user-supplied
            // passthrough fields. User keys WIN over our defaults (they can
            // override prompt/size or add Seedream's `image`/`watermark`), but
            // `model` is force-kept to the resolved id afterward so a stray
            // override can't misroute the request.
            for ((k, v) in imageExtraBody) body.put(k, v ?: JSONObject.NULL)
            body.put("model", model.id)

            val bodyStr = body.toString()
            val jsonMediaType = "application/json".toMediaType()
            val bodyBytes = bodyStr.toByteArray(Charsets.UTF_8)
            val requestBody = object : okhttp3.RequestBody() {
                override fun contentType() = jsonMediaType
                override fun contentLength() = bodyBytes.size.toLong()
                override fun writeTo(sink: okio.BufferedSink) { sink.write(bodyBytes) }
            }
            val builder = Request.Builder()
                .url(url)
                .post(requestBody)
                .applyKeyAuth(token)
                .header("Content-Type", "application/json")
            // [T-android-provider-entry-rules] Same provider rules as chat.
            builder.applyProviderHeaders(url, bodyStr)
            // [T-android-model-use-image-passthrough GH#62] Per-call passthrough
            // headers, merged after the provider headers so they can add/override.
            for ((key, value) in imageExtraHeaders) {
                builder.header(key, value)
            }
            builder.applyProviderUserAgent()
            val request = builder.build()

            com.openminis.app.logging.AppLogger.info(
                "OpenAIProvider",
                "[ModelUseRoute] → images/generations url=$url model=${model.id} n=$n " +
                    "size=$size quality=$quality respFormat=${if (triedWithoutFormat) "<none>" else "b64_json"}",
            )

            val response = client.newCall(request).execute()
            val statusCode = response.code
            val responseBody = response.body?.string() ?: ""
            val retryAfterMs = parseRetryAfterMs(response.headers["Retry-After"], System.currentTimeMillis())
            response.close()

            // Some providers (xAI) don't support b64_json — retry without it once.
            if (!triedWithoutFormat && statusCode == 400 &&
                (responseBody.lowercase().contains("response_format") || responseBody.contains("b64_json"))
            ) {
                com.openminis.app.logging.AppLogger.info(
                    "OpenAIProvider",
                    "[ModelUseRoute] images/generations rejected b64_json — retrying without response_format",
                )
                triedWithoutFormat = true
                continue
            }

            if (statusCode !in 200..299) {
                com.openminis.app.logging.AppLogger.warning(
                    "OpenAIProvider",
                    "[ModelUseRoute] images/generations HTTP $statusCode body=${responseBody.take(300)}",
                )
                throw mapHttpError(statusCode, responseBody, retryAfterMs)
            }

            val json = try {
                JSONObject(responseBody)
            } catch (e: Exception) {
                // [T-provider-verbatim-errors] Quote what the endpoint actually
                // sent instead of only the Jackson-style parse complaint: a 2xx
                // that isn't JSON is usually a proxy's HTML page or a plain
                // "ok", and that IS the provider's answer.
                throw LLMError.ProviderError(
                    com.openminis.app.data.model.providerErrorMessage(responseBody)
                        .ifBlank { "images/generations returned a non-JSON body (${e.message})" },
                    // [T-provider-verbatim-errors] A 2xx that isn't JSON is
                    // usually a gateway interstitial (captive portal, auth
                    // redirect) rather than the route being absent — so it
                    // keeps the real status and does NOT get the synthetic 404
                    // that drives the chat-completions fallback below.
                    httpStatus = statusCode,
                )
            }
            return@withContext parseImageGenerationsResult(json)
        }
        @Suppress("UNREACHABLE_CODE")
        throw LLMError.ProviderError("images/generations: unreachable")
    }

    /**
     * [T-android-image-edit-endpoint] Call `/images/edits` for image-to-image
     * (reference-image) generation. Android previously had no such endpoint, so
     * minis-model-use returned `image_edit_not_supported` for every
     * input-image + pure-image-generator call — the gap this closes. Mirrors
     * iOS `OpenAIProvider.editImage`.
     *
     * Request: multipart/form-data with `image` (file), `prompt`, `model`, `n`,
     * plus optional `size` / `quality`.
     * Response: identical shape to `/images/generations`
     * (`{ data: [{ b64_json?, url? }] }`), so [parseImageGenerationsResult] is
     * reused verbatim.
     *
     * Multi-image: the first attachment goes in as `image`, any extras as
     * `image[]` — same field naming as iOS. Providers that only accept a single
     * reference image reject the extras themselves; nothing is silently dropped
     * on our side.
     */
    suspend fun editImage(
        prompt: String,
        images: List<LLMMessage.ImagePart>,
        n: Int = 1,
        size: String? = null,
        quality: String? = null,
    ): LLMResponse = withContext(Dispatchers.IO) {
        if (images.isEmpty()) {
            throw LLMError.ProviderError("images/edits requires at least one input image")
        }
        val token = getToken()
        // Same override precedence as generateImage: explicit path override →
        // Azure deployments path → basePath. Only the default differs.
        val imagePath = imagePathOverride?.takeIf { it.isNotBlank() } ?: "/images/edits"
        val abs = absoluteEndpointOverride
        val url = when {
            abs != null && abs.startsWith("/") -> hostRootURL(abs) ?: "$basePath$imagePath"
            isAzure -> azureUrl(imagePath) ?: "$basePath$imagePath"
            else -> "$basePath$imagePath"
        }

        // b64_json auto-probe, mirroring generateImage: some providers reject
        // response_format on the edits route, so retry once without it.
        val userSetResponseFormat = imageExtraBody.containsKey("response_format")
        var triedWithoutFormat = userSetResponseFormat
        while (true) {
            val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
            multipart.addFormDataPart("model", model.id)
            multipart.addFormDataPart("prompt", prompt)
            multipart.addFormDataPart("n", n.toString())
            if (size != null) multipart.addFormDataPart("size", size)
            if (quality != null) multipart.addFormDataPart("quality", quality)
            if (!triedWithoutFormat) multipart.addFormDataPart("response_format", "b64_json")
            // Passthrough body fields arrive as JSON scalars; multipart carries
            // text only, so stringify. `model` is re-pinned below so a stray
            // override can't misroute the request (same rule as generateImage).
            for ((k, v) in imageExtraBody) {
                if (k == "model") continue
                multipart.addFormDataPart(k, v?.toString() ?: "")
            }

            for ((idx, img) in images.withIndex()) {
                val ext = img.mimeType.substringAfterLast('/', "").ifEmpty { "png" }
                val fieldName = if (idx == 0) "image" else "image[]"
                multipart.addFormDataPart(
                    fieldName,
                    "image$idx.$ext",
                    img.data.toRequestBody(img.mimeType.toMediaType()),
                )
            }

            val builder = Request.Builder()
                .url(url)
                .post(multipart.build())
                .applyKeyAuth(token)
            // [T-android-provider-entry-rules] Same provider rules as chat
            // (multipart body: no body-derived headers).
            builder.applyProviderHeaders(url, null)
            for ((key, value) in imageExtraHeaders) {
                builder.header(key, value)
            }
            builder.applyProviderUserAgent()
            val request = builder.build()

            com.openminis.app.logging.AppLogger.info(
                "OpenAIProvider",
                "[ModelUseRoute] → images/edits url=$url model=${model.id} n=$n " +
                    "size=$size quality=$quality images=${images.size} " +
                    "respFormat=${if (triedWithoutFormat) "<none>" else "b64_json"}",
            )

            val response = client.newCall(request).execute()
            val statusCode = response.code
            val responseBody = response.body?.string() ?: ""
            response.close()

            if (!triedWithoutFormat && statusCode == 400 &&
                (responseBody.lowercase().contains("response_format") || responseBody.contains("b64_json"))
            ) {
                com.openminis.app.logging.AppLogger.info(
                    "OpenAIProvider",
                    "[ModelUseRoute] images/edits rejected b64_json — retrying without response_format",
                )
                triedWithoutFormat = true
                continue
            }

            if (statusCode !in 200..299) {
                com.openminis.app.logging.AppLogger.warning(
                    "OpenAIProvider",
                    "[ModelUseRoute] images/edits HTTP $statusCode body=${responseBody.take(300)}",
                )
                throw mapHttpError(statusCode, responseBody)
            }

            val json = try {
                JSONObject(responseBody)
            } catch (e: Exception) {
                throw LLMError.ProviderError("images/edits returned non-JSON body: ${e.message}")
            }
            return@withContext parseImageGenerationsResult(json)
        }
        @Suppress("UNREACHABLE_CODE")
        throw LLMError.ProviderError("images/edits: unreachable")
    }

    /**
     * Parse the `/images/generations` response into an [LLMResponse] carrying
     * the decoded image bytes as [LLMMediaAttachment]s. Supports `b64_json`
     * (inline) and `url` (downloaded) item shapes. Mirrors iOS
     * parseImageGenerationsResult. When the body has no `data` array but DOES
     * carry `choices`, a proxy silently rerouted us to chat completions — throw
     * a route-missing error so auto-mode falls back instead of caching the
     * wrong endpoint.
     */
    private fun parseImageGenerationsResult(json: JSONObject): LLMResponse {
        val dataArray = json.optJSONArray("data")
        if (dataArray == null) {
            if (json.has("choices")) {
                // [T-provider-verbatim-errors] The route is missing (the
                // gateway answered a chat-completions body). The sentence is
                // app-authored, but this is a 2xx-shaped response with no
                // error field to quote — so the status is carried structurally
                // (404) instead of being spliced into the text, which is what
                // looksLikeEndpointMissing now reads.
                throw LLMError.ProviderError(
                    "/images/generations not supported (got chat completions response)",
                    httpStatus = 404,
                )
            }
            return LLMResponse("", "end_turn", null, emptyList())
        }

        val attachments = mutableListOf<LLMMediaAttachment>()
        val revisedPrompts = mutableListOf<String>()
        for (i in 0 until dataArray.length()) {
            val item = dataArray.optJSONObject(i) ?: continue
            val hintMime = item.safeOptString("mime_type", "").ifEmpty { null } // xAI extension
            val b64 = item.safeOptString("b64_json", "")
            if (b64.isNotEmpty()) {
                val bytes = try {
                    Base64.decode(b64, Base64.DEFAULT)
                } catch (e: IllegalArgumentException) {
                    com.openminis.app.logging.AppLogger.warning(
                        "OpenAIProvider",
                        "[ModelUseRoute] images/generations b64 decode failed: ${e.message}",
                    )
                    continue
                }
                val mime = hintMime ?: detectImageMime(bytes)
                attachments.add(LLMMediaAttachment(LLMMediaAttachment.MediaType.IMAGE, mime, bytes))
            } else {
                val urlStr = item.safeOptString("url", "")
                if (urlStr.isNotEmpty()) {
                    try {
                        val dlReq = Request.Builder().url(urlStr).get().build()
                        val dlResp = client.newCall(dlReq).execute()
                        val dlBytes = dlResp.body?.bytes()
                        val ctMime = dlResp.header("Content-Type")
                        dlResp.close()
                        if (dlBytes != null && dlBytes.isNotEmpty()) {
                            val mime = hintMime ?: ctMime ?: detectImageMime(dlBytes)
                            attachments.add(LLMMediaAttachment(LLMMediaAttachment.MediaType.IMAGE, mime, dlBytes))
                        }
                    } catch (e: Exception) {
                        com.openminis.app.logging.AppLogger.warning(
                            "OpenAIProvider",
                            "[ModelUseRoute] failed to download image from $urlStr: ${e.message}",
                        )
                    }
                }
            }
            val revised = item.safeOptString("revised_prompt", "")
            if (revised.isNotEmpty()) revisedPrompts.add(revised)
        }

        val text = revisedPrompts.joinToString("\n")
        return LLMResponse(text, "end_turn", null, attachments)
    }

    // `internal` rather than private so the serialization can be asserted
    // directly in unit tests. The tool-result-image regression this guards
    // (T-android-toolresult-image-dropped) is a property of the request BODY,
    // and going through MockWebServer to read it only adds a network dependency
    // to a question that is pure JSON construction.
    internal fun buildRequestBody(
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        stream: Boolean,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart>,
        tools: List<AgentToolDefinition> = emptyList(),
        thinkingLevel: ThinkingLevel = ThinkingLevel.OFF,
    ): JSONObject {
        // T264: cross-provider image sanitization, mirrors iOS
        // OpenAIAgentProvider.swift:744-768 / 900-918. When the target model
        // doesn't declare "image" in inputModalities (e.g. DeepSeek V4 after
        // user sent image to GPT-5.5 then switched provider), serialize a
        // text placeholder instead of an image_url block — otherwise the
        // server returns "400 unknown variant `image_url`". Decided once
        // here so the structured-contentParts loop and the legacy
        // imageParts loop below stay consistent.
        val supportsImages = "image" in (model.inputModalities ?: emptyList())
        // Defense-in-depth: strip orphan tool_use/tool_result pairing before
        // serialization (upstream history construction is the first line).
        // OpenAI rejects an unanswered `tool_calls` entry (no following
        // role:"tool" message) and a role:"tool" message with an unknown
        // tool_call_id — both deterministic 400s.
        // [fix/subagent-11148-id-mismatch] THEN make every tool id wire-exact:
        // deduped AND un-mangled (Responses "|"-combined ids must not leak
        // into tool_call_id while the assistant side got split — the exact
        // half-pair Volcano Ark reports as 11148 "tool calls and tool results
        // do not match"). Applied to BOTH builders so Chat and Responses
        // requests share one id authority.
        val sanitizedMessages = normalizeToolPairing(messages) { detail ->
            android.util.Log.i("OpenAIProvider", detail)
        }
        val body = JSONObject()
        body.put("model", model.id)
        // Defense-in-depth clamp (see AnthropicProvider): upstream
        // dynamicMaxTokens() is in range; guard out-of-band callers.
        val safeMaxTokens = clampOutboundMaxTokens(maxTokens, effectiveMaxOutputTokens(model))
        if (isOpenRouter) {
            body.put("max_tokens", safeMaxTokens)
        } else {
            body.put("max_completion_tokens", safeMaxTokens)
        }
        body.put("stream", stream)

        // [T-android-xai-priority] xAI Priority Processing, driven by the same
        // app-level Fast Mode toggle as Codex (FastModePrefs), read here at
        // request-build time so a flip applies to the very next request.
        // Emitted only for xAI-capable providers, so every other provider's
        // body is unchanged — `service_tier` is an xAI extension and a strict
        // OpenAI-compatible relay would 400 on the unknown key.
        resolvedServiceTier()?.let { body.put("service_tier", it) }

        if (temperature != null) {
            body.put("temperature", clampOutboundTemperature(temperature))
        }

        if (stream && !isOpenRouter) {
            body.put("stream_options", JSONObject().put("include_usage", true))
        }

        // Provider-specific thinking params. We always call this — some
        // models (e.g. DeepSeek V4) reason by default and need an explicit
        // `disabled` signal when the user toggles thinking off.
        //
        // [T-android-mistral-reasoning-422] …EXCEPT on Mistral, which rejects
        // the thinking request parameters outright with
        // `422 extra_forbidden body.reasoning`. Mirrors iOS
        // OpenAIAgentProvider.swift's `if !provider.isMistral` gate around this
        // same call (4592ca9b). Until now [isMistral] only suppressed the
        // message-level echo ([forbidReasoningField], 0839f019 / GH
        // OpenMinis#87) — the request-parameter half of that fix was never
        // ported, so an enabled thinking level still put `reasoning_effort` on
        // the wire to api.mistral.ai.
        if (!isMistral) {
            injectThinkingParams(body, thinkingLevel, maxTokens)
        }

        // [OpenMinis#191] Opt this request into Anthropic prompt caching.
        // OpenRouter passes the field through to Anthropic but never injects it
        // for us, so without it Claude requests cache nothing at all.
        //
        // Top-level "automatic" form: the breakpoint advances to the last
        // cacheable block on its own as the conversation grows, which is what an
        // agent loop wants — the per-block form would need us to hand-manage a
        // 4-breakpoint budget across a mutating history.
        //
        // Gated on host + `anthropic/` prefix, so no other model's body changes.
        if (needsOpenRouterAnthropicCacheControl) {
            body.put("cache_control", JSONObject().put("type", "ephemeral"))
        }

        // Tools
        if (tools.isNotEmpty()) {
            val toolsArray = JSONArray()
            for (tool in tools) {
                toolsArray.put(tool.toOpenAIJson())
            }
            body.put("tools", toolsArray)
            body.put("tool_choice", "auto")
        }

        // [B02] Wire tool ids of this request (wireToolId, at most 40 chars):
        // a Responses-origin history stores `call_…|fc_…`, which strict
        // Chat Completions gateways and relays to Anthropic / Bedrock reject.
        // Replaces capChatToolCallId (T-android-tool-call-id-too-long, 64
        // chars). The stored history keeps the raw ids.
        // [T-kimi-native-tool-id] A request to Kimi keeps Kimi's own
        // `functions.<name>:<idx>` ids (owner decision 2026-10-18); every
        // other target, and every other id shape, keeps the strict rule.
        val wireIds = if (keepsKimiToolIds) {
            WireToolIdMap(keepAsIs = ::isKimiNativeToolId)
        } else {
            WireToolIdMap()
        }
        val messagesArray = JSONArray()
        if (systemPrompt != null) {
            messagesArray.put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
        }

        // Mirror iOS OpenAIAgentProvider.flattenChatCompletionsMessages —
        // echo reasoning_content on prior assistant turns when:
        //   - user requested thinking this turn, OR the model always reasons (forced); AND
        //   - the model isn't explicitly known to reject reasoning.
        // Prevents 400s from Kimi / DeepSeek / GLM / QwQ that reject
        // multi-turn history missing reasoning_content once thinking is on.
        val modelAlwaysReasons = model.supportsReasoning == true
        val modelMayReason = model.supportsReasoning ?: true
        // [T-android-mistral-reasoning-422] Mistral forbids reasoning_content on
        // assistant messages entirely (closed schema → HTTP 422
        // extra_forbidden), so suppress BOTH the captured echo and the ""
        // placeholder for that endpoint. This cannot be driven by capability
        // metadata: MiMo/DeepSeek require the field's PRESENCE on multi-turn
        // history while Mistral forbids it, and neither advertises
        // supportsReasoning via /v1/models — opposite requirements on the same
        // generic openAI provider path. Hence a spec-driven vendor flag.
        // [T-android-cerebras-reasoning-400] Cerebras (OpenMinis#361) has the
        // same closed assistant schema: echoing a captured reasoning_content in
        // history answers `400 … property
        // 'messages.N.assistant.reasoning_content' is unsupported`, so turn 1
        // works and turn 2 onwards always fails. Endpoint-scoped so MiMo /
        // DeepSeek — which require the field's PRESENCE — are untouched.
        val forbidReasoningField = isMistral || isCerebras
        val includeReasoning =
            (thinkingLevel.isEnabled || modelAlwaysReasons) && modelMayReason && !forbidReasoningField
        val echoReasoning = includeReasoning
        // T-mimo-reasoning-echo-34671: Mimo V2.5 returns 400 Param Incorrect on
        // multi-turn tool-call history when any prior assistant turn (especially
        // a tool_calls-bearing one) omits `reasoning_content`. Mimo's docs say
        // the field MUST be present (empty string OK) whenever thinking is on
        // and a tool call is in history. We drop the previous interleaved-only
        // gate and always emit reasoning_content (possibly "") whenever the
        // echo gate (includeReasoning) is true. OpenAI o-series ignores
        // unknown message-level `reasoning_content` so this stays harmless
        // there; non-reasoning models gate this off via includeReasoning=false.
        val placeholderAllowed = includeReasoning

        val lastUserIndex = sanitizedMessages.indexOfLast { it.role == LLMMessage.Role.USER }
        for ((index, msg) in sanitizedMessages.withIndex()) {
            if (msg.contentParts.isNotEmpty()) {
                // Structured content parts
                when {
                    // Assistant with tool_use → emit assistant message with tool_calls
                    msg.role == LLMMessage.Role.ASSISTANT -> {
                        val obj = JSONObject()
                        obj.put("role", "assistant")
                        if (echoReasoning) {
                            val rc = msg.reasoningContent
                            if (rc != null) {
                                // Round-trip exactly what the server emitted,
                                // including empty strings. DeepSeek V4 emits
                                // `reasoning_content: ""` on non-thinking turns
                                // and accepts the same shape on input — the empty
                                // value is the field-presence guarantee that
                                // prevents 400s once thinking is on.
                                obj.put("reasoning_content", rc)
                            } else if (placeholderAllowed) {
                                // No captured reasoning for this turn (e.g. fallback
                                // to a non-thinking model, or message persisted before
                                // thinking was enabled). Send "" rather than a synthetic
                                // marker: prior placeholders ("[no prior reasoning]",
                                // T249; single space, T257) were in-context-learned by
                                // DeepSeek V4 and echoed back as the model's own
                                // reasoning. Empty string satisfies the field-presence
                                // check with no learnable pattern.
                                obj.put("reasoning_content", "")
                            }
                        }
                        val textParts = msg.contentParts.filterIsInstance<AgentContentPart.Text>()
                        val toolUseParts = msg.contentParts.filterIsInstance<AgentContentPart.ToolUse>()
                        // [FIX-261024-04] A tool-only turn still carries
                        // `content` ("" - TG 95907: some OpenAI-compatible
                        // servers reject an assistant message without the
                        // key). Not null: llama.cpp and xAI reject null there,
                        // while OpenAI, DeepSeek, Qwen, vLLM, Ollama and
                        // OpenRouter accept "" - which is also what an empty
                        // stored text part already sent.
                        if (textParts.isNotEmpty() || toolUseParts.isNotEmpty()) {
                            obj.put("content", textParts.joinToString("") { it.text })
                        }
                        if (toolUseParts.isNotEmpty()) {
                            val toolCallsArr = JSONArray()
                            for (tu in toolUseParts) {
                                toolCallsArr.put(JSONObject().apply {
                                    put("id", wireIds.idFor(tu.id))
                                    put("type", "function")
                                    put("function", JSONObject().apply {
                                        put("name", tu.name)
                                        put("arguments", tu.input.toString())
                                    })
                                })
                            }
                            obj.put("tool_calls", toolCallsArr)
                        }
                        messagesArray.put(obj)
                    }
                    // User with tool_results → emit separate tool messages
                    msg.role == LLMMessage.Role.USER -> {
                        val toolResults = msg.contentParts.filterIsInstance<AgentContentPart.ToolResult>()
                        val textParts = msg.contentParts.filterIsInstance<AgentContentPart.Text>()
                        val imageParts = msg.contentParts.filterIsInstance<AgentContentPart.ImageData>()

                        // [T-android-parallel-toolresult-image-split] Every
                        // `tool` reply first, image carriers AFTER the whole run.
                        //
                        // THE reported bug. This used to emit, per result,
                        // `tool` immediately followed by that result's image
                        // carrier `user` message. With ONE tool call the carrier
                        // lands after the only `tool` message and nothing is
                        // split, which is why the single-image case always
                        // worked. With TWO parallel calls it lands BETWEEN them:
                        //
                        //   assistant  tool_calls:[call_01, call_02]
                        //   tool       call_01
                        //   user       [Image returned by read_image]   <-- splits the run
                        //   tool       call_02
                        //
                        // OpenAI-compatible endpoints require the `tool` replies
                        // answering an assistant's tool_calls to follow it
                        // CONTIGUOUSLY. The interposed user message ends the run,
                        // so call_02 is seen as unanswered and DeepSeek rejects
                        // the request with `[400] No tool output found for tool
                        // call call_…`. Providers differ only in strictness —
                        // GLM tolerates the same body, which is why one model
                        // worked and the other did not; the request was
                        // malformed either way.
                        //
                        // Collect the carriers and append them after the loop so
                        // the tool run stays unbroken, no matter how many calls
                        // were made in parallel.
                        val imageCarriers = mutableListOf<JSONObject>()
                        for (tr in toolResults) {
                            messagesArray.put(JSONObject().apply {
                                put("role", "tool")
                                put("tool_call_id", wireIds.idFor(tr.id))
                                put("content", tr.content)
                            })
                            // [T-android-toolresult-image-dropped] THE reported bug.
                            // read_image hands its pixels back on the ToolResult
                            // (ChatViewModel sets imageData on the part), but this
                            // loop only ever emitted `content`, so on a native-vision
                            // model the bytes were dropped at the provider boundary
                            // and the model answered "I can't actually see pixels" —
                            // with a green, successful-looking tool card above it.
                            //
                            // Chat Completions has no image block inside a `tool`
                            // message (the schema takes a plain string), so the
                            // pixels ride on a following USER message that references
                            // the call. Anthropic can nest the image directly in its
                            // tool_result and does (AnthropicProvider ~L600); this is
                            // the same intent expressed in the shape this API allows.
                            val trBytes = tr.imageData
                            if (trBytes != null && trBytes.isNotEmpty() && supportsImages) {
                                // [T-android-image-upload-format] Accepted format +
                                // MIME taken from the bytes that go out.
                                val upload = com.openminis.app.provider.ImageBudget
                                    .prepareForUpload(trBytes, tr.imageMimeType)
                                imageCarriers.add(JSONObject().apply {
                                    put("role", "user")
                                    put("content", JSONArray().apply {
                                        put(JSONObject().apply {
                                            put("type", "text")
                                            // Name the call, not just the tool.
                                            // Two parallel read_image results
                                            // both said "[Image returned by
                                            // read_image]", so once the carriers
                                            // are grouped after the run the model
                                            // had nothing to tell them apart by.
                                            put(
                                                "text",
                                                "[Image returned by ${tr.name} " +
                                                    "(tool_call_id: ${wireIds.idFor(tr.id)})]",
                                            )
                                        })
                                        put(
                                            if (upload != null) JSONObject().apply {
                                                put("type", "image_url")
                                                put("image_url", JSONObject().apply {
                                                    put("url", upload.dataUrl())
                                                })
                                            } else JSONObject().apply {
                                                put("type", "text")
                                                put("text", com.openminis.app.provider.ImageBudget.UNSENDABLE_IMAGE_PLACEHOLDER)
                                            },
                                        )
                                    })
                                })
                            }
                        }
                        // Carriers go here — after EVERY `tool` reply, so the run
                        // answering the assistant's tool_calls is contiguous.
                        for (carrier in imageCarriers) messagesArray.put(carrier)
                        // T132: emit text + image_url parts as a structured user
                        // message. The previous structured-contentParts branch
                        // dropped AgentContentPart.ImageData entirely — only the
                        // legacy non-contentParts path knew how to encode images,
                        // and that path is unreachable once contentParts is
                        // populated (which is always now). Mirrors iOS
                        // OpenAIAgentProvider.swift L732-738.
                        val hasImages = imageParts.isNotEmpty()
                        if (hasImages || textParts.isNotEmpty()) {
                            if (hasImages) {
                                val contentArray = JSONArray()
                                // Walk contentParts in original order so the
                                // [attached image: …] text caption that
                                // precedes each ImageData part stays adjacent
                                // to the right image, matching iOS.
                                for (part in msg.contentParts) {
                                    when (part) {
                                        is AgentContentPart.Text -> {
                                            if (part.text.isNotEmpty()) {
                                                contentArray.put(JSONObject().apply {
                                                    put("type", "text")
                                                    put("text", part.text)
                                                })
                                            }
                                        }
                                        is AgentContentPart.ImageData -> {
                                            if (supportsImages) {
                                                // T-imgsize + [T-android-image-upload-format]:
                                                // accepted format, byte budget, and a MIME
                                                // that matches the bytes actually sent.
                                                val upload = com.openminis.app.provider.ImageBudget.prepareForUpload(part.data, part.mimeType)
                                                contentArray.put(
                                                    if (upload != null) JSONObject().apply {
                                                        put("type", "image_url")
                                                        put("image_url", JSONObject().apply {
                                                            put("url", upload.dataUrl())
                                                        })
                                                    } else JSONObject().apply {
                                                        put("type", "text")
                                                        put("text", com.openminis.app.provider.ImageBudget.UNSENDABLE_IMAGE_PLACEHOLDER)
                                                    },
                                                )
                                            } else {
                                                // T264: target model has no vision modality —
                                                // emit a text placeholder in place of the pixels.
                                                // [T-android-vision-group / GH#182] Vision-Group
                                                // read_image hint when seeded (carries the path);
                                                // else the historical literal.
                                                contentArray.put(JSONObject().apply {
                                                    put("type", "text")
                                                    put("text", part.noVisionPlaceholder
                                                        ?: "[Image attached but this model does not support vision input]")
                                                })
                                            }
                                        }
                                        else -> Unit  // ToolUse/ToolResult never appear on user role here
                                    }
                                }
                                messagesArray.put(JSONObject().apply {
                                    put("role", "user")
                                    put("content", contentArray)
                                })
                            } else {
                                messagesArray.put(JSONObject().apply {
                                    put("role", "user")
                                    put("content", textParts.joinToString("") { it.text })
                                })
                            }
                        }
                    }
                }
            } else {
                // Legacy: plain text messages
                val obj = JSONObject()
                obj.put("role", msg.role.value)

                if (echoReasoning && msg.role == LLMMessage.Role.ASSISTANT) {
                    val rc = msg.reasoningContent
                    if (rc != null) {
                        // Round-trip exactly what the server emitted (including "").
                        // See structured-content branch above for the full rationale.
                        obj.put("reasoning_content", rc)
                    } else if (placeholderAllowed) {
                        // No captured reasoning — empty string satisfies the field-
                        // presence check without giving DeepSeek V4 a learnable
                        // marker to imitate (T249 / T257 history).
                        obj.put("reasoning_content", "")
                    }
                }

                val attachTopLevelImages =
                    index == lastUserIndex && msg.role == LLMMessage.Role.USER && imageParts.isNotEmpty()
                if (attachTopLevelImages || msg.audioParts.isNotEmpty()) {
                    val contentArray = JSONArray()
                    if (attachTopLevelImages) {
                        for (part in imageParts) {
                            if (supportsImages) {
                                // T-imgsize + [T-android-image-upload-format]:
                                // provider-boundary format, budget and MIME.
                                val upload = com.openminis.app.provider.ImageBudget.prepareForUpload(part.data, part.mimeType)
                                contentArray.put(
                                    if (upload != null) JSONObject().apply {
                                        put("type", "image_url")
                                        put("image_url", JSONObject().put("url", upload.dataUrl()))
                                    } else JSONObject().apply {
                                        put("type", "text")
                                        put("text", com.openminis.app.provider.ImageBudget.UNSENDABLE_IMAGE_PLACEHOLDER)
                                    },
                                )
                                // [T-android-image-path-metadata] Tell the model
                                // WHERE the image it can see actually lives, so
                                // file-level follow-ups (re-read at full
                                // resolution, crop, OCR, EXIF, checksum) are
                                // possible at all. The note explicitly says this
                                // is the same image shown above, not another one
                                // — without that, N images + N notes read as 2N.
                                com.openminis.app.tools.VisionGroupResolver
                                    .visionImagePathNote(part.linuxPath)
                                    ?.let { note ->
                                        contentArray.put(JSONObject().apply {
                                            put("type", "text")
                                            put("text", note)
                                        })
                                    }
                            } else {
                                // T264: target model has no vision modality — emit
                                // a text placeholder in place of the pixels.
                                // [T-android-vision-group / GH#182] When a Vision
                                // Group is configured, ChatViewModel seeds
                                // part.noVisionPlaceholder with a read_image call
                                // hint (carrying the image path) so the model
                                // routes the image through the group instead of
                                // being told it can't see it. Null → the historical
                                // iOS-parity literal (no Vision Group configured).
                                contentArray.put(JSONObject().apply {
                                    put("type", "text")
                                    put("text", part.noVisionPlaceholder
                                        ?: "[Image attached but this model does not support vision input]")
                                })
                            }
                        }
                    }
                    // [GH#67] Official Chat Completions audio-input shape,
                    // forwarded verbatim (modality is gated at the call site).
                    for (audio in msg.audioParts) {
                        contentArray.put(JSONObject().apply {
                            put("type", "input_audio")
                            put("input_audio", JSONObject().apply {
                                put("data", audio.base64Data)
                                put("format", audio.format)
                            })
                        })
                    }
                    // Preserve the pre-GH#67 image-path behavior (text part
                    // always present); for audio-only messages skip an empty
                    // text block some servers reject.
                    if (attachTopLevelImages || msg.content.isNotEmpty()) {
                        contentArray.put(JSONObject().apply {
                            put("type", "text")
                            put("text", msg.content)
                        })
                    }
                    obj.put("content", contentArray)
                } else {
                    obj.put("content", msg.content)
                }

                messagesArray.put(obj)
            }
        }
        // [T-dedupe-toolcallid follow-up] Cross-message defense-in-depth:
        // rename any tool_call_id that collides with one already seen
        // elsewhere in this request. 9421990 covers the stream-time
        // collision; historical messages reloaded from the DB — or
        // messages produced by a different provider before the user
        // switched — bypass that pass, and DeepSeek (plus several
        // OpenAI-compat gateways) reject the assembled request with
        // "Duplicate value for tool_call_id ... in message[N]" whenever
        // any id repeats across the full messages array.
        globallyDedupeToolCallIds(messagesArray)
        logWireToolIds("chat", wireIds)
        // [T-android-chat-tool-adjacency] (#382 / #352) Last gate on the tool
        // pairing, by POSITION: every tool_calls block is followed at once by
        // exactly its replies. The layers above pair by id only, so a history
        // whose results are not adjacent or are duplicated went out as built,
        // and the same 400 came back on every retry. Runs after the dedupe so
        // each call id is unique. See ChatCompletionsToolPairing.
        val paired = ChatCompletionsToolPairing.sanitize(messagesArray)
        if (paired.changed) {
            android.util.Log.w(
                "OpenAIProvider",
                "[sanitize-chat] repaired outgoing tool pairing: " +
                    "movedReplies=${paired.movedReplies} " +
                    "droppedDuplicateReplies=${paired.droppedDuplicateReplies} " +
                    "droppedOrphanReplies=${paired.droppedOrphanReplies} " +
                    "placeholderCalls=${paired.placeholderCalls} messages=${messagesArray.length()}",
            )
        }
        body.put("messages", paired.messages)

        // [T-android-model-use-passthrough-mode GH#72] Merge user-supplied extra
        // body fields verbatim (no OpenAI→native conversion — callers own the
        // shape). User keys win over our defaults, but `model` is force-kept so a
        // stray override can't misroute. Mirrors generateImage's merge + iOS.
        mergeModelOverridesBody(body, temperature)
        mergeChatExtraBody(body)

        return body
    }

    /**
     * [T-android-model-use-passthrough-mode GH#72] Shared verbatim merge of
     * [chatExtraBody] into a request body, applied by BOTH the chat/completions
     * and responses builders so no endpoint can forget the passthrough. User
     * keys overwrite; `model` is force-restored last.
     */
    /**
     * [T-android-model-custom-params] Apply the user's per-model overrides to a
     * request body. Called by BOTH builders, mirroring [mergeChatExtraBody].
     *
     * @param explicitTemperature the temperature the CALLER passed. Non-null
     *   means the caller forced a specific value (today only
     *   ModelUseOffloadHandler does, from `minis-model-use`'s own argument), and
     *   an explicit per-call value must beat a stored per-model default — so the
     *   override is applied only when this is null. Every ordinary chat path
     *   passes null, which is precisely the case the user's setting exists for.
     *
     * Ordering: this runs BEFORE [mergeChatExtraBody], so an explicit per-call
     * `extra_body` still wins over a stored override on the same key.
     *
     * Codex OAuth is exempt for the same reason [mergeChatExtraBody] exempts it:
     * that body is part of the client fingerprint the ChatGPT backend validates,
     * and injecting user keys into it risks the whole path 400-ing.
     */
    private fun mergeModelOverridesBody(body: JSONObject, explicitTemperature: Double?) {
        val o = modelOverrides ?: return
        if (isOAuth && !forceChatCompletions) return  // Codex OAuth exemption

        // null means "inherit / send nothing", never 0.0 — 0.0 is a legitimate
        // fully-deterministic temperature, which is why the field is nullable.
        if (explicitTemperature == null) {
            o.temperature?.let { body.put("temperature", it) }
        }
        o.topP?.let { body.put("top_p", it) }

        // extraBodyParams is a kotlinx JsonObject while the body is org.json,
        // so round-trip through the serialized form — the same idiom the export
        // path already uses (ProviderRepository ~2768) — which preserves nested
        // structure instead of flattening it to a toString().
        o.extraBodyParams?.let { extra ->
            runCatching { JSONObject(extra.toString()) }.getOrNull()?.let { parsed ->
                for (k in parsed.keys()) body.put(k, parsed.get(k))
            }
        }
        // `model` is ours to decide, exactly as mergeChatExtraBody restores it.
        body.put("model", model.id)
    }

    private fun mergeChatExtraBody(body: JSONObject) {
        if (chatExtraBody.isEmpty()) return
        for ((k, v) in chatExtraBody) body.put(k, v ?: JSONObject.NULL)
        body.put("model", model.id)
    }

    /**
     * Walk every assistant.tool_calls entry and every role:"tool"
     * tool_call_id in order, renaming any duplicate id to `{id}-{N}`.
     * The first occurrence keeps the raw id; subsequent collisions get
     * a numeric suffix starting at 2. Renames propagate to each pair's
     * matching role:"tool" reply by remembering the latest rename per
     * raw id (the reply is required to immediately follow its claiming
     * assistant tool_calls on this provider).
     */
    private fun globallyDedupeToolCallIds(messagesArray: JSONArray) {
        // raw id → max suffix already issued (0 = unused, 1 = raw kept,
        // 2+ = renamed copies).
        val seen = HashMap<String, Int>()
        // raw id → latest renamed id, so the next role:"tool" reply
        // claiming this raw id can pick up the same rewrite.
        val renameForPendingResults = HashMap<String, String>()
        var renamedCount = 0
        val n = messagesArray.length()
        for (i in 0 until n) {
            val msg = messagesArray.optJSONObject(i) ?: continue
            val role = msg.optString("role")
            when (role) {
                "assistant" -> {
                    val toolCalls = msg.optJSONArray("tool_calls") ?: continue
                    for (j in 0 until toolCalls.length()) {
                        val call = toolCalls.optJSONObject(j) ?: continue
                        val rawId = call.optString("id", "")
                        if (rawId.isEmpty()) continue
                        val used = seen[rawId] ?: 0
                        val renamedId: String
                        if (used == 0) {
                            renamedId = rawId
                            seen[rawId] = 1
                        } else {
                            val next = used + 1
                            // Within the 40-char wire cap, as iOS renamedId.
                            renamedId = wireToolIdWithSuffix(rawId, next)
                            seen[rawId] = next
                            renamedCount += 1
                            call.put("id", renamedId)
                        }
                        renameForPendingResults[rawId] = renamedId
                    }
                }
                "tool" -> {
                    val rawId = msg.optString("tool_call_id", "")
                    if (rawId.isEmpty()) continue
                    val renamedId = renameForPendingResults[rawId] ?: continue
                    if (renamedId != rawId) {
                        msg.put("tool_call_id", renamedId)
                    }
                }
            }
        }
        if (renamedCount > 0) {
            android.util.Log.w("OpenAIProvider", "[dedupe-tool-call-id] renamed $renamedCount duplicate tool_call_id(s) across messages — likely DB-loaded history or cross-provider switch")
        }
    }

    /**
     * T302: takes the pre-serialized body string instead of the JSONObject so
     * the caller can serialize once and reuse the result for the debug log,
     * the byte build, and the OkHttp RequestBody. Per-call peak heap dropped
     * by ~2× the body size (often tens of MB on long agent loops).
     */
    // internal (not private) so tests can inspect the real request headers.
    internal suspend fun buildRequest(bodyStr: String, routingHint: String? = null, promptCacheKey: String? = null): Request {
        val token = getToken()

        val endpointPath = if (useResponsesAPI) "/responses" else "/chat/completions"
        // [T-android-azure-openai] Azure routes via the deployments path and
        // auths with the api-key header. azureUrl() returns null when not in
        // Azure mode / no base, so the standard basePath join stays the default.
        // [T-android-model-use-passthrough-mode] endpointURL() honors an
        // absolute-path override ("/...") that replaces the whole path on the
        // provider host; otherwise Azure/basePath as before.
        val requestUrl = when {
            absoluteEndpointOverride?.startsWith("/") == true -> endpointURL(endpointPath)
            isAzure -> azureUrl(endpointPath) ?: "$basePath$endpointPath"
            else -> "$basePath$endpointPath"
        }
        // T-responses-include: match iOS bare `application/json` Content-Type
        // by using a custom RequestBody (same workaround the OAuth branch
        // above already does). OkHttp's `String.toRequestBody(MediaType)`
        // helper attaches the MediaType to the body and several proxies/
        // backends end up seeing `application/json; charset=utf-8`. iOS sends
        // bare `application/json`; some third-party Responses-API proxies are
        // stricter and reject the charset suffix.
        val jsonMediaType = "application/json".toMediaType()
        val bodyBytes = bodyStr.toByteArray(Charsets.UTF_8)
        val requestBody = object : okhttp3.RequestBody() {
            override fun contentType() = jsonMediaType
            override fun contentLength() = bodyBytes.size.toLong()
            override fun writeTo(sink: okio.BufferedSink) { sink.write(bodyBytes) }
        }
        val builder = Request.Builder()
            .url(requestUrl)
            .post(requestBody)
            .applyKeyAuth(token)
            .header("Content-Type", "application/json")
        builder.applyProviderHeaders(requestUrl, bodyStr)
        // [T-android-model-use-passthrough-mode] Per-call chat header overrides,
        // applied AFTER the ctor extraHeaders → same-name REPLACE over any
        // default (incl. Authorization/Content-Type). Empty on normal calls.
        for ((key, value) in chatExtraHeaders) {
            builder.header(key, value)
        }
        // [T-provider-custom-user-agent] Covers both chat/completions and
        // /responses (this builder serves both). Applied after extraHeaders
        // so the per-provider override wins. null/blank → default UA.
        //
        // [T-android-copilot-editor-ua] …except when extraHeaders already
        // carries a User-Agent, which means the provider's identity is part of
        // its PROTOCOL rather than branding. Copilot is the case: it rejects
        // requests that do not look like the editor plugin, and the branded
        // `Minis/…` default was overwriting `GitHubCopilotChat/…` on every
        // chat request — visible in a captured trace. The same reasoning the
        // Codex path expresses by passing `defaultUserAgent = null` a few
        // hundred lines above; here it is derived so no provider has to
        // remember. An explicit per-instance override still wins, and for
        // Copilot that cannot happen anyway (supportsCustomUserAgent is false).
        builder.applyProviderUserAgent()
        return builder.build()
    }

    /**
     * [T-android-provider-entry-rules] The headers EVERY request this provider
     * sends must carry, in one place, so no endpoint can forget one. The chat
     * builder, image generation, image edit and the model-use passthrough all
     * call it; before this, the last three skipped every line below and an
     * OpenCode Go entry answered them with 400 "missing x-opencode-session".
     * A source-scan test pins that every `Request.Builder()` in this file that
     * dials the provider goes through here.
     *
     * Order (later wins on a same-name header):
     *  1. ctor [extraHeaders] - provider identity (OpenRouter, Copilot editor).
     *  2. [perRequestHeaders] - derived from THIS request's JSON body (Copilot
     *     X-Initiator / X-Request-Id). Skipped for a non-JSON body (multipart
     *     image edit); a malformed body degrades to "no derived headers"
     *     rather than failing the send.
     *  3. OpenCode Go `x-opencode-session` - off the live [sessionId], gated on
     *     [requestUrl] (the address actually dialled, which an absolute
     *     endpoint override or Azure routing can move away from the base).
     *     Empty for every other host and for a draft/blank id.
     *  4. [modelOverrides] custom headers - the user's per-model headers, after
     *     the provider defaults so they can replace one. Authorization /
     *     Content-Type are only touched when the user names them.
     * Per-call caller headers and the User-Agent are applied by the caller,
     * after this, because their position differs per endpoint.
     */
    private fun Request.Builder.applyProviderHeaders(requestUrl: String, jsonBody: String?): Request.Builder {
        for ((key, value) in extraHeaders) header(key, value)
        if (jsonBody != null) {
            perRequestHeaders?.let { derive ->
                val parsed = runCatching { org.json.JSONObject(jsonBody) }.getOrNull()
                if (parsed != null) for ((key, value) in derive(parsed)) header(key, value)
            }
        }
        for ((key, value) in com.openminis.app.provider.OpenCodeSessionHeader.headersFor(requestUrl, sessionId)) {
            header(key, value)
        }
        modelOverrides?.customHeaders?.let { headers -> for ((key, value) in headers) header(key, value) }
        return this
    }

    /**
     * [T-provider-custom-user-agent] The per-instance User-Agent, or the
     * branded default. [T-android-copilot-editor-ua] No branded default when
     * [extraHeaders] already carries a User-Agent: then the provider's identity
     * is part of its PROTOCOL (Copilot rejects requests that do not look like
     * the editor plugin), not branding.
     */
    private fun Request.Builder.applyProviderUserAgent(): Request.Builder = applyUserAgentOverride(
        customUserAgent,
        defaultUserAgent = if (extraHeaders.keys.any { it.equals("User-Agent", true) }) {
            null
        } else {
            com.openminis.app.provider.MinisUserAgent.DEFAULT
        },
    )

    private fun parseChatCompletionsUsage(usage: JSONObject): LLMUsage =
        // [T-usage-step1] Shared parser (USAGE_METRICS_SPEC.md 2.1). Still
        // subtracts the cache read from prompt_tokens (DeepSeek 99% hit used
        // to show as ~48%) and keeps the never-negative guard, and now also:
        // takes the LARGEST of cached_tokens / prompt_cache_hit_tokens /
        // Moonshot's top-level cached_tokens (a reported 0 no longer hides a
        // real hit), reads the cache write (OpenRouter cache_write_tokens,
        // relays' cache_creation_input_tokens) and subtracts it too when that
        // stays non-negative, and records whether any cache key was present.
        // latestContextTokens stays the full prompt (that IS the context size).
        com.openminis.app.usage.ProviderUsageParser.openAIChat(usage).toLLMUsage()

    /**
     * Inject provider-specific thinking parameters into the request body.
     * - OpenRouter: `reasoning: {effort: ...}` (omitted when off so
     *   forced-reasoning models keep their default)
     * - OpenAI o-series / GPT-5.x: `reasoning_effort: ...` (off → skip)
     * - Qwen3 (DashScope): `enable_thinking: true/false, thinking_budget: N`
     *   — Qwen3 thinks by default, so OFF needs an explicit disable.
     * - DeepSeek V4 (deepseek-v4-flash / deepseek-v4-pro): `thinking` object —
     *   V4 thinks by default and rejects requests without an explicit toggle
     *   when reasoning_content is missing. Distinct from deepseek-reasoner /
     *   deepseek-chat which keep the no-params path below.
     * - DeepSeek (pre-V4) / GLM / Kimi / MiniMax: no params (model decides).
     */
    /**
     * [T-android-xhigh-effort-clamp] Clamp the reasoning-effort string for
     * model families whose backend only accepts low/medium/high and 400/422 on
     * our `xhigh` tier: MiMo-2.5/Pro and Agnes. For these, `xhigh` → `high`;
     * every other value passes through untouched, and every other model is
     * unaffected. Applied at the single point where each branch would emit an
     * effort string (Chat Completions reasoning_effort / reasoning.effort AND
     * the Responses API reasoning.effort) so no branch can leak a raw xhigh.
     * lowercase-contains match, mirroring the T-reasoning-effort-fallback keys.
     */
    private fun clampEffortForModel(effort: String): String {
        val lid = model.id.lowercase()
        // [T-fallback-thinking-preclamp] Match the FAMILY substring, not one
        // spelling: catalog docs say "MiMo-2.5" but the live API returns
        // "mimo-v2.5" / "mimo-v2.5-pro", which the old "mimo-2.5" match missed
        // (mirrors iOS 72968c4f).
        return if (effort == "xhigh" && (lid.contains("mimo") || lid.contains("agnes"))) "high" else effort
    }

    /**
     * Inject the provider-specific thinking parameters for one request.
     *
     * [T-thinking-rules-phase1] The body of this function used to be an if-return chain
     * keyed on model-id substrings. That logic now lives in [ThinkingRuleResolver] as a
     * data-driven rule registry (design §4/§5); this remains as the call-site-compatible
     * entry point so every caller — and the golden snapshot that pins this exact
     * behaviour — is unchanged.
     *
     * Behaviour is byte-for-byte identical to the pre-refactor chain, enforced by
     * ThinkingWireGoldenSnapshotTest (119 rows generated against the old code and
     * committed before the refactor, fdc28e2b).
     *
     * PHASE 1 SCOPE: OpenAI-compatible endpoints only. Gemini and Anthropic keep their
     * own emitters and are not routed through the resolver yet.
     */
    private fun injectThinkingParams(body: JSONObject, level: ThinkingLevel, maxTokens: Int) {
        // [T-android-thinking-level-arch] `level` is already clamped to the model
        // ceiling by LLMProvider.streamMessage/sendMessage — do NOT re-clamp.
        val lid = model.id.lowercase()

        if (isOpenRouter) {
            if (!level.isEnabled) return
            val effort = clampEffortForModel(when (level) {
                ThinkingLevel.LOW -> "low"
                ThinkingLevel.MEDIUM -> "medium"
                ThinkingLevel.HIGH -> "high"
                ThinkingLevel.XHIGH -> "xhigh"
                // [T-android-thinking-level-arch] MAX → "max". ULTRA is a
                // client-side "Max + orchestration" concept, never a valid
                // server effort — clamp it to "max" on the wire (mirrors iOS
                // reasoningEffort case .max, .ultra: "max").
                ThinkingLevel.MAX, ThinkingLevel.ULTRA -> "max"
                ThinkingLevel.OFF -> return
            })
            body.put("reasoning", JSONObject().put("effort", effort))
            return
        }

        // DeepSeek V4 — explicit thinking toggle required (mirrors iOS
        // OpenAIAgentProvider.injectThinkingParams). High/xhigh map to
        // "max", everything else lands on "high".
        // [T-unified-reasoning-effort] On Volcengine Ark / Azure, deepseek-v4
        // is controlled by the platform's uniform `reasoning_effort` field, NOT
        // the vendor-native `thinking:{}` object — sending the latter leaves
        // thinking uncontrolled. Skip this branch there and fall through to the
        // generic reasoning_effort path below (mirrors iOS ba055121).
        // [T-deepseek-v4-official-only] Only the OFFICIAL api.deepseek.com
        // backend understands the vendor-native `thinking:{}` object (deepseek-v4
        // family). Third-party OpenAI-compatible relays re-hosting deepseek-v4
        // (e.g. tokenrhythm.studio) reject `thinking.reasoning_effort` with
        // UNKNOWN_FIELD and control thinking via the standard top-level
        // `reasoning_effort` instead. So:
        //   • official basePath → `thinking:{type:enabled, reasoning_effort}` (native, unchanged)
        //   • any other basePath → top-level `reasoning_effort` (standard OpenAI-compat)
        // In both cases OFF must go through the explicit `thinking:{type:disabled}`
        // object: deepseek-v4 thinks BY DEFAULT, and omitting the toggle on a
        // reasoning-capable turn would silently leave thinking ON.
        if (lid.contains("deepseek-v4") && !usesUnifiedReasoningEffort) {
            val effort = when (level) {
                // [T-android-thinking-level-arch] DeepSeek V4 tops out at
                // "max"; every high-and-above tier collapses onto it.
                ThinkingLevel.HIGH, ThinkingLevel.XHIGH,
                ThinkingLevel.MAX, ThinkingLevel.ULTRA -> "max"
                else -> "high"
            }
            if (level.isEnabled) {
                if (isOfficialDeepSeek) {
                    // Official backend: vendor-native thinking object.
                    body.put("thinking", JSONObject().apply {
                        put("type", "enabled")
                        put("reasoning_effort", effort)
                    })
                    com.openminis.app.logging.AppLogger.info(
                        "OpenAIProvider",
                        "DeepSeek V4 thinking enabled (level=${level.name} → effort=$effort) on $lid (official deepseek.com)"
                    )
                } else {
                    // Third-party OpenAI-compatible relay: standard top-level
                    // reasoning_effort is the accepted control surface.
                    body.put("reasoning_effort", effort)
                    com.openminis.app.logging.AppLogger.info(
                        "OpenAIProvider",
                        "DeepSeek V4 thinking enabled via standard reasoning_effort (level=${level.name} → effort=$effort) on $lid via $basePath"
                    )
                }
            } else {
                // OFF is explicit everywhere: deepseek-v4 defaults to thinking ON
                // and omitting the toggle would leave it running.
                body.put("thinking", JSONObject().put("type", "disabled"))
                com.openminis.app.logging.AppLogger.info(
                    "OpenAIProvider",
                    "DeepSeek V4 thinking disabled on $lid"
                )
            }
            return
        }

        // [T-thinking-off-explicit] Thinking OFF on a reasoning-capable model:
        // send the ALLOWLISTED explicit off tier instead of omitting the field —
        // omission lets the vendor default kick in (Ark defaults to thinking ON).
        // Vendors outside the allowlist keep the historical omission. MiMo/Agnes
        // are exempt as defense in depth: their backends validate
        // reasoning_effort against a STRICT low/medium/high enum and reject the
        // whole request on "none"/"minimal" (mirrors iOS ff60c818 + c5efeb1e).
        if (!level.isEnabled) {
            val offEffort = explicitOffEffort() ?: return
            if (lid.contains("mimo") || lid.contains("agnes")) return
            when {
                lid.startsWith("o") || lid.startsWith("gpt-5") ->
                    body.put("reasoning_effort", offEffort)
                // Qwen/DashScope keep their native enable_thinking mechanism —
                // never route them through reasoning_effort.
                lid.contains("qwen") || isDashScope -> return
                lid.contains("deepseek") || lid.contains("glm") ||
                    lid.contains("kimi") || lid.contains("minimax") -> {
                    // Native self-reasoning families: only the unified-effort
                    // gateways (Ark/Azure) understand an off tier for them.
                    if (usesUnifiedReasoningEffort) body.put("reasoning_effort", offEffort)
                }
                model.supportsReasoning != false ->
                    body.put("reasoning_effort", offEffort)
            }
            return
        }

        // [T-android-xhigh-effort-clamp] Clamp once here so BOTH the o-series/
        // gpt-5 branch and the generic reasoning_effort fallback below emit a
        // backend-accepted value for MiMo/Agnes (xhigh → high).
        val effortStr = clampEffortForModel(when (level) {
            ThinkingLevel.LOW -> "low"
            ThinkingLevel.MEDIUM -> "medium"
            ThinkingLevel.HIGH -> "high"
            ThinkingLevel.XHIGH -> "xhigh"
            // [T-android-thinking-level-arch] MAX → "max"; ULTRA also → "max"
            // (ultra is client-side only, never a valid server effort).
            ThinkingLevel.MAX, ThinkingLevel.ULTRA -> "max"
            ThinkingLevel.OFF -> return
        })

        when {
            lid.startsWith("o") || lid.startsWith("gpt-5") -> {
                body.put("reasoning_effort", effortStr)
            }
            lid.contains("qwen") || isDashScope -> {
                var budget = when (level) {
                    ThinkingLevel.LOW -> 4096
                    ThinkingLevel.MEDIUM -> 16384
                    ThinkingLevel.HIGH -> 32768
                    ThinkingLevel.XHIGH -> 65536
                    // [T-android-thinking-level-arch] Budget mode is "higher is
                    // better, capped to maxTokens" — MAX/ULTRA reuse the ceiling.
                    ThinkingLevel.MAX -> 65536
                    ThinkingLevel.ULTRA -> 65536
                    ThinkingLevel.OFF -> 0
                }
                // [T-android-qwen3-thinking-budget-max-tokens-constraint] (issue #35, #641)
                // DashScope/Bailian enforces a STRICT `thinking_budget <
                // max_completion_tokens` and 400s otherwise — equal values are
                // rejected too ("[16384] must be greater than [16384]"). Our
                // budget ladder is independent of maxTokens, so xhigh=65536 vs a
                // 64000 max, or medium=16384 vs a 16384 max, both violate it.
                // Clamp strictly below max_completion_tokens (== maxTokens) with a
                // margin for the answer after thinking. The margin and ceiling are
                // computed relative to maxTokens (which varies per qwen model —
                // 64000, 16384, …), never a hardcoded threshold, and the ceiling
                // is forced to at least maxTokens-1 so a tiny maxTokens can't leave
                // the budget >= max. maxTokens<=0 means "not provided" (e.g. the
                // title-gen reference) — skip the clamp then. Mirrors iOS #640.
                if (budget > 0 && maxTokens > 0) {
                    val margin = maxOf(2048, maxTokens / 8)
                    // Stay strictly below max; never let the ceiling collapse to
                    // <=0 when maxTokens is small — fall back to maxTokens-1.
                    val ceiling = maxOf(1, minOf(maxTokens - margin, maxTokens - 1))
                    if (budget >= ceiling) {
                        budget = ceiling
                    }
                }
                body.put("enable_thinking", true)
                if (budget > 0) body.put("thinking_budget", budget)
                body.put("extra_body", JSONObject().apply {
                    put("enable_thinking", true)
                    if (budget > 0) put("thinking_budget", budget)
                })
            }
            // DeepSeek, GLM, Kimi, MiniMax — no params needed, model always reasons.
            // [T-unified-reasoning-effort] EXCEPTION: on Volcengine Ark / Azure
            // these families are re-hosted behind a uniform OpenAI surface that
            // controls thinking ONLY via `reasoning_effort` — omitting it there
            // means the gateway applies its own default and the user's level is
            // ignored. Fall through to the generic reasoning_effort branch below
            // in that case; keep the native skip for direct vendor endpoints.
            (lid.contains("deepseek") || lid.contains("glm") ||
                lid.contains("kimi") || lid.contains("minimax")) &&
                !usesUnifiedReasoningEffort -> {}
            // [T-reasoning-effort-fallback] Generic fallback for OpenAI-compatible
            // third-party reasoning models whose IDs match none of the branches
            // above (e.g. Volcano/Ark "seed" models): inject the standard Chat
            // Completions `reasoning_effort` field (mirrors iOS
            // OpenAIAgentProvider.injectThinkingParams). Tri-state
            // supportsReasoning: only a hard `false` blocks injection — null
            // (unknown) lets the user enable thinking in the UI, so the request
            // must honor that here too. OFF already returned via effortStr above.
            model.supportsReasoning != false -> {
                body.put("reasoning_effort", effortStr)
            }
        }
    }

    /**
     * [T-reasoning-effort-data-driven] Snap an effort string onto the tiers the
     * model actually declares. Mirrors iOS
     * `OpenAIAgentProvider.clampEffort(_:to:)` — keep both in sync.
     *
     * Necessary because the catalog's effort sets are far from uniform
     * (["low","medium","high"], ["high","max"], ["high","xhigh"], …). Sending an
     * undeclared tier is the same class of failure the MiMo/Agnes xhigh clamp
     * already guards against ("Invalid reasoning_effort: xhigh" 400s).
     *
     * Nearest-tier semantics: step down to the closest declared tier at or below
     * the request; only if none exists step up to the lowest declared one.
     * Downgrading is preferred because overshooting costs money and latency the
     * user did not ask for. Null/empty values pass the string through unchanged.
     */
    private data class ThinkExtractResult(val visible: String, val thinking: String)

    private class ThinkTagState {
        var buffer = StringBuilder()
        var insideTag = false
        var currentFormat: ThinkTagDef? = null

        fun reset() {
            buffer = StringBuilder()
            insideTag = false
            currentFormat = null
        }
    }

    private fun extractThinkTags(text: String, state: ThinkTagState): ThinkExtractResult {
        state.buffer.append(text)
        val result = scanThinkTags(state.buffer.toString(), state.insideTag, state.currentFormat, THINK_TAG_FORMATS)
        state.buffer = StringBuilder(result.remainingBuffer)
        state.insideTag = result.insideTag
        state.currentFormat = result.currentFormat
        return ThinkExtractResult(result.visible, result.thinking)
    }

    /** Flush any residual think-tag buffer at stream end; returns the buffered string. */
    private fun flushThinkTags(state: ThinkTagState): String? {
        if (state.buffer.isEmpty()) return null
        val remaining = state.buffer.toString()
        state.buffer = StringBuilder()
        return remaining
    }

    // MARK: - Codex image generation (gpt-image-2)

    /**
     * [T-codex-gpt-image2-oauth-android] Build the Codex image_generation
     * request body. The wire model is gpt-5.5 (the Codex backend invokes the
     * underlying gpt-image-2 via the built-in image_generation tool); the user
     * turn is the fixed "Use the image generation tool to create: <prompt>"
     * instruction. The <prompt> is the latest user text — plain string content
     * or the concatenated text parts of the last user message.
     */
    private fun detectImageMime(data: ByteArray): String {
        if (data.size < 4) return "image/png"
        val b = data.map { it.toInt() and 0xFF }
        return when {
            b[0] == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47 -> "image/png"
            b[0] == 0xFF && b[1] == 0xD8 -> "image/jpeg"
            b[0] == 0x52 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x46 -> "image/webp" // RIFF (WebP)
            b[0] == 0x47 && b[1] == 0x49 && b[2] == 0x46 -> "image/gif"
            else -> "image/png"
        }
    }

    // MARK: - Responses API (Codex OAuth)

    /**
     * Build request body for the Responses API format (used by Codex OAuth).
     * Uses `input` instead of `messages`, `instructions` instead of system prompt.
     */
    /**
     * [T-android-responses-toplevel-images] Encode one image as a Responses-API
     * content block, or as the no-vision text placeholder when the target model
     * cannot see pixels.
     *
     * Extracted so the two Responses call sites (structured `contentParts`
     * messages and legacy top-level `imageParts` messages) cannot drift apart —
     * the drift is exactly what produced the silent drop this fixes. Note the
     * Responses shape differs from Chat Completions: `image_url` is a bare
     * STRING here, not a `{"url": …}` object.
     */
    private fun responsesImageBlock(
        data: ByteArray,
        mimeType: String,
        supportsImages: Boolean,
        noVisionPlaceholder: String?,
    ): JSONObject = if (supportsImages) {
        // T-imgsize + [T-android-image-upload-format]: provider-boundary
        // format, budget and MIME.
        val upload = com.openminis.app.provider.ImageBudget.prepareForUpload(data, mimeType)
        if (upload != null) JSONObject().apply {
            put("type", "input_image")
            put("image_url", upload.dataUrl())
        } else JSONObject().apply {
            put("type", "input_text")
            put("text", com.openminis.app.provider.ImageBudget.UNSENDABLE_IMAGE_PLACEHOLDER)
        }
    } else {
        JSONObject().apply {
            put("type", "input_text")
            put(
                "text",
                noVisionPlaceholder
                    ?: "[Image attached but this model does not support vision input]",
            )
        }
    }

    // `internal` for the same reason as [buildRequestBody]: the tool-result-image
    // regression is asserted against the constructed JSON directly.
    internal fun buildResponsesAPIBody(
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        stream: Boolean,
        /**
         * [T-android-responses-toplevel-images] Images passed as the top-level
         * argument rather than on `msg.contentParts`, attached to the LAST user
         * message — the same contract [buildRequestBody] implements.
         *
         * This parameter did not exist, and that was a silent data loss: every
         * caller that supplies images this way (minis-model-use's `image_url`
         * blocks, VisionGroupResolver.describeOnce, any direct
         * sendMessage(imageParts=…)) had its pixels dropped on the floor the
         * moment the provider was on the Responses path, with no error. The
         * user-visible symptom was a vision model replying "no image was
         * provided" — reported against a Vision Group whose describing model
         * ran on Responses.
         */
        imageParts: List<LLMMessage.ImagePart> = emptyList(),
        tools: List<AgentToolDefinition> = emptyList(),
        thinkingLevel: ThinkingLevel = ThinkingLevel.OFF,
    ): JSONObject {
        // T264: same vision-capability gate as buildRequestBody. Responses API
        // path (Codex OAuth) is currently always wired to a vision-capable
        // GPT-5.x so this branch is defensive rather than load-bearing, but
        // keeping the two paths symmetric prevents future regressions when
        // a non-vision model gets routed through Responses (e.g. via
        // forceResponsesAPI on a custom provider).
        val supportsImages = "image" in (model.inputModalities ?: emptyList())
        // Defense-in-depth: strip orphan tool_use/tool_result pairing before
        // serialization (same rationale as buildRequestBody — the Responses
        // API rejects an unanswered function_call and a function_call_output
        // with an unknown call_id). Sanitize BEFORE deriving the prompt cache
        // key so the key reflects the payload that actually goes on the wire.
        // [fix/subagent-11148-id-mismatch] Same id normalization as the Chat
        // builder — see normalizeToolPairing().
        val sanitizedMessages = normalizeToolPairing(messages) { detail ->
            android.util.Log.i("OpenAIProvider", detail)
        }
        val body = JSONObject()
        body.put("model", model.id)
        body.put("stream", stream)
        // [T-android-xai-priority] xAI documents service_tier for both text
        // inference endpoints. xAI currently always resolves to the Chat
        // Completions path (forceChatCompletions), so this is belt-and-braces
        // — but keeping the two builders in step means a future routing change
        // does not silently drop the user's Fast Mode choice.
        resolvedServiceTier()?.let { body.put("service_tier", it) }
        body.put("store", false)
        body.put("parallel_tool_calls", true)
        // Stable per-conversation cache key so the Responses API can hit prompt
        // cache across turns. Codex CLI sets this to its conversation_id; at
        // this layer we don't have one, so we hash the first user message —
        // re-sent verbatim every turn of the same chat → stable across turns,
        // distinct between chats. iOS does the same in
        // OpenAIAgentProvider.swift:325 + derivePromptCacheKey() at line 515.
        // Without this, each turn was treated as a separate prompt by the
        // Responses-API cache regardless of how byte-stable the prefix was —
        // that's the missing piece between Android (~70%) and iOS (90%+) on
        // the Codex OAuth / forceResponsesAPI path.
        body.put("prompt_cache_key", derivePromptCacheKey(sanitizedMessages))
        // T-responses-include: `include: ["reasoning.encrypted_content"]` is a
        // ChatGPT-backend-only field. Third-party Responses-API-compatible
        // proxies (non-OpenAI) don't recognize it and reject the request with
        // 400. Mirrors iOS OpenAIAgentProvider.swift:404 which gates this
        // strictly behind isCodexOAuth. OpenAI's first-party Responses API
        // also accepts the field, so we keep it on for OAuth (Codex) only —
        // the encrypted reasoning content is what lets the ChatGPT backend
        // Thinking level → Responses API `reasoning.effort`. Mirrors iOS
        // OpenAIAgentProvider.swift:327-338. Pre-T119 this was hardcoded to
        // "low" regardless of the user's setting, so toggling Thinking
        // High/Medium/Off had no effect on GPT-5.x via the Responses path.
        // - When the user has thinking enabled → map their level to the
        //   matching effort string.
        // - Else → omit the field so the upstream applies its own default.
        // [T-android-codex-thinking-summary] `summary: "auto"` opts in to
        // streaming the human-readable reasoning SUMMARY (delivered as
        // `response.reasoning_summary_text.delta` SSE events with non-empty
        // `delta`). Without it the Responses API / Codex backend returns ONLY
        // `encrypted_content` — the reasoning deltas arrive empty, so the
        // Thinking region never renders even though the model reasoned (token
        // usage shows it did). This was the Codex-OAuth "thinking on but UI
        // shows nothing" bug (user report). Mirrors iOS OpenAIAgentProvider.swift:415
        // (`["effort": effort, "summary": "auto"]`). OpenAI ignores the variant
        // it doesn't support and falls back to an auto-equivalent, so it's safe
        // on every Responses-flavor endpoint.
        // [T-android-xhigh-effort-clamp] Also clamp on the Responses API path:
        // the reasoning.effort field is the same name/values as Chat Completions
        // and would send xhigh too. MiMo-2.5/Agnes normally use Chat Completions
        // (the reported 400/422), but a user could flip useResponsesAPI on, so
        // guard it here as well — only xhigh for those two families is affected.
        // [T-android-thinking-level-arch] `thinkingLevel` is already clamped by
        // LLMProvider.streamMessage/sendMessage before reaching here.
        val effort = if (thinkingLevel.isEnabled) {
            mapThinkingLevelToResponsesEffort(thinkingLevel)?.let { clampEffortForModel(it) }
        } else null
        when {
            // [T-android-mistral-reasoning-422] Mistral rejects the reasoning
            // request parameter outright (`422 extra_forbidden body.reasoning`,
            // GH OpenMinis#87). The gate added alongside injectThinkingParams
            // covers only the Chat Completions path; this builder is a SECOND,
            // independent injection site that a Mistral instance with
            // useResponsesAPI enabled reaches ungated. For Mistral the answer to
            // "should any thinking field be sent" is NEVER, on every request
            // path — so suppress the whole block. Must stay FIRST so it wins over
            // the isOAuth fallback below.
            isMistral -> {}
            effort != null -> body.put(
                "reasoning",
                JSONObject().put("effort", effort).put("summary", "auto"),
            )
            // [T-thinking-off-explicit] Thinking OFF on a reasoning-capable
            // model: send the explicit off tier instead of omitting `reasoning`
            // — omission lets the vendor default kick in. Same ALLOWLIST as the
            // Chat path (official OpenAI → "none", Volcano Ark → "minimal");
            // vendors with undocumented off semantics keep the historical
            // omission. No summary/include: nothing should stream back.
            // Mirrors iOS OpenAIAgentProvider ff60c818's Responses off branch.
            !thinkingLevel.isEnabled && model.supportsReasoning == true &&
                !model.id.lowercase().let { it.contains("mimo") || it.contains("agnes") } -> {
                explicitOffEffort()?.let { offEffort ->
                    // [OpenMinis#377] Clamp the off tier onto what this model
                    // accepts. explicitOffEffort() answers "which vendor is
                    // this" (official OpenAI → "none") and never "what does
                    // this model take" — so gpt-6-astra, which declares
                    // [low…max] and rejects "none", got HTTP 400
                    // invalid_request_error on every compaction, including all
                    // four halving retries. The enabled branch above has always
                    // clamped; this one did not.
                    val safe = ThinkingRuleResolver.clampOffEffort(
                        offEffort,
                        model.reasoningEffortValues,
                    )
                    body.put("reasoning", JSONObject().put("effort", safe))
                }
            }
        }

        // [T-responses-max-output-tokens] The builder received maxTokens but
        // never wrote it into the body, so Responses-flavor vendors fell back
        // to their (often tiny) defaults and truncated. Same guard as iOS
        // 637cd890/5f148144: maxTokens > 0. Also defense-in-depth clamp so an
        // out-of-band over-range value can't 400.
        val safeMaxTokens = clampOutboundMaxTokens(maxTokens, effectiveMaxOutputTokens(model))
        if (safeMaxTokens > 0) {
            body.put("max_output_tokens", safeMaxTokens)
        }

        // [T-codex-fast-mode] Fast tier injection (mirrors iOS fb671083 +
        // 838ba929). Wire value verified against openai/codex source
        // (codex-rs/protocol config_types.rs): ServiceTier::Fast sends
        // service_tier="priority" — "fast" is only the UI name. Gate is
        // toggle + gpt-family model only: this builder IS the Responses
        // path, and Responses relays (e.g. sub2api) normalize/pass the tier
        // through. Ineligible upstreams ignore the
        // field or silently downgrade (receipt visible via the
        // response.completed service_tier log).
        //
        // [T-android-xai-priority] Guarded on the key being absent so this
        // cannot clobber a per-instance tier set above. The two gates are
        // disjoint today (that toggle is xAI-only, this one gpt-only, and xAI
        // never reaches this builder), so the guard changes no current
        // behaviour — it just means neither feature can silently overwrite the
        // other if either's routing widens later. Both want the same value
        // anyway, so "first writer wins" loses nothing.
        //
        // [T-speed-tier] Three tiers now: STANDARD omits the key, FAST sends
        // "priority", ULTRAFAST sends "ultrafast" — but only for an allow-listed
        // model (SpeedTiers.supportsUltrafast); on any other model a stored
        // Ultrafast choice falls back to "priority" so a request never carries a
        // tier its model is not known to take.
        if (!body.has("service_tier") && model.id.contains("gpt", ignoreCase = true)) {
            com.openminis.app.data.SpeedTiers
                .effective(com.openminis.app.data.FastModePrefs.tier(), model)
                .wireValue
                ?.let { body.put("service_tier", it) }
        }
        // [T-android-ultrafast-align] Say so when Ultrafast was chosen but is not
        // what this model / account supports (iOS ultrafastUnsupportedNote).
        com.openminis.app.data.SpeedTiers
            .ultrafastUnsupportedNote(com.openminis.app.data.FastModePrefs.tier(), model)
            ?.let { com.openminis.app.logging.AppLogger.info("OpenAIProvider", "[SpeedTier] $it") }

        if (systemPrompt != null) {
            body.put("instructions", systemPrompt)
        }

        // Tools — flat shape required by Responses API ({type, name, description,
        // parameters}), distinct from Chat Completions' wrapped {type, function:{...}}.
        // Until this branch existed, Responses-API requests went out with no `tools`
        // field at all, so the model invented its own <tool_call>{...} text format.
        if (tools.isNotEmpty()) {
            val toolsArray = JSONArray()
            for (tool in tools) {
                toolsArray.put(tool.toResponsesAPIJson())
            }
            body.put("tools", toolsArray)
            body.put("tool_choice", "auto")
        }

        // Mirrors iOS convertMessagesResponsesAPI (OpenAIAgentProvider.swift:895):
        // structured content parts become typed input items — function_call /
        // function_call_output — instead of free-text role/content pairs.
        val input = JSONArray()
        for (msg in sanitizedMessages) {
            if (msg.contentParts.isNotEmpty()) {
                when (msg.role) {
                    LLMMessage.Role.ASSISTANT -> {
                        val textParts = msg.contentParts.filterIsInstance<AgentContentPart.Text>()
                        if (textParts.isNotEmpty()) {
                            val text = textParts.joinToString("") { it.text }
                            if (text.isNotEmpty()) {
                                input.put(JSONObject().apply {
                                    put("role", "assistant")
                                    put("content", text)
                                })
                            }
                        }
                        for (tu in msg.contentParts.filterIsInstance<AgentContentPart.ToolUse>()) {
                            val (callId, fcId) = splitResponsesAPIIds(tu.id)
                            val safeCallId = capResponsesId(callId)
                            // Responses API requires both `id` (fc_…) and `call_id` (call_…).
                            // When the message was synthesized outside a Responses round-trip
                            // (e.g. injected from Chat Completions history) the fcId is null —
                            // generate a deterministic synthetic so the API still accepts it.
                            val safeFcId = fcId?.let { capResponsesId(it) }
                                ?: "fc_syn_${safeCallId.takeLast(24)}"
                            input.put(JSONObject().apply {
                                put("type", "function_call")
                                put("id", safeFcId)
                                put("call_id", safeCallId)
                                put("name", tu.name)
                                put("arguments", tu.input.toString())
                            })
                        }
                    }
                    LLMMessage.Role.USER -> {
                        // [T-android-responses-toolresult-image-split] Every
                        // function_call_output first, image carriers AFTER the
                        // whole run — the Responses twin of
                        // T-android-parallel-toolresult-image-split (030d059cb),
                        // which fixed only the Chat Completions branch.
                        //
                        // Emitting a result's carrier right after its output put
                        // a `user` item BETWEEN parallel outputs:
                        //   function_call        call_00 (read_image)
                        //   function_call        call_01 (shell_execute)
                        //   function_call_output call_00
                        //   user  [Image returned by read_image]   <-- splits the run
                        //   function_call_output call_01
                        // and DeepSeek's /v1/responses rejected the request with
                        // `[400] No tool output found for tool call call_01_…`
                        // (field report: deepseek-flash, a read_image run in
                        // parallel with a shell command). One call never splits
                        // anything, which is why single read_image turns worked.
                        val imageCarriers = mutableListOf<JSONObject>()
                        for (tr in msg.contentParts.filterIsInstance<AgentContentPart.ToolResult>()) {
                            val (callId, _) = splitResponsesAPIIds(tr.id)
                            input.put(JSONObject().apply {
                                put("type", "function_call_output")
                                put("call_id", capResponsesId(callId))
                                put("output", tr.content)
                            })
                            // [T-android-toolresult-image-dropped] Same defect as the
                            // Chat Completions branch: function_call_output takes a
                            // string `output`, so read_image's pixels had nowhere to
                            // go and were silently dropped. Emit them as a following
                            // user turn carrying an input_image block.
                            val trBytes = tr.imageData
                            if (trBytes != null && trBytes.isNotEmpty() && supportsImages) {
                                imageCarriers.add(JSONObject().apply {
                                    put("role", "user")
                                    put("content", JSONArray().apply {
                                        put(JSONObject().apply {
                                            put("type", "input_text")
                                            put("text", "[Image returned by ${tr.name}]")
                                        })
                                        put(
                                            responsesImageBlock(
                                                trBytes,
                                                tr.imageMimeType ?: "image/jpeg",
                                                supportsImages,
                                                null,
                                            ),
                                        )
                                    })
                                })
                            }
                        }
                        // Carriers go here — after EVERY function_call_output, so
                        // the outputs answering the parallel calls stay contiguous.
                        for (carrier in imageCarriers) input.put(carrier)
                        // T132: emit text + input_image content for the user
                        // turn so vision-capable Responses-API models actually
                        // see the bytes. Without the input_image branch the
                        // outer `content` was a flat concatenated string and
                        // image bytes never reached the wire (the textual
                        // [attached image: …] caption was the only hint, and
                        // the model fell back to read_image / shell_execute
                        // groping for a path it could see). Mirrors iOS
                        // convertMessagesResponsesAPI's image handling.
                        val textParts = msg.contentParts.filterIsInstance<AgentContentPart.Text>()
                        val imgParts = msg.contentParts.filterIsInstance<AgentContentPart.ImageData>()
                        if (imgParts.isNotEmpty()) {
                            val contentArray = JSONArray()
                            for (part in msg.contentParts) {
                                when (part) {
                                    is AgentContentPart.Text -> {
                                        if (part.text.isNotEmpty()) {
                                            contentArray.put(JSONObject().apply {
                                                put("type", "input_text")
                                                put("text", part.text)
                                            })
                                        }
                                    }
                                    is AgentContentPart.ImageData -> {
                                        if (supportsImages) {
                                            // T-imgsize + [T-android-image-upload-format]:
                                            // backstop for the Responses API path.
                                            val upload = com.openminis.app.provider.ImageBudget.prepareForUpload(part.data, part.mimeType)
                                            contentArray.put(
                                                if (upload != null) JSONObject().apply {
                                                    put("type", "input_image")
                                                    // Responses API takes image_url
                                                    // as a *string*, not the
                                                    // {"url":...} object shape used
                                                    // by Chat Completions.
                                                    put("image_url", upload.dataUrl())
                                                } else JSONObject().apply {
                                                    put("type", "input_text")
                                                    put("text", com.openminis.app.provider.ImageBudget.UNSENDABLE_IMAGE_PLACEHOLDER)
                                                },
                                            )
                                        } else {
                                            // T264: target model has no vision modality —
                                            // emit a text placeholder. [T-android-vision-group
                                            // / GH#182] Vision-Group read_image hint when
                                            // seeded (carries the path); else the historical
                                            // literal. Note: Responses API uses "input_text"
                                            // type (vs "text" on Chat Completions).
                                            contentArray.put(JSONObject().apply {
                                                put("type", "input_text")
                                                put("text", part.noVisionPlaceholder
                                                    ?: "[Image attached but this model does not support vision input]")
                                            })
                                        }
                                    }
                                    // [T-android-responses-toplevel-images]
                                    // ToolUse/ToolResult are handled above for
                                    // this role and legitimately don't belong
                                    // in the content array. Anything else is a
                                    // part type this converter has never been
                                    // taught to encode — the failure mode being
                                    // fixed here (content dropped with no error
                                    // and no log) is exactly what that produces,
                                    // so make it visible rather than silent.
                                    is AgentContentPart.ToolUse,
                                    is AgentContentPart.ToolResult -> Unit
                                    else -> com.openminis.app.logging.AppLogger.error(
                                        "OpenAIProvider",
                                        "[responses] DROPPED unconvertible content part " +
                                            "${part.javaClass.simpleName} on role=user — it will NOT " +
                                            "reach the model. Add an encoding branch for it.",
                                    )
                                }
                            }
                            // [T-android-responses-toplevel-images] Top-level
                            // images belong on this same turn.
                            if (attachTopLevelImages) {
                                for (p in imageParts) {
                                    contentArray.put(
                                        responsesImageBlock(p.data, p.mimeType, supportsImages, p.noVisionPlaceholder),
                                    )
                                }
                            }
                            input.put(JSONObject().apply {
                                put("role", "user")
                                put("content", contentArray)
                            })
                        } else if (attachTopLevelImages) {
                            // [T-android-responses-toplevel-images] Structured
                            // message with no ImageData parts, but images were
                            // supplied top-level (minis-model-use / Vision
                            // Group). Previously this fell into the text-only
                            // branch below and the pixels vanished.
                            val contentArray = JSONArray()
                            val text = textParts.joinToString("") { it.text }
                            if (text.isNotEmpty()) {
                                contentArray.put(JSONObject().apply {
                                    put("type", "input_text")
                                    put("text", text)
                                })
                            }
                            for (p in imageParts) {
                                contentArray.put(
                                    responsesImageBlock(p.data, p.mimeType, supportsImages, p.noVisionPlaceholder),
                                )
                            }
                            input.put(JSONObject().apply {
                                put("role", "user")
                                put("content", contentArray)
                            })
                        } else if (textParts.isNotEmpty()) {
                            input.put(JSONObject().apply {
                                put("role", "user")
                                put("content", textParts.joinToString("") { it.text })
                            })
                        }
                    }
                    else -> {
                        input.put(JSONObject().apply {
                            put("role", msg.role.value)
                            put("content", msg.content)
                        })
                    }
                }
            } else if (msg.audioParts.isNotEmpty()) {
                // [GH#67] Legacy (non-contentParts) message carrying audio —
                // the minis-model-use path. The Responses API keeps the SAME
                // nested input_audio shape as Chat Completions ({data,
                // format}), unlike input_image which flattens image_url to a
                // string. Text rides along as input_text.
                val contentArray = JSONArray()
                for (audio in msg.audioParts) {
                    contentArray.put(JSONObject().apply {
                        put("type", "input_audio")
                        put("input_audio", JSONObject().apply {
                            put("data", audio.base64Data)
                            put("format", audio.format)
                        })
                    })
                }
                if (msg.content.isNotEmpty()) {
                    contentArray.put(JSONObject().apply {
                        put("type", "input_text")
                        put("text", msg.content)
                    })
                }
                // [T-android-responses-toplevel-images] An audio-carrying turn
                // can also carry images.
                if (attachTopLevelImages) {
                    for (p in imageParts) {
                        contentArray.put(
                            responsesImageBlock(p.data, p.mimeType, supportsImages, p.noVisionPlaceholder),
                        )
                    }
                }
                input.put(JSONObject().apply {
                    put("role", msg.role.value)
                    put("content", contentArray)
                })
            } else if (attachTopLevelImages) {
                // [T-android-responses-toplevel-images] THE reported bug's path.
                // A plain (contentParts-free) user message plus top-level
                // images — what VisionGroupResolver.describeOnce and
                // minis-model-use's image_url blocks produce. This builder had
                // no imageParts parameter at all, so the message was emitted as
                // a bare text string and the pixels never reached the wire. The
                // vision model then answered "no image was provided", with no
                // error anywhere to explain it.
                val contentArray = JSONArray()
                if (msg.content.isNotEmpty()) {
                    contentArray.put(JSONObject().apply {
                        put("type", "input_text")
                        put("text", msg.content)
                    })
                }
                for (p in imageParts) {
                    contentArray.put(
                        responsesImageBlock(p.data, p.mimeType, supportsImages, p.noVisionPlaceholder),
                    )
                }
                input.put(JSONObject().apply {
                    put("role", msg.role.value)
                    put("content", contentArray)
                })
            } else {
                input.put(JSONObject().apply {
                    put("role", msg.role.value)
                    put("content", msg.content)
                })
            }
        }
        // [T-android-responses-orphan-tool-output] Last gate on the tool
        // pairing, over the ids this request actually carries (split on "|"
        // and capped). Without it a stranded or duplicated tool result 400s
        // every send until the chat is cleared. See ResponsesToolPairing.
        val paired = ResponsesToolPairing.sanitize(input)
        if (paired.changed) {
            android.util.Log.w(
                "OpenAIProvider",
                "[sanitize-responses] repaired outgoing tool pairing: " +
                    "droppedOrphanOutputs=${paired.droppedOrphanOutputs} " +
                    "droppedDuplicateOutputs=${paired.droppedDuplicateOutputs} " +
                    "placeholderCalls=${paired.placeholderCalls} items=${input.length()}",
            )
        }
        body.put("input", paired.items)

        // [T-android-model-custom-params] buildResponsesAPIBody takes no
        // temperature parameter (no caller supplies one on this path), so there
        // is no "caller forced a value" case to defer to — pass null.
        mergeModelOverridesBody(body, explicitTemperature = null)

        // [T-android-model-use-passthrough-mode GH#72] Same verbatim merge as the
        // chat-completions builder. Skipped for Codex OAuth inside mergeChatExtraBody.
        mergeChatExtraBody(body)

        return body
    }

    /**
     * Combine Responses-API call_id + item_id into a single string the agent loop
     * can carry through tool_use/tool_result blocks. The next request splits it
     * back apart so the API sees the original ids verbatim.
     */
    private fun combineResponsesAPIIds(callId: String, fcId: String): String =
        if (fcId.isEmpty()) callId else "$callId|$fcId"

    private fun splitResponsesAPIIds(combined: String): Pair<String, String?> {
        val sep = combined.indexOf('|')
        return if (sep < 0) combined to null
        else combined.substring(0, sep) to combined.substring(sep + 1)
    }

    /** Responses-API ids must be ≤64 chars; truncate defensively to avoid 400s. */
    private fun capResponsesId(id: String): String =
        if (id.length <= 64) id else id.substring(0, 64)

    /**
     * Derives a stable per-conversation `prompt_cache_key` for the Responses
     * API. Mirrors iOS derivePromptCacheKey (OpenAIAgentProvider.swift:515).
     * The first user message is re-sent verbatim on every turn → its hash is
     * stable across turns within the same chat, distinct between chats.
     * Falls back to a random UUID when there is no user text yet (first
     * turn with attachments-only input, etc.).
     */
    private fun derivePromptCacheKey(messages: List<LLMMessage>): String {
        for (msg in messages) {
            if (msg.role != LLMMessage.Role.USER) continue
            val text = msg.contentParts
                .filterIsInstance<AgentContentPart.Text>()
                .joinToString("") { it.text }
                .ifEmpty { msg.content }
            if (text.isNotEmpty()) {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.toByteArray(Charsets.UTF_8))
                val hex = digest.joinToString("") { "%02x".format(it) }
                return "minis-${hex.take(32)}"
            }
        }
        return "minis-${java.util.UUID.randomUUID().toString().lowercase()}"
    }

    /**
     * Map ThinkingLevel → Responses API `reasoning.effort` string. Mirrors
     * iOS reasoningEffort(for:level:) (OpenAIAgentProvider.swift:531).
     * Returns null when the level is OFF — caller decides whether to omit
     * the `reasoning` field entirely or fall back to "low" (Codex requires it).
     */
    private fun mapThinkingLevelToResponsesEffort(level: ThinkingLevel): String? = when (level) {
        ThinkingLevel.OFF -> null
        ThinkingLevel.LOW -> "low"
        ThinkingLevel.MEDIUM -> "medium"
        ThinkingLevel.HIGH -> "high"
        ThinkingLevel.XHIGH -> "xhigh"
        // [T-android-thinking-level-arch] MAX → "max"; ULTRA also → "max" —
        // the Responses/Codex endpoint rejects a literal "ultra"; ultra is a
        // client-side "Max + orchestration" concept only (mirrors iOS).
        ThinkingLevel.MAX, ThinkingLevel.ULTRA -> "max"
    }

    /**
     * Responses-API tool shape — flat {type, name, description, parameters},
     * NOT the Chat Completions wrapper {type, function:{...}}. Mirrors iOS
     * convertToolsResponsesAPI (OpenAIAgentProvider.swift:977).
     */
    private fun AgentToolDefinition.toResponsesAPIJson(): JSONObject {
        val props = JSONObject()
        for ((key, param) in parameters) {
            props.put(key, param.toJson())
        }
        val params = JSONObject().apply {
            put("type", "object")
            put("properties", props)
            if (required.isNotEmpty()) put("required", JSONArray(required))
        }
        return JSONObject().apply {
            put("type", "function")
            put("name", name)
            put("description", description)
            put("parameters", params)
        }
    }

    /** Parse usage from Responses API format. */
    private fun parseResponsesAPIUsage(usage: JSONObject): LLMUsage =
        // [T-usage-step1] Shared parser. input_tokens is the FULL input, so the
        // cached part (input_tokens_details.cached_tokens) is subtracted unless
        // that would go negative; output_tokens_details.reasoning_tokens is now
        // kept as reasoningTokens. latestContextTokens stays the full input.
        com.openminis.app.usage.ProviderUsageParser.openAIResponses(usage).toLLMUsage()

    private fun mapHttpError(statusCode: Int, body: String, retryAfterMs: Long? = null): LLMError {
        // [T-provider-verbatim-errors] The HTTP status is carried STRUCTURALLY
        // (LLMError.httpStatus), never spliced into the displayed text: the
        // banner shows the provider's own sentence, and classification reads
        // the status off the error object instead of pattern-matching digits.
        val detail = providerErrorMessage(body)
        // [T-multi-api-key] Quota classification MUST run before the 401/403/429
        // split. OpenAI reports "out of credit" as 429 + `insufficient_quota`,
        // and several relays report it as 403 or 402 — all of which the
        // status-first ladder below would file as RateLimited / InvalidApiKey.
        // RateLimited would make the routing layer *wait* on a key that will
        // never come back; QuotaExhausted tells it to swap credentials instead.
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
        if (statusCode in transientCodes) {
            // 503 with permanent failure indicators → ProviderError (trigger group fallback)
            if (statusCode == 503 && (body.contains("no_available_providers") || body.contains("model_not_found"))) {
                return LLMError.ProviderError(detail, httpStatus = statusCode)
            }
            // [OPT2-retry-after] Carry the provider's Retry-After on transient
            // 5xx bodies too (OpenRouter relays 429-style Retry-After on 503
            // overload); the retry scheduler consumes it for the countdown.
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

/**
 * [T-android-ttfb-upload-split / #188] Per-call state the streaming TTFB
 * watchdog shares with [OkHttpNetTraceListener]. Attached to the streaming
 * request as an OkHttp request tag; the listener fills it in from its
 * event callbacks (which run on OkHttp's I/O thread during `execute()`),
 * and the watchdog coroutine reads it.
 *
 * Why: the watchdog must NOT count request-body UPLOAD time against the
 * 30s time-to-first-byte budget (a 1.3MB body over a slow proxy took 24-27s,
 * leaving almost nothing for the server, so a healthy server looked like a
 * dead connection — #188). The listener signals [uploadDoneAtNanos] on
 * `requestBodyEnd`; only then does the real TTFB clock start. [connection]
 * is captured so the watchdog can evict THIS ONE physical connection on
 * timeout (never the whole pool — a sibling session's healthy connection
 * must survive).
 */
private class CallWatchState {
    /** Set by requestBodyEnd — the moment upload finished (monotonic nanos). */
    val uploadDoneAtNanos = java.util.concurrent.atomic.AtomicLong(0L)
    /** Physical connection serving this call, captured at connectionAcquired. */
    val connection = java.util.concurrent.atomic.AtomicReference<okhttp3.Connection?>(null)
}

/**
 * [T-android-openai-codex-timeout]
 * Network-leg trace listener for OpenAIProvider's OkHttpClient. Logs every
 * OkHttp call lifecycle event with timestamps so a future SocketTimeout
 * report can be triaged to a specific leg:
 *
 *   - dnsStart / dnsEnd          : was the host resolvable, how long
 *   - proxySelect{Start,End}     : which proxy (or DIRECT) routed this
 *   - connectStart / -End / -Failed : TCP connect to proxy or origin
 *   - secureConnect{Start,End}   : TLS handshake duration + cipher / alpn
 *   - connectionAcquired/Released: which physical connection served the
 *                                  call — repeated calls reusing the
 *                                  same Connection identityHash mean
 *                                  the OkHttp pool is recycling, useful
 *                                  for spotting "stale-proxy-mid-stream"
 *   - requestHeaders/BodyEnd     : when the request was fully sent
 *   - responseHeadersStart/End   : time to first server byte (the TFB
 *                                  number tells us whether the proxy
 *                                  was slow vs. the origin)
 *   - responseBodyStart/End      : SSE stream lifecycle — `End` firing
 *                                  with a SocketTimeout root cause is
 *                                  the classic "mid-stream silence" case
 *   - callFailed                 : terminal — pairs the failure to the
 *                                  earliest leg that completed cleanly
 *
 * One instance per call (the factory in OpenAIProvider). Holds a
 * monotonic start timestamp so all log lines carry a relative offset
 * from callStart.
 */
private class OkHttpNetTraceListener : EventListener() {
    private val tag = "OkHttpNetTrace"
    private val t0 = System.nanoTime()
    private fun ms(): Long = (System.nanoTime() - t0) / 1_000_000L
    private fun callTag(call: Call): String {
        val id = System.identityHashCode(call).toString(16)
        return "call#$id"
    }

    override fun callStart(call: Call) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms callStart url=${call.request().url}"
        )
    }

    override fun proxySelectStart(call: Call, url: HttpUrl) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms proxySelectStart host=${url.host}"
        )
    }

    override fun proxySelectEnd(call: Call, url: HttpUrl, proxies: List<Proxy>) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms proxySelectEnd host=${url.host} chain=${proxies.joinToString(",") { it.toString() }}"
        )
    }

    override fun dnsStart(call: Call, domainName: String) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms dnsStart host=$domainName"
        )
    }

    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms dnsEnd host=$domainName resolved=${inetAddressList.size} addrs=${inetAddressList.take(3).joinToString(",") { it.hostAddress ?: "?" }}"
        )
    }

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms connectStart target=$inetSocketAddress proxy=$proxy"
        )
    }

    override fun secureConnectStart(call: Call) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms tlsStart"
        )
    }

    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms tlsEnd version=${handshake?.tlsVersion} cipher=${handshake?.cipherSuite}"
        )
    }

    override fun connectEnd(
        call: Call,
        inetSocketAddress: InetSocketAddress,
        proxy: Proxy,
        protocol: Protocol?,
    ) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms connectEnd target=$inetSocketAddress proxy=$proxy proto=$protocol"
        )
    }

    override fun connectFailed(
        call: Call,
        inetSocketAddress: InetSocketAddress,
        proxy: Proxy,
        protocol: Protocol?,
        ioe: IOException,
    ) {
        com.openminis.app.logging.AppLogger.warning(
            tag,
            "[${callTag(call)}] +${ms()}ms connectFailed target=$inetSocketAddress proxy=$proxy proto=$protocol err=${ioe.javaClass.simpleName}:${ioe.message}"
        )
    }

    override fun connectionAcquired(call: Call, connection: Connection) {
        val conn = System.identityHashCode(connection).toString(16)
        // [T-android-ttfb-upload-split / #188] Capture the physical connection so
        // the TTFB watchdog can evict THIS ONE on timeout (targeted, never the pool).
        call.request().tag(CallWatchState::class.java)?.connection?.set(connection)
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms connectionAcquired conn#$conn route=${connection.route()} proto=${connection.protocol()}"
        )
    }

    override fun connectionReleased(call: Call, connection: Connection) {
        val conn = System.identityHashCode(connection).toString(16)
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms connectionReleased conn#$conn"
        )
    }

    override fun requestHeadersStart(call: Call) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms requestHeadersStart"
        )
    }

    override fun requestHeadersEnd(call: Call, request: Request) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms requestHeadersEnd"
        )
    }

    override fun requestBodyStart(call: Call) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms requestBodyStart"
        )
    }

    override fun requestBodyEnd(call: Call, byteCount: Long) {
        // [T-android-ttfb-upload-split / #188] Upload finished — from here the
        // real time-to-first-byte clock starts (the watchdog polls this).
        call.request().tag(CallWatchState::class.java)?.uploadDoneAtNanos?.set(System.nanoTime())
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms requestBodyEnd bytes=$byteCount"
        )
    }

    override fun responseHeadersStart(call: Call) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms responseHeadersStart (server first byte)"
        )
    }

    override fun responseHeadersEnd(call: Call, response: Response) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms responseHeadersEnd status=${response.code} proto=${response.protocol}"
        )
    }

    override fun responseBodyStart(call: Call) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms responseBodyStart"
        )
    }

    override fun responseBodyEnd(call: Call, byteCount: Long) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms responseBodyEnd bytes=$byteCount"
        )
    }

    override fun callEnd(call: Call) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms callEnd"
        )
    }

    override fun callFailed(call: Call, ioe: IOException) {
        // The most diagnostic of all: pairs the failure with whatever
        // milestone WAS reached before it. Read alongside the listener's
        // earlier lines to localize the stall.
        com.openminis.app.logging.AppLogger.warning(
            tag,
            "[${callTag(call)}] +${ms()}ms callFailed err=${ioe.javaClass.simpleName}:${ioe.message}"
        )
    }

    override fun canceled(call: Call) {
        com.openminis.app.logging.AppLogger.info(
            tag,
            "[${callTag(call)}] +${ms()}ms canceled"
        )
    }
}

/**
 * [T-length-wall-prefill] Pure decision: does this OpenAI-compatible base URL
 * accept an assistant-final prefill (continuation of a truncated reply)?
 *
 * Allowlist — official OpenAI + Azure + the known OpenAI-compatible gateways
 * (OpenRouter / DashScope / Volcengine Ark / official DeepSeek) honor a
 * trailing assistant prefill. STRICT third-party relays that require the last
 * message to be USER (tokenrhythm-class proxies) reject it with a 400, so
 * unknown bases default to NO prefill (behaviour unchanged from before).
 */
internal fun supportsPrefillForOpenAIBase(basePath: String, isAzure: Boolean): Boolean =
    isAzure ||
        basePath.lowercase().let { b ->
            b.startsWith("https://api.openai.com") ||
                b.contains("openrouter.ai") ||
                b.contains("dashscope") ||
                b.contains("volces") ||
                b.contains("ark.") ||
                b.contains("api.deepseek.com")
        }

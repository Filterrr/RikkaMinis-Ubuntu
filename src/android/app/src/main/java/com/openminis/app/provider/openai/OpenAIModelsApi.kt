package com.openminis.app.provider.openai

import android.content.Context
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.normalizeModalities
import com.openminis.app.logging.AppLogger
import com.openminis.app.provider.ModelsDevApi
import com.openminis.app.provider.ProviderModelsCache
import com.openminis.app.provider.applyUserAgentOverride
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

object OpenAIModelsApi {
    private const val TAG = "OpenAIModelsApi"
    private val client = OkHttpClient()
    private val cache = ProviderModelsCache("openai")

    // Chat-capable model prefixes (matching iOS)
    private val chatPrefixes = listOf("gpt-", "o1", "o3", "o4-", "codex-", "chatgpt-")

    // Suffixes to exclude (matching iOS)
    private val excludeSuffixes = listOf(
        "-instruct", "-realtime", "-audio", "-transcribe", "-tts", "-embedding"
    )

    /**
     * [T-android-model-refresh-visible] A model-list fetch and, when the
     * vendor's own list could not be used, why. [models] is what [fetchModels]
     * returns (the built-in list on the official endpoint, EMPTY for a custom
     * base so the caller keeps the user's entries); [error] is set for an HTTP
     * error, a body that is not a model list, a list with no models, or a
     * network failure - each of which used to be silent.
     */
    data class FetchResult(val models: List<LLMModel>, val error: String?)

    suspend fun fetchModels(
        apiKey: String,
        baseURL: String? = null,
        context: Context? = null,
        forceRefresh: Boolean = false,
        // [T-provider-custom-user-agent] Per-provider UA override; null/blank
        // keeps the default UA. Threaded from ProviderRepository.refreshModels.
        customUserAgent: String? = null,
        // [FEAT-261021-16] The instance's Settings > Network tag (prov:<id>);
        // null follows the default route.
        netTag: String? = null,
    ): List<LLMModel> = fetchModelsDetailed(apiKey, baseURL, context, forceRefresh, customUserAgent, netTag).models

    suspend fun fetchModelsDetailed(
        apiKey: String,
        baseURL: String? = null,
        context: Context? = null,
        forceRefresh: Boolean = false,
        customUserAgent: String? = null,
        netTag: String? = null,
    ): FetchResult = withContext(Dispatchers.IO) {
        val isCustomBase = baseURL != null && !isOfficialOpenAI(baseURL)
        // For third-party endpoints (vLLM, Ollama, etc.), return empty on failure
        // so the caller preserves existing models instead of replacing with built-in GPT list.
        val fallback = if (isCustomBase) emptyList() else LLMModel.allOpenAI
        fun fail(why: String) = FetchResult(fallback, why)

        val cacheKey = (baseURL ?: "") + "|" + apiKey
        val ctx = context
        if (shouldConsultCache(ctx != null, forceRefresh) && ctx != null) {
            cache.load(ctx, cacheKey)?.let { return@withContext it }
        }
        val url = buildURL(baseURL)
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            // [T-provider-custom-user-agent] models-list UA override.
            .applyUserAgentOverride(customUserAgent)
            .build()

        // A network failure still THROWS, as before: the caller's catch reports
        // it, and on the official endpoint it must not turn into the built-in
        // list replacing the user's entries.
        val (code, body) = com.openminis.app.network.NetworkHttp.client(netTag, client).newCall(request).execute().use { it.code to (it.body?.string() ?: "") }

        if (code !in 200..299) {
            if (context != null && (code == 401 || code == 403)) {
                cache.invalidate(context, cacheKey)
            }
            return@withContext fail("HTTP $code: ${errorSnippet(body)}")
        }

        val data = modelArray(body)
            ?: return@withContext fail("the response is not a model list: ${errorSnippet(body)}")
        val models = try {
            val parsed = mutableListOf<LLMModel>()
            for (i in 0 until data.length()) {
                // An entry may be an object or a bare id string; the id may sit
                // under `id`, `model`, `model_id` or `name` (gateways differ).
                val raw = data.opt(i)
                val obj = raw as? JSONObject ?: JSONObject().put("id", raw?.toString() ?: "")
                val id = listOf("id", "model", "model_id", "name")
                    .firstNotNullOfOrNull { k -> obj.optString(k, "").trim().takeIf { it.isNotEmpty() } }
                    ?: continue

                // Only filter by chat prefixes for official OpenAI endpoints;
                // custom endpoints (vLLM, Ollama) may serve any model ID.
                if (!isCustomBase) {
                    if (!chatPrefixes.any { id.startsWith(it) }) continue
                    if (excludeSuffixes.any { id.contains(it) }) continue
                    if (id.contains(":ft-")) continue
                }

                val displayName = (if (obj.optString("name", "") == id) "" else obj.optString("name", "")).ifBlank { LLMModel.modelDisplayName(id) }
                // Third-party gateways (vLLM, OpenRouter-compat proxies) often
                // report per-model modalities under `architecture.{input,output}_modalities`
                // the same way OpenRouter does — pick them up so vision/audio
                // models are routable without waiting for models.dev enrichment.
                val arch = obj.optJSONObject("architecture")
                // OpenAI / OpenRouter return modalities as `image_input` / `text_output` with
                // suffixes; the rest of the codebase (models.dev, capability fragments,
                // ModelEntryDetailScreen toggles) uses the bare form. Normalize at the parse
                // boundary so persisted overrides round-trip correctly through the toggles.
                val inputModalities = arch?.optJSONArray("input_modalities")?.toStringList().normalizeModalities()
                val outputModalities = arch?.optJSONArray("output_modalities")?.toStringList().normalizeModalities()

                // T119: known reasoning families (GPT-5.x, o-series, Codex
                // Mini) get supportsReasoning pre-set to true so the
                // Thinking pill enables before models.dev enrichment lands
                // — for brand-new ids (e.g. gpt-5.5) the catalog rarely has
                // the `reasoning` flag yet, and without this the pill
                // stays disabled.
                //
                // `gpt-6` is anchored alongside `gpt-5` for exactly the reason
                // 9938d0686 anchored gpt-5 in the first place, one generation
                // later: the Codex OAuth path stamps gpt-6-astra from its static
                // list, but an API-key instance discovering it through
                // /v1/models had no Thinking pill until models.dev catalogued
                // the id.
                val idLower = id.lowercase()
                val knownReasoning = idLower.startsWith("gpt-5") ||
                    idLower.startsWith("gpt-6") ||
                    idLower.startsWith("o1") ||
                    idLower.startsWith("o3") ||
                    idLower.startsWith("o4") ||
                    idLower.contains("codex")

                // [OpenMinis#438] A gateway that reports its own limits is the
                // authority on them; enrichModels below (and any later
                // re-enrichment) only fills what it left out.
                val (reportedContext, reportedOutput) = reportedLimits(obj)
                parsed.add(
                    LLMModel(
                        id = id,
                        displayName = displayName,
                        provider = if (isCustomBase) "Custom" else "OpenAI",
                        contextWindow = reportedContext,
                        maxOutputTokens = reportedOutput,
                        limitsReportedByEndpoint = if (reportedContext != null || reportedOutput != null) true else null,
                        inputModalities = inputModalities,
                        outputModalities = outputModalities,
                        supportsReasoning = if (knownReasoning) true else null,
                    )
                )
            }
            if (parsed.isEmpty()) return@withContext fail("the provider listed no models")
            ModelsDevApi.enrichModels(parsed)
        } catch (e: Exception) {
            return@withContext fail("could not read the model list: ${e.message ?: e.javaClass.simpleName}")
        }

        if (context != null) cache.save(context, cacheKey, models)
        FetchResult(models, null)
    }

    /**
     * [OpenMinis#438] The context window and output limit a /models entry
     * reports about itself, each null when absent. Read in order: top-level
     * `context_length` / `context_window` / `contextWindow` /
     * `max_context_length`, then `limit.context`, then OpenRouter-style
     * `top_provider.context_length`; output likewise from `max_output_tokens`
     * / `maxOutputTokens` / `max_completion_tokens`, `limit.output`,
     * `top_provider.max_completion_tokens`. Numbers and numeric strings are
     * accepted; zero, negative, non-numeric or boolean values count as absent.
     * Same rule as iOS ModelListParsing.reportedLimits.
     */
    internal fun reportedLimits(obj: JSONObject): Pair<Int?, Int?> {
        val limit = obj.optJSONObject("limit")
        val top = obj.optJSONObject("top_provider")
        val context = listOf("context_length", "context_window", "contextWindow", "max_context_length")
            .firstNotNullOfOrNull { positiveInt(obj.opt(it)) }
            ?: positiveInt(limit?.opt("context"))
            ?: positiveInt(top?.opt("context_length"))
        val output = listOf("max_output_tokens", "maxOutputTokens", "max_completion_tokens")
            .firstNotNullOfOrNull { positiveInt(obj.opt(it)) }
            ?: positiveInt(limit?.opt("output"))
            ?: positiveInt(top?.opt("max_completion_tokens"))
        return context to output
    }

    private fun positiveInt(raw: Any?): Int? {
        val value: Long? = when (raw) {
            is Boolean -> null
            is Number -> raw.toDouble().takeIf { it.isFinite() && it >= 1 && it < Int.MAX_VALUE.toDouble() }?.toLong()
            is String -> raw.trim().toLongOrNull()
            else -> null
        }
        return value?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
    }

    /**
     * [T-android-model-refresh-visible] The model array of a /models body, in
     * the shapes OpenAI-compatible gateways actually send: `{"data":[...]}`
     * (standard), `{"models":[...]}`, `{"items"|"results"|"result":[...]}`,
     * `{"data":{"models"|"data":[...]}}`, or a bare `[...]`. Null when the body
     * holds none of them (an error object in a 200, HTML, empty).
     */
    internal fun modelArray(body: String): JSONArray? {
        val text = body.trim()
        if (text.startsWith("[")) return runCatching { JSONArray(text) }.getOrNull()
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val keys = listOf("data", "models", "items", "results", "result")
        for (k in keys) json.optJSONArray(k)?.let { return it }
        for (k in keys) {
            val inner = json.optJSONObject(k) ?: continue
            for (k2 in keys) inner.optJSONArray(k2)?.let { return it }
        }
        return null
    }

    /** First 200 characters of an error body, single line, for a visible message. */
    internal fun errorSnippet(body: String): String {
        val json = runCatching { JSONObject(body.trim()) }.getOrNull()
        val message = json?.optJSONObject("error")?.optString("message", "")?.takeIf { it.isNotBlank() }
            ?: json?.optString("message", "")?.takeIf { it.isNotBlank() }
            ?: json?.optString("error", "")?.takeIf { it.isNotBlank() && !it.startsWith("{") }
        return (message ?: body).replace(Regex("\\s+"), " ").trim().take(200).ifEmpty { "(empty body)" }
    }

    private fun JSONArray.toStringList(): List<String> {
        val out = ArrayList<String>(length())
        for (i in 0 until length()) {
            val s = optString(i, "")
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    /** Check if a base URL points to official OpenAI endpoints. */
    private fun isOfficialOpenAI(baseURL: String): Boolean {
        val lower = baseURL.lowercase()
        return lower.contains("api.openai.com") || lower.contains("chatgpt.com")
    }

    /**
     * Pure decision for whether the 7-day [`ProviderModelsCache`] should be
     * consulted before issuing a live HTTP fetch. A brand-new provider must
     * NOT re-use a stale cache row for the same URL+key, so callers that just
     * added a provider pass `forceRefresh=true` to bypass the cache and
     * re-validate against the live /models endpoint.
     *
     * Extracted out of [fetchModels] so this contract is JVM-testable without
     * an Android `Context`/`SharedPreferences` runtime (the surrounding cache
     * [ProviderModelsCache] API itself needs an Android `Context`).
     */
    internal fun shouldConsultCache(hasContext: Boolean, forceRefresh: Boolean): Boolean =
        hasContext && !forceRefresh

    private fun buildURL(baseURL: String?): String {
        if (baseURL == null) return "https://api.openai.com/v1/models"
        // baseURL is ProviderConfig.effectiveBaseURL — it already has /v1 iff the
        // appendV1Suffix toggle is on. Only append /models; never force /v1, or the
        // toggle is overridden and services without /v1 return 404.
        val base = baseURL.trimEnd('/')
        return "$base/models"
    }
}

package com.openminis.app.data.model

import androidx.compose.runtime.Stable
import com.openminis.app.provider.workbuddy.WorkBuddyConstants
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.util.UUID

@Serializable
enum class ProviderType(val displayName: String) {
    anthropic("Anthropic"),
    gemini("Google Gemini"),
    openAI("OpenAI"),
    openRouter("OpenRouter"),
    xAI("xAI (Grok)"),
    // [T-kimi-oauth] Kimi Code (Coding Plan) — RFC 8628 device-code OAuth,
    // OpenAI-compatible upstream at api.kimi.com/coding/v1. DB round-trip is
    // name-based (ProviderCredential.valueOf), so appending is migration-safe.
    kimiCode("Kimi Code"),
    // [T-antigravity-oauth] Google Antigravity — OAuth2 (loopback redirect,
    // port 51121) via AntigravityOAuth, upstream protocol ported 1:1 from
    // CLIProxyAPI internal/auth/antigravity. Appended last: name-based
    // (de)serialization keeps existing persisted configs intact.
    antigravity("Antigravity"),
    // [T-workbuddy-oauth] Tencent CodeBuddy / WorkBuddy — OAuth (hosted auth
    // URL + poll), OpenAI-compatible upstream at /v2/chat/completions.
    // Credentials live in WorkBuddyCredentialStore, keyed by instance id.
    // Appended last for the same name-based (de)serialization reason as
    // antigravity above.
    workBuddy("WorkBuddy");

    val builtInModels: List<LLMModel>
        get() = when (this) {
            anthropic -> LLMModel.allAnthropic
            gemini -> LLMModel.allGemini
            openAI -> LLMModel.allOpenAI
            openRouter -> LLMModel.allOpenRouter
            xAI -> LLMModel.allXAI
            kimiCode -> LLMModel.allKimi
            // [T-antigravity-oauth] Pre-login placeholder catalog; replaced by
            // the live fetchAvailableModels call after OAuth completes.
            antigravity -> com.openminis.app.provider.antigravity.AntigravityOAuth.FALLBACK_MODELS
            // [T-workbuddy-oauth] Pre-login placeholder catalog for the
            // international tenant; the live enterprise catalog replaces it
            // once the account is signed in. Domestic accounts have no
            // bundled list (their entitlement differs per tenant) and stay
            // empty until the first successful fetch.
            workBuddy -> WorkBuddyConstants.BUNDLED_INTERNATIONAL
        }

    /**
     * True for providers whose credential is an OAuth session rather than a
     * user-pasted API key — they take no key field, and their token store is
     * addressed by an OAuth marker in the credential slot. Drives the
     * Add-Provider form (no key input, save enabled without one) and the
     * connection screen's sign-in section.
     */
    val isOAuthOnly: Boolean
        get() = this == antigravity || this == workBuddy
}

@Serializable
enum class ProviderCredential {
    apiKey,
    oauth,
}


/**
 * [T-android-restore-thinking-level] Reads a level in either spelling; writes
 * the enum name, exactly as the generated enum serializer did.
 *
 * Both platforms define the same seven levels, but iOS encodes them as its
 * `String` raw values (`"high"`) and Android by enum name (`"HIGH"`). With the
 * generated serializer, an iOS value was an unknown enum constant — and
 * `BackupFormat.json`'s `coerceInputValues` turns that into `null` on a
 * nullable property, silently. Every group level, per-model ceiling and sub
 * agent override in an iOS backup restored on Android as "no level".
 *
 * Read side only, on purpose. The same serializer writes the Room blobs
 * (ModelOverrides, SubAgentDefinition) and the ProviderConfig JSON mirror, so
 * changing what is written would make an older build misread them after a
 * downgrade. An unrecognized value (a level from a newer build) becomes XHIGH,
 * the clamp [ThinkingLevel.decoded] and iOS `ThinkingLevel.decoded` already
 * use; it can no longer be coerced to null, because this descriptor is a plain
 * string, not an enum.
 */

@Serializable
enum class RoutingStrategy {
    fallback,
    loadBalance,

    /** [T-recovery] Pick the cheapest usable member first (by [ModelEntry.costTier],
     *  ascending; unannotated entries sort last), falling back to the next
     *  cheapest on failure. Same fallback chain semantics as [fallback]. */
    cheapestFirst,
}

/**
 * [T-android-image-endpoint-mode] How an OpenAI-compatible provider routes
 * image-generation requests. Mirrors iOS `ImageEndpointMode`
 * (ProviderInstance.swift). Wire values (`images_generations` /
 * `chat_completions`) match iOS so JSON export/import interops cross-platform.
 *
 * - [auto]: try `/v1/images/generations` first; on a route-missing 4xx fall
 *   back to `/v1/chat/completions` and cache the working endpoint in
 *   `imageEndpointResolved` so the next call skips the probe.
 * - [imagesGenerations]: always `/v1/images/generations`.
 * - [chatCompletions]: always `/v1/chat/completions` (multimodal output) —
 *   i.e. the normal chat path, no special handling.
 */
@Serializable
enum class ImageEndpointMode {
    auto,
    @SerialName("images_generations") imagesGenerations,
    @SerialName("chat_completions") chatCompletions,
}

/**
 * Controls when fallback to the next model in the group is triggered.
 * - default: only on rate limiting (429) or server errors (5xx)
 * - always: on any error, including network errors, auth failures, etc.
 *
 * [B01 cross-platform read] iOS calls `default` `limited` (its
 * FallbackStrategy has `limited` and `always`), so an iOS backup's group
 * reads as `default` by name. Decoding only: Android still writes `default`
 * for its own config; the backup exporter writes `limited` for iOS.
 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
enum class FallbackStrategy {
    @kotlinx.serialization.json.JsonNames("limited") default,
    always,
}

/**
 * Controls what happens after a fallback succeeds: does the session stay
 * on the fallback member, or try to return to the preferred member?
 * - continueLast: stay on the fallback member permanently (default, existing
 *   behaviour — the fallback binding is persisted so re-entering the session
 *   starts from the fallback member).
 * - honorFirst: every re-resolution starts from memberEntryIds[0] (the
 *   preferred member). Rate-limited members get a temporary in-memory
 *   cooldown (60 s default) and are skipped until it expires; the fallback
 *   binding is NOT persisted so the next agent loop naturally returns to the
 *   preferred member once its rate-limit window cools down.
 */
@Serializable
@Stable
data class ModelGroup(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    val memberEntryIds: MutableList<String> = mutableListOf(),
    var strategy: RoutingStrategy = RoutingStrategy.fallback,
    var fallbackStrategy: FallbackStrategy = FallbackStrategy.default,
    // T312: per-group session defaults. Mirrors iOS ModelGroup fields.
    // null = "no default override" — sessions bound to this group keep
    // OFF / unlimited unless the user opts in. Pre-T312 persisted JSON
    // simply lacks both keys; kotlinx.serialization fills them with the
    // declared defaults so older configs round-trip cleanly.
    var defaultThinkingLevel: ThinkingLevel? = null,
    var contextLimitTokens: Int? = null,
    // T-ctxslider 54ab8e93: persisted memory of the last user-selected context
    // limit, so toggling the "Limit Context Window" switch OFF→leave→ON
    // restores the previous value instead of snapping back to 128K. Default
    // null lets old JSON deserialize cleanly (kotlinx.serialization).
    var lastContextLimitTokens: Int? = null,
)

/**
 * Default context-window limit for a newly created model group. Keeps
 * user-created groups from silently growing to the full (often 1M+ token)
 * model window before any context-pressure signal appears — matching the
 * behaviour of the default group. Users can raise/clear it per group in the
 * group detail screen.
 */
const val DEFAULT_GROUP_CONTEXT_LIMIT_TOKENS: Int = 128_000

@Serializable
@Stable
data class ProviderInstance(
    val id: String,
    var label: String,
    val providerType: ProviderType,
    val credentialType: ProviderCredential,
    var isEnabled: Boolean = true,
    /**
     * [backup-upstream-1.14][T-android-provider-iso8601-wire] Epoch millis in
     * memory, but serialized as an ISO-8601 string. iOS
     * `ProviderInstance.createdAt` is a `Date` decoded with `.iso8601`, so a
     * bare epoch number made iOS's `importProviders` fail to decode the whole
     * `provider_config.json` and report `Unreadable: 1` for the Providers
     * category. Reads both forms, so the existing local JSON mirror and older
     * Android backups still load.
     */
    @Serializable(with = com.openminis.app.backup.Iso8601MillisSerializer::class)
    val createdAt: Long = System.currentTimeMillis(),
    var customBaseURL: String? = null,
    var appendV1Suffix: Boolean = true,
    // [T-provider-custom-user-agent] Optional per-provider User-Agent
    // override. Some relay gateways only accept requests whose UA looks like
    // an official client (e.g. Claude Code); Minis' default UA gets rejected.
    // null/blank → keep the default UA; non-blank → replace the User-Agent
    // header on every outbound request (chat / models / responses) for this
    // instance. Only surfaced in the UI for custom-base OpenAI-/Anthropic-
    // compat providers. Field name matches iOS for cross-platform
    // export/import interop.
    var customUserAgent: String? = null,
    // OpenAI-only: when true, traffic goes through /v1/responses instead of
    // /v1/chat/completions. Mirrors iOS `ProviderType.openAIResponses` flag,
    // but modeled here as a switch on the instance so an existing OpenAI
    // provider can be re-pointed without changing its type.
    var useResponsesAPI: Boolean = false,
    // [T-android-image-endpoint-mode] User-selected image-generation routing
    // for OpenAI-compatible providers (see ImageEndpointMode). Defaults keep
    // old persisted JSON (which lacks both keys) round-tripping cleanly:
    // kotlinx.serialization fills them with these declared defaults.
    var imageEndpointMode: ImageEndpointMode = ImageEndpointMode.auto,
    // Cached probe result for `auto` mode: the endpoint that last worked, so
    // subsequent calls skip the /images/generations probe. Cleared whenever
    // the user forces a mode. null = not yet probed.
    var imageEndpointResolved: ImageEndpointMode? = null,
    // [T-android-azure-openai] Azure OpenAI mode. When true, OpenAIProvider
    // auths with the `api-key:` header (not `Authorization: Bearer`) and treats
    // the custom base URL as an Azure endpoint (the user pastes the full Azure
    // URL including `?api-version=…`; the request routes as
    // {endpoint}/openai/deployments/{model}/{path}). Orthogonal to the
    // Chat/Responses API-format choice — both work under Azure. Defaults false
    // so existing OpenAI instances are completely unaffected. Field name
    // matches iOS for cross-platform export/import interop.
    var azureMode: Boolean = false,
    // [P0-pinned-providers] User "favorite" flag. Pinned instances are
    // rendered in a dedicated "常用/Favorites" section at the very top of
    // the provider list, separate from their providerType group, so the
    // providers the user reaches for most are always one tap away. Multiple
    // instances may be pinned at once. Boolean default false == old
    // persisted JSON stays valid (coerceInputValues covers missing field).
    var pinned: Boolean = false,
    // [T-workbuddy-oauth] Which WorkBuddy deployment this instance signs into.
    // WorkBuddy runs two independent tenants (domestic: copilot.tencent.com,
    // international: www.codebuddy.ai) that share one wire protocol but have
    // distinct hosts AND distinct token domains — a token minted on one is
    // meaningless on the other, so the region is a property of the account
    // that has to persist alongside it. Stored as the enum's wire id
    // ("domestic" / "international") so it round-trips through the JSON
    // mirror and cross-platform export like every other string field.
    // null = never chosen; readers fall back to WorkBuddyConstants.DEFAULT_REGION.
    // Adding an optional field with a default is deserialization-safe for
    // older persisted JSON, same as azureMode above.
    var workBuddyRegion: String? = null,
    // [T-multi-api-key] Metadata for this instance's credentials, in the order
    // the user arranged them. SECRETS ARE NOT HERE — only the labels/notes
    // that are safe to surface. The secret for index i lives in
    // EncryptedSharedPreferences under `apikey_<id>` (i == 0, the historical
    // slot) or `apikey_<id>_<i>`. An empty list means "legacy single-key
    // instance": readers treat absence as exactly one credential (index 0),
    // which is why every pre-existing provider keeps working untouched and
    // why the JSON mirror written by an older build stays valid.
    var credentials: MutableList<ProviderCredentialMeta> = mutableListOf(),
) {
    /**
     * [T-multi-api-key] Number of credentials to consider when routing.
     *
     * Never returns 0: an instance with no metadata still has the historical
     * single `apikey_<id>` slot, so it presents exactly one credential. This
     * keeps every call site on the multi-key path without a null/empty branch,
     * and is what makes the feature a pure superset of the old behaviour —
     * with one credential, rotation is a no-op and the composite route id
     * degenerates to the bare entry id.
     */
    val credentialCount: Int get() = credentials.size.coerceAtLeast(1)

    /** True when this instance actually carries more than one credential. */
    val hasMultipleCredentials: Boolean get() = credentials.size > 1
    /** Returns the effective API base URL, applying v1 suffix if configured. */
    val effectiveBaseURL: String?
        get() {
            val base = customBaseURL?.trimEnd('/') ?: return null
            return if (appendV1Suffix && !base.endsWith("/v1")) "$base/v1" else base
        }

    /**
     * [T-empty-key-compat-endpoints] Whether an EMPTY API key is a valid
     * configuration for this instance. True only for API-key-mode instances
     * pointing at a third-party OpenAI/Anthropic-compatible endpoint (custom
     * base URL set): local gateways, ollama, LM Studio, LiteLLM and many
     * relay deployments require no key, and forcing a dummy one is friction.
     * Deliberately NOT extended to official endpoints (no custom base URL —
     * an empty key against the official API is always a misconfiguration) or
     * OAuth instances (their credential is the token). Mirrors iOS
     * `ProviderInstance.allowsEmptyAPIKey`; Android has no `openAIResponses`
     * type — the `useResponsesAPI` flag rides on `.openAI`, so the type gate
     * is just {openAI, anthropic}.
     */
    val allowsEmptyAPIKey: Boolean
        get() = credentialType == ProviderCredential.apiKey &&
            !customBaseURL.isNullOrBlank() &&
            (providerType == ProviderType.openAI || providerType == ProviderType.anthropic)

    /**
     * [T-android-image-endpoint-mode] Whether the "Image Generation" endpoint
     * picker is surfaced for this instance. Mirrors iOS
     * `supportsImageEndpointSetting`. Android has no `openAIResponses` provider
     * type — an OpenAI instance carries the `useResponsesAPI` flag instead, so
     * the gate is just the three OpenAI-compatible types.
     */
    val supportsImageEndpointSetting: Boolean
        get() = providerType == ProviderType.openAI ||
            providerType == ProviderType.openRouter ||
            providerType == ProviderType.xAI

    /**
     * [T-android-azure-openai] Whether the Azure toggle applies to this
     * instance — only OpenAI instances using an API key (Azure auths with an
     * api-key header). Covers both Chat-Completions and Responses formats since
     * Android models Responses as the `useResponsesAPI` flag on an openAI
     * instance rather than a separate provider type. Mirrors iOS
     * supportsAzureMode.
     */
    val supportsAzureMode: Boolean
        get() = providerType == ProviderType.openAI && credentialType == ProviderCredential.apiKey


    /**
     * [T-android-thinking-rules-phase2 / parity with iOS 93eb4090] Whether custom
     * thinking rules are meaningful for this instance, i.e. its requests actually run
     * through the Chat Completions path that consults [ThinkingRuleResolver].
     *
     * Anthropic and Gemini use their own thinking emitters and never read the rule
     * registry. An OpenAI instance in Responses mode (useResponsesAPI) builds its
     * `reasoning` inline, and a Codex-shaped OAuth instance (oauth, no custom base)
     * resolves to the Responses backend — neither consults user rules. So on all of
     * those the UI must show an explanatory notice, NOT an interactive list that
     * promises behaviour the request path ignores.
     */
    val supportsCustomThinkingRules: Boolean
        get() = when (providerType) {
            ProviderType.anthropic, ProviderType.gemini -> false
            else -> {
                val codexOAuth = credentialType == ProviderCredential.oauth &&
                    customBaseURL.isNullOrBlank()
                !useResponsesAPI && !codexOAuth
            }
        }
}

@Serializable
@Stable
data class ModelOverrides(
    val displayName: String? = null,
    val maxOutputTokens: Int? = null,
    // Override the baseModel's context window (custom models only on iOS, but
    // we allow it on any entry here — mirrors iOS LLMModel.contextWindowTokens
    // being writable on custom entries).
    val contextWindow: Int? = null,
    // Override reasoning support flag (custom entries only, per iOS behavior).
    val supportsReasoning: Boolean? = null,
    // Modality overrides — mirror iOS ModelModality flags. Non-null means the
    // user explicitly flipped this dimension; null means "inherit baseModel".
    val inputModalities: List<String>? = null,
    val outputModalities: List<String>? = null,
    // [T-android-thinking-level-arch] User-set ceiling for this model's thinking
    // intensity. Highest-priority source in the resolution chain (overrides the
    // built-in ThinkingLevelCatalog rule). null = inherit the catalog default.
    // Adding an optional field is safe for kotlinx.serialization deserialization
    // of older JSON (unlike adding an enum case) — old configs simply lack the
    // key and it defaults to null.
    val maxThinkingLevel: ThinkingLevel? = null,
    // [backup-upstream-1.14][T-android-model-custom-params] Per-model request
    // tuning, ported from upstream 1.14. All four are nullable with a `= null`
    // default, which is what lets an OLDER config or backup — written before
    // these keys existed — decode without throwing MissingFieldException.
    // kotlinx.serialization only tolerates a missing key when the property has
    // a default, so the default is load-bearing, not decoration.
    //
    // null means "inherit / send nothing", NOT "use 0". That distinction
    // matters for temperature especially: 0.0 is a legitimate, meaningful value
    // (fully deterministic), so it cannot double as the absent marker.
    val temperature: Double? = null,
    val topP: Double? = null,
    /** Extra headers merged into this model's requests. null = none. */
    val customHeaders: Map<String, String>? = null,
    /** Raw JSON merged into the request body for provider-specific knobs. */
    val extraBodyParams: JsonObject? = null,
) {
    val isEmpty: Boolean
        get() = displayName == null
            && maxOutputTokens == null
            && contextWindow == null
            && supportsReasoning == null
            && inputModalities == null
            && outputModalities == null
            && maxThinkingLevel == null
            // The four new fields MUST be part of this predicate: `isEmpty`
            // gates whether the overrides object is written at all on export,
            // so omitting them would make an entry carrying ONLY a temperature
            // look empty and get dropped on backup/round-trip.
            && temperature == null
            && topP == null
            && customHeaders == null
            && extraBodyParams == null
}

@Serializable
@Stable
data class ModelEntry(
    val providerInstanceId: String,
    @SerialName("model")
    val baseModel: LLMModel,
    val overrides: ModelOverrides = ModelOverrides(),
    val isCustom: Boolean = false,
    val isHidden: Boolean = false,
    val uuid: String = UUID.randomUUID().toString(),
    /** [backup-upstream-1.14][T-android-provider-iso8601-wire] See
     *  ProviderInstance.createdAt — iOS `ModelEntry.userModifiedAt` is a
     *  `Date?` decoded with `.iso8601`. */
    @Serializable(with = com.openminis.app.backup.Iso8601MillisNullableSerializer::class)
    val userModifiedAt: Long? = null,
    /**
     * [T-recovery] Optional cost tier used by groups with
     * [RoutingStrategy.cheapestFirst]: 0 = free, 1 = cheap, 2 = normal,
     * 3 = expensive. null = unannotated (treated as the most expensive so
     * explicitly-tagged entries win). Pure metadata — never affects
     * selection under any other strategy.
     */
    val costTier: Int? = null,
) {
    val id: String get() = uuid

    /** True while the provider is not currently listing this model. */
    val isUnavailableFromProvider: Boolean get() = absentSince != null

    /**
     * Effective model as seen by the rest of the app: baseModel with overrides
     * applied.
     *
     * [T-android-modality-provider-fallback] The two modality fields resolve
     * through `effective*Modalities`, i.e. the full chain
     *   user override > model's own declared list > provider default table.
     * Every other field keeps the plain "null override means inherit baseModel
     * verbatim" semantics — only modality has a provider-level default to fall
     * back to.
     *
     * This property is what the REST OF THE APP reads (chat gating, Vision
     * Group membership, hasImageInput and friends). 1be751fdc added the
     * fallback but only wired it into ModelEntryDetailScreen, so the detail
     * screen alone showed the corrected switches while every real consumer
     * still saw the raw nulls — which is why reinstalling and refreshing
     * models changed nothing for Fable 5.1.
     *
     * The `overrides.isEmpty` early return had to go, and that was the actual
     * bug: `isEmpty` only asks whether the USER set anything, so the common
     * case (new model, no override) returned baseModel without ever calling
     * copy(), leaving no opportunity to apply any fallback at all. It is now
     * gated on "nothing to apply from EITHER source" — no overrides AND no
     * modality fallback pending — so the allocation is still skipped for the
     * genuinely-unchanged case (every already-catalogued model, every provider
     * outside the default table).
     */
    val model: LLMModel
        get() {
            val effIn = baseModel.effectiveInputModalities
            val effOut = baseModel.effectiveOutputModalities
            // "Did the provider table contribute anything?" — asked as
            // was-null-and-now-is-not, NOT by comparing list identity:
            // effective* runs the list through normalizeModalities(), whose
            // `.map {}` allocates a fresh list every call, so a referential
            // check would be true even when nothing was added and the early
            // return would be dead code.
            val fallbackPending =
                (baseModel.inputModalities == null && effIn != null) ||
                    (baseModel.outputModalities == null && effOut != null)
            if (overrides.isEmpty && !fallbackPending) return baseModel
            return baseModel.copy(
                displayName = overrides.displayName ?: baseModel.displayName,
                maxOutputTokens = overrides.maxOutputTokens ?: baseModel.maxOutputTokens,
                contextWindow = overrides.contextWindow ?: baseModel.contextWindow,
                supportsReasoning = overrides.supportsReasoning ?: baseModel.supportsReasoning,
                // [T-android-modality-normalize-override] (GH#305) Normalize the
                // OVERRIDE too, not just the fallback.
                //
                // `effIn`/`effOut` come from effective*Modalities, which already
                // runs normalizeModalities(). The override branch did not, so a
                // user who ticked audio-input by hand stored the suffixed spelling
                // ("audio_input", the OpenAI/OpenRouter form the detail screen
                // writes) and every `contains("audio")` reader — hasAudioInput,
                // hasImageInput, the Vision Group filter — compared it against the
                // bare name and answered false. The switch showed ON while the
                // capability stayed off, so the manual override silently did
                // nothing: exactly the workaround a user reaches for when
                // inference misses their model.
                //
                // [T-android-modality-override-off] …but an EMPTY override is
                // user intent too: the detail screen saves only the ticked
                // non-text modalities, so switching the last one off stores
                // `[]`. normalizeModalities() maps empty to null, which fell
                // back to inference and made it impossible to switch a
                // mis-inferred TTS/ASR model OFF (the switch re-opened ON).
                // Only a null override (never set) falls back.
                inputModalities = overrides.inputModalities
                    ?.let { it.normalizeModalities() ?: emptyList() } ?: effIn,
                outputModalities = overrides.outputModalities
                    ?.let { it.normalizeModalities() ?: emptyList() } ?: effOut,
            )
        }

    /** True when this entry carries user intent beyond API-reported defaults. */
    val isUserModified: Boolean
        get() = isCustom || isHidden || !overrides.isEmpty
}

@Serializable
@Stable
data class ProviderConfig(
    val instances: MutableList<ProviderInstance> = mutableListOf(),
    val modelEntries: MutableList<ModelEntry> = mutableListOf(),
    val modelGroups: MutableList<ModelGroup> = mutableListOf(),
    var defaultPrimaryGroupId: String? = null,
    var defaultSubGroupId: String? = null,
    // [T-android-provider-voice] Voice Input / Voice Output group bindings —
    // mirrors iOS ProviderConfig.voiceInputGroupId / voiceOutputGroupId
    // (per-device, provider_local_kv on iOS; meta KV rows here). Old persisted
    // JSON lacks the keys and deserializes to null (ignoreUnknownKeys +
    // declared defaults), so adding them is downgrade/round-trip safe.
    var voiceInputGroupId: String? = null,
    var voiceOutputGroupId: String? = null,
    // [T-android-vision-group / GH#182] Vision Group binding — the group whose
    // vision-capable members read images on behalf of a main model that cannot
    // see pixels. Per-device pointer at an ordinary ModelGroup, mirroring
    // voiceInputGroupId (meta KV row, not synced CRDT member maps). Absent in
    // old persisted JSON → deserializes to null (ignoreUnknownKeys + default).
    var visionGroupId: String? = null,
    // [T-sub-agents-v1] The named sub agents the main model can delegate to.
    // Mirrors iOS ProviderConfig.subAgents — deliberately carried on the
    // existing provider-config blob rather than as a new synced type, so it
    // rides the same path the groups above already do. Absent in old persisted
    // JSON → deserializes to an empty list (ignoreUnknownKeys + default), which
    // SubAgentRoster.normalize turns into "built-in only".
    val subAgents: MutableList<SubAgentDefinition> = mutableListOf(),
    // Models and groups exposed to the agent loop (minis-model-use terminal
    // command) — mirrors iOS agentLoopModelEntryIds / agentLoopGroupIds.
    val agentLoopModelEntryIds: MutableList<String> = mutableListOf(),
    val agentLoopGroupIds: MutableList<String> = mutableListOf(),
    // ---- [backup-upstream-1.14] sub-agent roster --------------------------
    // Ported from upstream 1.14: the backup/restore module syncs this roster
    // (BackupCategory.SUB_AGENTS → ProviderRepository.restoreBackupSubAgents).
    // Old persisted JSON lacks the key and deserializes to an empty list
    // (ignoreUnknownKeys + declared default), so adding it is downgrade- and
    // round-trip-safe.
    val subAgents: MutableList<SubAgentDefinition> = mutableListOf(),
    // T273: bumped by ProviderRepository.saveConfig on every mutation so
    // data-class structural equals returns false even when callers mutate
    // inner MutableLists in place. Without this, MutableStateFlow's
    // distinct-until-changed (uses equals, not ===) suppresses emission
    // and ProviderDetailScreen / ModelGroupDetailScreen miss refreshes.
    // @Transient: revision is in-memory only, never persisted to prefs
    // or iCloud sync.
    //
    // [T-android-providerconfig-cme] Defaults to a globally-unique value, NOT
    // 0. equals() compares revision alone, so two configs sharing a revision
    // are indistinguishable — and with a 0 default, a freshly LOADED config
    // (revision 0) compared equal to the initial empty placeholder (revision
    // 0), so MutableStateFlow's distinct-until-changed silently DISCARDED the
    // assignment and the app ran with zero providers despite a populated DB.
    // Every construction now gets its own id; saveConfig still bumps it
    // explicitly, which remains correct because any new number is also unique.
    @kotlinx.serialization.Transient var revision: Long = nextRevision(),
) {
    companion object {
        private val revisionSeq = java.util.concurrent.atomic.AtomicLong(1L)

        /** Monotonic, process-unique id for a ProviderConfig value. */
        fun nextRevision(): Long = revisionSeq.getAndIncrement()
    }

    /**
     * [T-android-providerconfig-cme] Hand-written equals that tests [revision]
     * FIRST and never walks the mutable lists.
     *
     * The generated data-class equals compares fields in DECLARATION order, so
     * it reached `instances` / `modelEntries` / `modelGroups` long before the
     * revision short-circuit at the end could help. Those are MutableLists that
     * writers (addInstance, provider.import, replaceEntries…) mutate IN PLACE
     * on a background thread, while StateFlowImpl.collect calls equals() on the
     * main thread to decide whether to emit — so the comparison walked a list
     * that was being appended to and threw ConcurrentModificationException,
     * crashing the app from inside StateFlow's own emission path:
     *
     *   ArrayList.checkForComodification → ArrayList.equals
     *     → ProviderConfig.equals → StateFlowImpl.collect
     *
     * Reproduced by importing a provider over the debug server while a picker
     * was collecting config (crash-2026-08-16_19-59-40 / _20-00-21).
     *
     * revision is bumped by saveConfig on EVERY mutation, so it is already the
     * authoritative "did anything change" signal — comparing it alone is both
     * correct for change detection and immune to concurrent mutation. Identity
     * is checked first so a value always equals itself.
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProviderConfig) return false
        return revision == other.revision
    }

    override fun hashCode(): Int = revision.hashCode()
}

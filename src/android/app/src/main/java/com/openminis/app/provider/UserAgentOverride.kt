package com.openminis.app.provider

import com.openminis.app.provider.spoof.ClientSpoofFamily
import com.openminis.app.provider.spoof.ClientSpoofPrefs
import com.openminis.app.provider.spoof.ClientSpoofSettings
import com.openminis.app.BuildConfig
import okhttp3.Request

/**
 * [T-provider-custom-user-agent] Single chokepoint for the per-provider
 * User-Agent override. Each provider/models-api request builder calls this
 * right before `.build()`, so the "null/blank → fall back, non-blank →
 * replace" rule lives in exactly one place.
 *
 * `.header(...)` replaces any value the builder set earlier (e.g. the Codex
 * `codex_cli_rs/...` UA or the Anthropic OAuth `claude-cli/...` UA), so a
 * non-blank override wins over the provider default.
 *
 * **Fallback policy (T-android-default-ua):** when `customUserAgent` is
 * null/blank, we now apply [MinisUserAgent.DEFAULT] instead of leaving
 * the builder UA-less (which lets OkHttp insert its own `okhttp/4.12.0`).
 * The default carries the Minis version so request logs upstream can be
 * traced back to the app build that issued them — matching the
 * "branded UA except where a specific client identity is required"
 * intent of the feature.
 *
 * Callers that issue requests under a SPECIFIC client identity (Codex
 * OAuth's `codex_cli_rs/...`, Anthropic OAuth's `claude-cli/...`) MUST
 * pass `defaultUserAgent = null` so this helper leaves their previously-
 * set UA header alone. Everywhere else the default takes effect.
 */
fun Request.Builder.applyUserAgentOverride(
    customUserAgent: String?,
    defaultUserAgent: String? = MinisUserAgent.DEFAULT,
    /**
     * [T-client-spoof] 这个请求打的是哪家协议。非 null 且用户在设置里开了
     * 伪装档位时，注入整套伪装 header（UA + originator / integration-id …）。
     *
     * 默认 null = 不伪装。**故意做成 opt-in**：伪装 header 对端点是有语义的，
     * 一个 Gemini 请求被塞进 `originator: codex_cli_rs` 只会让上游更迷惑。
     * 所以每个调用点必须显式声明自己是哪家协议 —— 漏传的后果是"这个 provider
     * 不参与伪装"（fail-closed，功能没生效但不会发错东西），由
     * ClientSpoofWiringTest 的源码契约断言兜住，不会悄悄漏。
     */
    spoofFamily: ClientSpoofFamily? = null,
    /** Per-run offload snapshot; null keeps live reads for in-process callers. */
    spoofSettings: ClientSpoofSettings? = null,
): Request.Builder {
    val ua = customUserAgent?.trim()

    // [T-client-spoof] 伪装优先级最高，但**只在非 OAuth 路径**。
    // defaultUserAgent == null 是"别碰我的 UA"的既有约定（OAuth 的 UA 与
    // access token 绑定，改了会被判 token 与客户端不匹配），伪装也一并让路。
    // resolveHeaders 内部再判一次 per-provider UA 优先，所以手填 UA 的用户
    // 不会被全局伪装顶掉。
    if (defaultUserAgent != null && spoofFamily != null) {
        val spoofed = (spoofSettings ?: ClientSpoofPrefs.snapshot())
            .resolveHeaders(customUserAgent, spoofFamily)
        if (spoofed.isNotEmpty()) {
            for ((name, value) in spoofed) header(name, value)
            return this
        }
    }

    when {
        !ua.isNullOrEmpty() -> header("User-Agent", ua)
        defaultUserAgent != null -> header("User-Agent", defaultUserAgent)
        // else: leave whatever UA the builder already had (preserves
        // Codex / Claude CLI fingerprints on OAuth paths).
    }
    return this
}

/**
 * [T-android-default-ua] Branded User-Agent used by every Minis-originated
 * outbound request that doesn't have a SDK-specific UA requirement.
 *
 * Format mirrors iOS exactly:
 *   `Minis/<version> (Android <release>; <model>)`
 *
 * e.g. `Minis/0.14-preview (Android 13; Pixel 4a)` — same shape as iOS's
 * `Minis/1.10 (iOS 26.5; iPhone)`.
 *
 * Version comes from BuildConfig (auto-tracks every release). OS release
 * from `Build.VERSION.RELEASE` (the marketing version a user recognises;
 * the API-level SDK_INT is omitted for parity with iOS, which doesn't
 * carry a sibling axis). Model is `Build.MODEL` — already broadcast by
 * default OkHttp UAs, useful for device-specific diagnosis without
 * de-anonymising the user further.
 *
 * Built lazily — only the first request constructs the string, so the
 * `Build.*` reads (cheap but JNI-bound) don't cost startup time.
 */
object MinisUserAgent {
    val DEFAULT: String by lazy {
        val release = android.os.Build.VERSION.RELEASE ?: "unknown"
        val model = (android.os.Build.MODEL ?: "unknown").trim().ifEmpty { "unknown" }
        "Minis/${BuildConfig.VERSION_NAME} (Android $release; $model)"
    }
}

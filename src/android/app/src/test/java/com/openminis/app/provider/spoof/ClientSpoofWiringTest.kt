package com.openminis.app.provider.spoof

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-client-spoof] 接线漂移守卫（源码字符串契约）。
 *
 * 伪装功能最容易出的不是逻辑错，是**漏接线**：新加一个 provider、新加一个
 * 请求构建点，忘了传 `spoofFamily`，那个 provider 就永远不伪装。它不报错、
 * 不崩溃、UI 上开关是开的 —— 用户以为生效了，其实一半流量还在用 Minis UA。
 * 这种"半个生效"是最难查的一类 bug。
 *
 * 所以这里断言三件事：
 * 1. **必须接线的点都接了** —— Anthropic / OpenAI 的 chat 和 models 各一处。
 * 2. **不该接线的点没接** —— Gemini（原生协议）、OAuth 路径不许接。
 * 3. **注入点还是唯一的那一个** —— 有人绕开 applyUserAgentOverride 自己
 *    `.header("User-Agent", ...)` 的话，伪装就漏了，必须抓出来。
 */
class ClientSpoofWiringTest {

    private fun src(rel: String): String {
        val text = ProductionSources.read(rel)
        assertNotNull("production source not found: $rel", text)
        return text!!
    }

    @Test
    fun `anthropic chat and models both declare the anthropic family`() {
        val chat = src("provider/anthropic/AnthropicProvider.kt")
        assertTrue(
            "AnthropicProvider.buildRequest must pass ANTHROPIC spoofFamily",
            chat.contains("ClientSpoofFamily.ANTHROPIC"),
        )

        val models = src("provider/anthropic/AnthropicModelsApi.kt")
        assertTrue(
            "AnthropicModelsApi must pass ANTHROPIC spoofFamily",
            models.contains("ClientSpoofFamily.ANTHROPIC"),
        )
    }

    @Test
    fun `openai chat models and image paths all declare the openai family`() {
        val chat = src("provider/openai/OpenAIProvider.kt")
        val occurrences = Regex("ClientSpoofFamily\\.OPENAI").findAll(chat).count()
        // chat/completions + /responses 共用一个 builder（1 处），
        // images/generations 单独一处 —— 少一个就有路径不伪装。
        assertTrue(
            "OpenAIProvider should wire OPENAI spoofFamily on both the chat " +
                "builder and the image builder, found $occurrences",
            occurrences >= 2,
        )

        val models = src("provider/openai/OpenAIModelsApi.kt")
        assertTrue(
            "OpenAIModelsApi must pass OPENAI spoofFamily",
            models.contains("ClientSpoofFamily.OPENAI"),
        )
    }

    @Test
    fun `gemini is deliberately left out`() {
        // Gemini 走原生 generateContent 协议，不是 Anthropic/OpenAI 兼容的
        // 东西。往里塞 codex 的 originator 只会让上游更迷惑 —— 明确不接。
        for (f in listOf("provider/gemini/GeminiProvider.kt", "provider/gemini/GeminiModelsApi.kt")) {
            val text = src(f)
            assertTrue(
                "$f must NOT declare a spoof family (native Gemini protocol)",
                !text.contains("ClientSpoofFamily"),
            )
        }
    }

    @Test
    fun `oauth paths keep passing null default user agent`() {
        // OAuth 的 UA 跟 access token 绑定，改了会被判 token 与客户端不匹配。
        // UserAgentOverride 用 defaultUserAgent == null 表示"别碰我的 UA"，
        // 伪装也一并让路。这条断言钉住：那些调用点不许被改成传默认 UA。
        val override = src("provider/UserAgentOverride.kt")
        assertTrue(
            "spoof must be skipped when defaultUserAgent is null (OAuth path)",
            override.contains("defaultUserAgent != null && spoofFamily != null"),
        )
    }

    @Test
    fun `no provider bypasses the single injection point`() {
        // applyUserAgentOverride 是唯一的 UA 注入点。有人绕开它直接
        // .header("User-Agent", ...) 的话，那个请求就永远不伪装。
        // 允许的例外只有：注入点自己、browser 栈（跟 LLM 无关）、
        // 以及 OAuth 专用路径（Antigravity / WorkBuddy 自己造指纹）。
        val allowed = setOf(
            "provider/UserAgentOverride.kt",
            "provider/antigravity/AntigravityOAuth.kt",
            "provider/antigravity/AntigravityModelsApi.kt",
            "provider/antigravity/AntigravityProvider.kt",
            "provider/workbuddy/WorkBuddyApi.kt",
            "provider/workbuddy/WorkBuddyProvider.kt",
            // [T-agent-http-tools] generic browser-style fetch tools, not LLM
            // provider calls: spoofing the provider client fingerprint does
            // not apply to them (same rationale as the browser/ exemption).
            "tools/HttpRequestTool.kt",
            "tools/WebFetchTool.kt",
        )
        val offenders = mutableListOf<String>()

        val root = ProductionSources.mainRoot()
        assertNotNull("main root not found", root)
        root!!.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val rel = file.relativeTo(root).invariantSeparatorsPath
                if (rel in allowed) return@forEach
                if (rel.startsWith("browser/")) return@forEach
                val text = runCatching { file.readText() }.getOrNull() ?: return@forEach
                if (text.contains(".header(\"User-Agent\"", ignoreCase = false)) {
                    offenders.add(rel)
                }
            }

        assertEquals(
            "these files set User-Agent directly instead of going through " +
                "applyUserAgentOverride, so the disguise will silently skip them: " +
                offenders.joinToString(", "),
            emptyList<String>(),
            offenders,
        )
    }

    @Test
    fun `spoof cache is primed in every process that builds requests`() {
        // :modelservice 是离屏 LLM 调用真正构建请求的地方。那里不 prime，
        // 离屏调用就用回 Minis UA —— 同一个会话在中转站眼里两个客户端。
        val app = src("MinisApp.kt")
        val primes = Regex("ClientSpoofPrefs\\.prime\\(this\\)").findAll(app).count()
        assertTrue(
            "ClientSpoofPrefs.prime must run in main + :modelservice + " +
                ":toolservice processes, found $primes",
            primes >= 3,
        )
    }

    @Test
    fun `offload carries identity per request on both worker paths`() {
        val dispatcher = src("sandbox/offload/ModelExecutionDispatcher.kt")
        assertTrue(dispatcher.contains("ClientSpoofPrefs.snapshot()"))
        assertTrue(dispatcher.contains("ClientSpoofSettings.REQUEST_KEY"))
        assertTrue(dispatcher.contains("clientSpoofSettings.toJson()"))

        val worker = src("sandbox/offload/ModelExecutionService.kt")
        val restores = Regex("ClientSpoofSettings\\.fromJson\\(").findAll(worker).count()
        assertEquals("streaming and non-streaming must both restore the run snapshot", 2, restores)
        assertEquals(2, Regex("req\\.optJSONObject\\(com\\.openminis\\.app\\.provider\\.spoof\\.ClientSpoofSettings\\.REQUEST_KEY\\)")
            .findAll(worker).count())
        assertTrue("worker must not overwrite global prefs for a concurrent run",
            !worker.contains("ClientSpoofPrefs.set") && !worker.contains("ClientSpoofPrefs.prime"))

        val factory = src("provider/ProviderFactory.kt")
        assertEquals("both Anthropic and all four OpenAI-compatible branches must receive the snapshot",
            6, Regex("clientSpoofSettings = clientSpoofSettings").findAll(factory).count())
        assertTrue(factory.contains("ClientSpoofPrefs.snapshot()"))
    }

    @Test
    fun `raw passthrough injects identity before explicit user headers`() {
        val provider = src("provider/openai/OpenAIProvider.kt")
        val raw = provider.substringAfter("suspend fun rawPassthroughRequest(")
            .substringBefore("suspend fun generateImage(")
        val identity = raw.indexOf("builder.applyUserAgentOverride(")
        assertTrue("raw calls must use the shared injection point", identity >= 0)
        assertTrue(raw.contains("spoofSettings = clientSpoofSettings"))
        assertTrue("explicit raw caller headers must keep LAST override semantics",
            raw.indexOf("for ((k, v) in headers)") > identity)
        assertTrue("raw fallback endpoint must not silently switch protocols",
            raw.contains("endpointURL(\"/chat/completions\")"))
    }

    @Test
    fun `every provider injection point consumes the per-run snapshot`() {
        val openai = src("provider/openai/OpenAIProvider.kt")
        assertEquals(3, Regex("spoofSettings = clientSpoofSettings").findAll(openai).count())
        val anthropic = src("provider/anthropic/AnthropicProvider.kt")
        assertTrue(anthropic.contains("spoofSettings = clientSpoofSettings"))
        assertTrue("spoofing must not change the configured API mode",
            openai.contains("if (useResponsesAPI) \"/responses\" else \"/chat/completions\""))
    }

    @Test
    fun `settings screen is reachable from the settings list`() {
        val settings = src("ui/settings/SettingsScreen.kt")
        assertTrue(
            "SettingsScreen must expose an onClientSpoofClick entry",
            settings.contains("onClientSpoofClick"),
        )
        assertTrue(
            "the settings row must actually call it",
            settings.contains("onClick = onClientSpoofClick"),
        )

        val nav = src("ui/navigation/AppNavigation.kt")
        assertTrue(
            "AppNavigation must register the CLIENT_SPOOF route",
            nav.contains("Routes.CLIENT_SPOOF"),
        )
        assertTrue(
            "AppNavigation must render ClientSpoofScreen",
            nav.contains("ClientSpoofScreen("),
        )
    }
}

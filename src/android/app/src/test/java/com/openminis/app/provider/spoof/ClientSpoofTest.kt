package com.openminis.app.provider.spoof

import com.openminis.app.provider.applyUserAgentOverride
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [T-client-spoof] 伪装功能的回归测试。
 *
 * 三层都测：
 * 1. **目录层** —— 数据表本身没写错（UA 非空、id 唯一、附加头不覆盖 UA）。
 * 2. **解析层** —— resolveHeaders 的优先级（per-provider > 全局 > 默认）和
 *    family 过滤。
 * 3. **线上层** —— 真的发一个请求出去，从 MockWebServer 那头读回来，确认
 *    header 长什么样。这一层是重点：前两层全绿但线上发错的情况太多了。
 */
class ClientSpoofTest {

    private lateinit var server: MockWebServer
    private lateinit var originalSettings: ClientSpoofSettings

    @Before
    fun setUp() {
        originalSettings = ClientSpoofPrefs.snapshot()
        setSettings(ClientSpoofSettings())
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        try {
            server.shutdown()
        } finally {
            setSettings(originalSettings)
        }
    }

    // ── 1. 目录层 ─────────────────────────────────────────────────

    @Test
    fun `every profile has non-blank user agent and unique id`() {
        val ids = mutableSetOf<String>()
        for (profile in ClientSpoofCatalog.ALL) {
            assertTrue(
                "profile ${profile.id} has blank UA",
                profile.userAgent.isNotBlank(),
            )
            assertTrue(
                "duplicate profile id: ${profile.id}",
                ids.add(profile.id),
            )
            // off / custom 是保留字，档位不许占用 —— 占了会让"关闭"选不回来。
            assertFalse(
                "profile id ${profile.id} collides with reserved id",
                profile.id == ClientSpoofCatalog.ID_OFF ||
                    profile.id == ClientSpoofCatalog.ID_CUSTOM,
            )
        }
        assertTrue("catalog should not be empty", ClientSpoofCatalog.ALL.isNotEmpty())
    }

    @Test
    fun `allHeaders never carries a second User-Agent`() {
        // UA 只能有一个真值来源。附加头里混进 User-Agent 会让
        // "到底发哪个"变成看 map 顺序的玄学。
        for (profile in ClientSpoofCatalog.ALL) {
            val uaEntries = profile.allHeaders.count {
                it.first.equals("User-Agent", ignoreCase = true)
            }
            assertEquals("profile ${profile.id} has $uaEntries User-Agent headers", 1, uaEntries)
            // 第一个必须是 UA。
            assertEquals("User-Agent", profile.allHeaders.first().first)
            assertEquals(profile.userAgent, profile.allHeaders.first().second)
        }
    }

    @Test
    fun `catalog covers the clients the feature promised`() {
        // 需求里点名的客户端，一个都不能少 —— 这条断言就是需求本身，
        // 以后谁删档位会直接红。
        val required = listOf(
            "claude_code",   // Claude Code
            "codex",         // Codex
            "opencode",      // OpenCode 2.x
            "opencode_v1",   // OpenCode 1.x
            "zcode",         // ZCode
            "deepseek_harness",
            "cursor",
            "pi_omp",
            "kilo",
            "cline",
            "roo",
            "trae",
            "github_copilot",
            "grok_cli",
        )
        for (id in required) {
            assertNotNull("missing profile: $id", ClientSpoofCatalog.find(id))
        }
    }

    @Test
    fun `verified profiles carry the exact strings proven from upstream sources`() {
        // 这几个是从上游源码 / 真实中转站测试代码里抠出来的确凿值。
        // 钉死它们，防止以后有人"顺手改个版本号"把指纹改坏。

        // Codex：originator 必须是下划线形态。社区实测 codex-cli（连字符）
        // 会被 403，只有 codex_cli_rs 放行。
        val codex = ClientSpoofCatalog.find("codex")!!
        assertTrue(codex.verified)
        assertEquals(
            "codex originator must be the underscore form",
            "codex_cli_rs",
            codex.extraHeaders.first { it.first == "originator" }.second,
        )
        assertTrue(
            "codex UA must start with codex_cli_rs/",
            codex.userAgent.startsWith("codex_cli_rs/"),
        )
        assertFalse(
            "codex UA must NOT use the hyphenated codex-cli form",
            codex.userAgent.startsWith("codex-cli"),
        )

        // Claude Code：括号里必须是 (external, cli)。
        val claude = ClientSpoofCatalog.find("claude_code")!!
        assertTrue(claude.verified)
        assertTrue(
            "Claude Code UA must carry the (external, cli) shape, was: ${claude.userAgent}",
            claude.userAgent.contains("(external, cli)"),
        )
        assertEquals("cli", claude.extraHeaders.first { it.first == "x-app" }.second)

        // Copilot：四个身份头缺一不可，且 integration id 是 vscode-chat。
        val copilot = ClientSpoofCatalog.find("github_copilot")!!
        assertTrue(copilot.verified)
        val copilotHeaders = copilot.extraHeaders.toMap()
        assertEquals("vscode-chat", copilotHeaders["Copilot-Integration-Id"])
        assertNotNull(copilotHeaders["Editor-Version"])
        assertNotNull(copilotHeaders["Editor-Plugin-Version"])
        assertNotNull(copilotHeaders["X-GitHub-Api-Version"])

        // Cline：整套 X-CLIENT-* 必须齐。
        val cline = ClientSpoofCatalog.find("cline")!!
        assertTrue(cline.verified)
        val clineHeaders = cline.extraHeaders.toMap()
        for (required in listOf(
            "X-CLIENT-TYPE", "X-CLIENT-VERSION", "X-PLATFORM", "X-PLATFORM-VERSION",
        )) {
            assertNotNull("Cline missing $required", clineHeaders[required])
        }

        // Roo：originator 是连字符形态 roo-code（跟 Codex 的下划线相反，
        // 别把两者搞混）。
        val roo = ClientSpoofCatalog.find("roo")!!
        assertTrue(roo.verified)
        assertEquals(
            "roo originator is hyphenated",
            "roo-code",
            roo.extraHeaders.first { it.first == "originator" }.second,
        )

        // Kilo：用白名单实测通过的 Kilo-Code 前缀，不是网关那个
        // opencode-kilo-provider。
        val kilo = ClientSpoofCatalog.find("kilo")!!
        assertTrue(kilo.verified)
        assertTrue(
            "Kilo UA must use the whitelist-proven Kilo-Code prefix",
            kilo.userAgent.startsWith("Kilo-Code/"),
        )
    }

    @Test
    fun `unverified profiles are honestly marked`() {
        // 没核实的档位必须标 verified=false，让 UI 能提示用户"这串可能不准"。
        // 反过来也钉住：已经核实的不许被误标成未核实。
        val verifiedIds = ClientSpoofCatalog.ALL.filter { it.verified }.map { it.id }.toSet()
        assertEquals(
            "the set of upstream-verified profiles changed; update this list " +
                "only with real evidence",
            setOf("claude_code", "codex", "github_copilot", "cline", "roo", "kilo"),
            verifiedIds,
        )
    }

    @Test
    fun `find returns null for off custom and unknown ids`() {
        assertNull(ClientSpoofCatalog.find(ClientSpoofCatalog.ID_OFF))
        assertNull(ClientSpoofCatalog.find(ClientSpoofCatalog.ID_CUSTOM))
        assertNull(ClientSpoofCatalog.find("no_such_client"))
        assertNull(ClientSpoofCatalog.find(null))
        assertNull(ClientSpoofCatalog.find(""))
        assertNull(ClientSpoofCatalog.find("   "))
    }

    // ── 2. 解析层 ─────────────────────────────────────────────────

    @Test
    fun `resolveHeaders returns empty when profile is off`() {
        setProfile(ClientSpoofCatalog.ID_OFF)
        val headers = ClientSpoofPrefs.resolveHeaders(null, ClientSpoofFamily.OPENAI)
        assertTrue(headers.isEmpty())
    }

    @Test
    fun `resolveHeaders respects family filter`() {
        // Claude Code 是 Anthropic 档，拿它去打 OpenAI 端点必须不生效 ——
        // 混用只会让中转站更怀疑。
        setProfile(ClientSpoofCatalog.CLAUDE_CODE.id)
        assertTrue(
            "ANTHROPIC profile must apply on ANTHROPIC",
            ClientSpoofPrefs.resolveHeaders(null, ClientSpoofFamily.ANTHROPIC).isNotEmpty(),
        )
        assertTrue(
            "ANTHROPIC profile must NOT apply on OPENAI",
            ClientSpoofPrefs.resolveHeaders(null, ClientSpoofFamily.OPENAI).isEmpty(),
        )

        // Codex 是 OpenAI 档，反着来同理。
        setProfile(ClientSpoofCatalog.CODEX.id)
        assertTrue(ClientSpoofPrefs.resolveHeaders(null, ClientSpoofFamily.OPENAI).isNotEmpty())
        assertTrue(ClientSpoofPrefs.resolveHeaders(null, ClientSpoofFamily.ANTHROPIC).isEmpty())
    }

    @Test
    fun `resolveHeaders applies BOTH profiles on either family`() {
        setProfile(ClientSpoofCatalog.CURSOR.id)
        assertTrue(
            ClientSpoofPrefs.resolveHeaders(null, ClientSpoofFamily.ANTHROPIC).isNotEmpty(),
        )
        assertTrue(
            ClientSpoofPrefs.resolveHeaders(null, ClientSpoofFamily.OPENAI).isNotEmpty(),
        )
    }

    @Test
    fun `per-provider user agent beats the global profile`() {
        // 用户在某个 provider 里手填了 UA，那个 provider 就该用他填的。
        // 全局伪装不许顶掉显式配置。
        setProfile(ClientSpoofCatalog.CODEX.id)
        val headers = ClientSpoofPrefs.resolveHeaders(
            perProviderUa = "my-own/1.0",
            family = ClientSpoofFamily.OPENAI,
        )
        assertTrue(
            "per-provider UA must suppress the global spoof",
            headers.isEmpty(),
        )
    }

    @Test
    fun `blank per-provider user agent does not suppress the profile`() {
        setProfile(ClientSpoofCatalog.CODEX.id)
        for (blank in listOf(null, "", "   ")) {
            assertTrue(
                "blank per-provider UA ($blank) must not suppress the spoof",
                ClientSpoofPrefs.resolveHeaders(blank, ClientSpoofFamily.OPENAI).isNotEmpty(),
            )
        }
    }

    @Test
    fun `custom profile uses the saved user agent`() {
        setProfile(ClientSpoofCatalog.ID_CUSTOM)
        setCustomUa("acme-cli/9.9.9")
        val headers = ClientSpoofPrefs.resolveHeaders(null, ClientSpoofFamily.OPENAI)
        assertEquals(1, headers.size)
        assertEquals("User-Agent", headers[0].first)
        assertEquals("acme-cli/9.9.9", headers[0].second)
    }

    @Test
    fun `custom profile with blank user agent is inert`() {
        setProfile(ClientSpoofCatalog.ID_CUSTOM)
        setCustomUa("")
        assertTrue(
            "empty custom UA must be inert, not send an empty User-Agent",
            ClientSpoofPrefs.resolveHeaders(null, ClientSpoofFamily.OPENAI).isEmpty(),
        )
    }

    // ── 3. 线上层（真发请求） ──────────────────────────────────────

    @Test
    fun `codex spoof puts originator and codex UA on the wire`() {
        setProfile(ClientSpoofCatalog.CODEX.id)
        val recorded = sendWithSpoof(ClientSpoofFamily.OPENAI)

        val ua = recorded.headers["User-Agent"]
        assertNotNull("User-Agent missing on the wire", ua)
        assertTrue("UA should look like Codex, was: $ua", ua!!.startsWith("codex_cli_rs/"))
        assertEquals(
            "originator is Codex's core fingerprint and must be present",
            "codex_cli_rs",
            recorded.headers["originator"],
        )
    }

    @Test
    fun `claude code spoof puts x-app cli on the wire`() {
        setProfile(ClientSpoofCatalog.CLAUDE_CODE.id)
        val recorded = sendWithSpoof(ClientSpoofFamily.ANTHROPIC)

        val ua = recorded.headers["User-Agent"]
        assertTrue("UA should look like Claude Code, was: $ua", ua!!.startsWith("claude-cli/"))
        assertEquals("cli", recorded.headers["x-app"])
    }

    @Test
    fun `copilot spoof puts the whole integration header set on the wire`() {
        // Copilot 是成套的，缺一个反而更像伪造 —— 这条专门钉住"成套"。
        setProfile(ClientSpoofCatalog.GITHUB_COPILOT.id)
        val recorded = sendWithSpoof(ClientSpoofFamily.OPENAI)

        assertEquals("vscode-chat", recorded.headers["Copilot-Integration-Id"])
        assertNotNull("Editor-Version missing", recorded.headers["Editor-Version"])
        assertNotNull("Editor-Plugin-Version missing", recorded.headers["Editor-Plugin-Version"])
        assertTrue(
            recorded.headers["User-Agent"]!!.startsWith("GitHubCopilotChat/"),
        )
    }

    @Test
    fun `spoof does not touch protocol headers`() {
        // 最要命的一条：伪装层不许动决定请求语义的头。
        // anthropic-version 写错上游直接 400，anthropic-beta 乱加会让响应
        // 格式跟解析器对不上 —— 比被 403 更难查。
        setProfile(ClientSpoofCatalog.CLAUDE_CODE.id)
        val recorded = sendWithSpoof(
            ClientSpoofFamily.ANTHROPIC,
            preSetHeaders = mapOf(
                "anthropic-version" to "2023-06-01",
                "anthropic-beta" to "extended-cache-ttl-2025-04-11",
            ),
        )
        assertEquals("2023-06-01", recorded.headers["anthropic-version"])
        assertEquals("extended-cache-ttl-2025-04-11", recorded.headers["anthropic-beta"])
    }

    @Test
    fun `no spoof means no spoof headers`() {
        setProfile(ClientSpoofCatalog.ID_OFF)
        val recorded = sendWithSpoof(ClientSpoofFamily.OPENAI)

        assertNull(
            "originator must not leak when disguise is off",
            recorded.headers["originator"],
        )
        assertFalse(
            "UA must not look like a spoofed client when off",
            recorded.headers["User-Agent"]!!.startsWith("codex_cli_rs/"),
        )
    }

    @Test
    fun `explicit off snapshot overrides stale worker cache on the wire`() {
        setProfile(ClientSpoofCatalog.CODEX.id)
        val recorded = sendWithSpoof(ClientSpoofFamily.OPENAI,
            spoofSettings = ClientSpoofSettings())
        assertNull(recorded.getHeader("originator"))
        assertEquals("Minis/test (Android 14; Test)", recorded.getHeader("User-Agent"))
    }

    @Test
    fun `request snapshot wins over changed process global settings`() {
        val pinned = ClientSpoofSettings("codex")
        setProfile(ClientSpoofCatalog.CLAUDE_CODE.id)
        val recorded = sendWithSpoof(ClientSpoofFamily.OPENAI, spoofSettings = pinned)
        assertEquals("codex_cli_rs", recorded.getHeader("originator"))
        assertEquals(ClientSpoofCatalog.CODEX.userAgent, recorded.getHeader("User-Agent"))
        assertNull(recorded.getHeader("x-app"))
    }

    @Test
    fun `custom request snapshot is independent of cached custom user agent`() {
        setProfile(ClientSpoofCatalog.ID_CUSTOM)
        setCustomUa("stale-cli/1")
        val recorded = sendWithSpoof(ClientSpoofFamily.OPENAI,
            spoofSettings = ClientSpoofSettings("custom", "new-cli/2"))
        assertEquals("new-cli/2", recorded.getHeader("User-Agent"))
        assertNull(recorded.getHeader("originator"))
    }

    @Test
    fun `oauth opt out preserves its identity even with codex snapshot`() {
        val recorded = sendWithSpoof(ClientSpoofFamily.OPENAI,
            preSetHeaders = mapOf("User-Agent" to "oauth-client/1", "originator" to "oauth-client"),
            spoofSettings = ClientSpoofSettings("codex"), defaultUserAgent = null)
        assertEquals("oauth-client/1", recorded.getHeader("User-Agent"))
        assertEquals("oauth-client", recorded.getHeader("originator"))
    }

    @Test
    fun `provider explicit user agent still suppresses whole snapshot`() {
        val recorded = sendWithSpoof(ClientSpoofFamily.OPENAI,
            spoofSettings = ClientSpoofSettings("codex"), customUserAgent = "provider-cli/3")
        assertEquals("provider-cli/3", recorded.getHeader("User-Agent"))
        assertNull(recorded.getHeader("originator"))
    }

    // ── helpers ───────────────────────────────────────────────────

    /**
     * 真发一个请求，返回服务端实际收到的那个请求。
     *
     * 走的是和 provider 完全一样的路径：`applyUserAgentOverride` 是唯一
     * 注入点，这里调它就是在测线上行为，不是测一份平行实现。
     */
    private fun sendWithSpoof(
        family: ClientSpoofFamily,
        preSetHeaders: Map<String, String> = emptyMap(),
        spoofSettings: ClientSpoofSettings? = null,
        defaultUserAgent: String? = "Minis/test (Android 14; Test)",
        customUserAgent: String? = null,
    ): okhttp3.mockwebserver.RecordedRequest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        var builder = Request.Builder()
            .url(server.url("/v1/messages"))
            .post(
                "{}".toRequestBody("application/json".toMediaType()),
            )
        for ((k, v) in preSetHeaders) builder.header(k, v)
        builder = builder.applyUserAgentOverride(
            customUserAgent = customUserAgent,
            defaultUserAgent = defaultUserAgent,
            spoofFamily = family,
            spoofSettings = spoofSettings,
        )
        OkHttpClient().newCall(builder.build()).execute().close()
        return server.takeRequest()
    }

    /** Test-only cache mutation; always restored by tearDown. */
    private fun setSettings(settings: ClientSpoofSettings) {
        val f = ClientSpoofPrefs::class.java.getDeclaredField("cachedSettings")
        f.isAccessible = true
        f.set(ClientSpoofPrefs, settings)
    }

    private fun setProfile(id: String) {
        setSettings(ClientSpoofPrefs.snapshot().copy(profileId = id))
    }

    private fun setCustomUa(ua: String) {
        setSettings(ClientSpoofPrefs.snapshot().copy(customUserAgent = ua))
    }
}

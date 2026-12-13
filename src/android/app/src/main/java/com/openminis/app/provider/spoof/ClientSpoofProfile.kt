package com.openminis.app.provider.spoof

/**
 * [T-client-spoof] 伪装成主流 AI 编程客户端。
 *
 * 为什么需要这东西：中转站（relay）经常按 User-Agent / 特征 header 做白名单，
 * 只放行官方 CLI 的流量，看到 `Minis/x.y` 这种自家 UA 直接 403 或者降级。
 * 用户没别的办法，只能让 App 假装自己是那个客户端。
 *
 * 设计约束（踩过的坑，别乱改）：
 *
 * 1. **只伪装"身份"，不伪装"协议"**。这里加的 header 必须全是客户端标识类的
 *    （UA / originator / integration-id 这种），**绝对不能**动
 *    `anthropic-beta`、`anthropic-version`、`content-type` 这类决定请求语义的
 *    头。动了语义头，上游可能返回跟请求体对不上的响应，比被 403 更难查。
 *
 * 2. **版本号写死但注明来源**。伪装成 `claude-cli/2.1.346` 而实际发的是别的
 *    版本的 body，上游真要较真能查出来。但中转站的白名单基本只做前缀/正则
 *    匹配，所以写死一个较新的版本号是够用的。每个 profile 的 note 都注明
 *    证据来源，以后要更新就改这一个常量。
 *
 * 3. **family 决定"这个档位对谁有意义"**。Claude Code 的 UA 发给 OpenAI 兼容
 *    端点毫无意义（甚至可能被当成异常流量），反之亦然。UI 上按 family 分组，
 *    请求侧也按 family 过滤，避免用户选错组合。
 *
 * 4. **不碰 OAuth 路径**。Antigravity / Codex OAuth / Claude OAuth 的 UA 是
 *    跟 access token 绑定的，改了会被判 token 与客户端不匹配。这条约束由
 *    UserAgentOverride.applyUserAgentOverride 的 `defaultUserAgent = null`
 *    语义保证 —— 传 null 的调用点本来就表示"别碰我的 UA"，伪装也一并不碰。
 *
 * 5. **不编造**。没有确凿来源的客户端，UA 值一律标注"未核实"，并且只放
 *    最保守的前缀形式。伪造一个上游不认识的 UA 只会让风控更迷惑。
 */
enum class ClientSpoofFamily {
    /** Anthropic Messages API 系（Claude Code 及各类 Claude 中转）。 */
    ANTHROPIC,

    /** OpenAI Chat Completions / Responses API 系（Codex、Cursor、Copilot…）。 */
    OPENAI,

    /** 两家都能用（客户端本身同时支持 Anthropic 与 OpenAI 协议）。 */
    BOTH,
}

/**
 * 一个伪装档位。
 *
 * @param id 稳定标识，持久化用。**改名等于用户设置丢失**，加新档位只能追加。
 * @param displayName UI 显示名。
 * @param family 这个档位对哪一类端点有意义。
 * @param userAgent 完整 User-Agent 值，非空。
 * @param extraHeaders 附加的身份特征头，按顺序应用（后写的覆盖先写的）。
 * @param note UI 上的小字说明，讲清这档位伪装的是什么、版本来源。
 * @param verified true = 已从上游源码或真实抓包核实；false = 社区流传/推测。
 */
data class ClientSpoofProfile(
    val id: String,
    val displayName: String,
    val family: ClientSpoofFamily,
    val userAgent: String,
    val extraHeaders: List<Pair<String, String>> = emptyList(),
    val note: String = "",
    val verified: Boolean = false,
) {
    /**
     * 合并后的全部 header（含 UA），顺序固定：先 UA 再附加头。
     * 附加头不允许覆盖 User-Agent —— UA 只从 [userAgent] 来，免得一个
     * profile 里出现两个真值来源。
     */
    val allHeaders: List<Pair<String, String>>
        get() = buildList {
            add("User-Agent" to userAgent)
            for ((k, v) in extraHeaders) {
                if (!k.equals("User-Agent", ignoreCase = true)) add(k to v)
            }
        }
}

/**
 * [T-client-spoof] 档位目录。
 *
 * 全部字符串都来自上游源码或真实中转站测试代码的核实，每个条目的 note 里
 * 标了来源。找不到确凿证据的客户端明确标注 [ClientSpoofProfile.verified]
 * 为 false —— 不为了让表格好看而编造。
 */
object ClientSpoofCatalog {

    /** 关闭伪装，回到 Minis 自己的 UA。 */
    const val ID_OFF = "off"

    /** 自定义：用户自己填 UA（复用 provider 级 customUserAgent 的那套逻辑）。 */
    const val ID_CUSTOM = "custom"

    // ── Anthropic 系 ────────────────────────────────────────────────

    /**
     * Claude Code（官方 CLI）。
     *
     * **已核实**。UA 格式 `claude-cli/<version> (external, cli)`：
     * - 括号里的 `(external, cli)` 是官方 CLI 的固定形态，多个中转站的
     *   测试用例都拿它当"合法官方客户端"的样例（Wei-Shaw/sub2api 的
     *   identity_service_user_agent_validation_test.go 里
     *   `{"official_cli", "claude-cli/2.1.220 (external, cli)", true}`）。
     * - 版本号 2.1.346 取自 npm 上 @anthropic-ai/claude-code 的最新发布。
     * - `x-app: cli` 是 Claude Code 用来区分 CLI 流量与 SDK 流量的头，
     *   中转站 claude-code-hub 的 client-detector 测试里按这个判定。
     *
     * **不加 anthropic-beta**：`claude-code-20250219` 这个 beta 标记会改变
     * 上游返回的字段集合，在 API-key 路径上打开它可能让老中转站直接报错。
     * 这个 beta 由 AnthropicProvider 自己的逻辑决定，伪装层不插手。
     *
     * **加 x-stainless-\***：这些是 Anthropic 官方 SDK 的运行时指纹头，
     * 真实 Claude Code 一定带全套。头名取自 @anthropic-ai/sdk 的
     * internal/detect-platform.js（X-Stainless-Lang / OS / Arch /
     * Runtime / Runtime-Version / Package-Version）。只补这几个稳定的，
     * `x-stainless-retry-count` 这类逐请求变化的不放 —— 写死一个反而假。
     */
    val CLAUDE_CODE = ClientSpoofProfile(
        id = "claude_code",
        displayName = "Claude Code",
        family = ClientSpoofFamily.ANTHROPIC,
        userAgent = "claude-cli/2.1.346 (external, cli)",
        extraHeaders = listOf(
            "x-app" to "cli",
            "x-stainless-lang" to "js",
            "x-stainless-os" to "Linux",
            "x-stainless-arch" to "x64",
            "x-stainless-runtime" to "node",
            "x-stainless-runtime-version" to "v22.11.0",
            "x-stainless-package-version" to "0.68.0",
        ),
        note = "Anthropic 官方 CLI。UA 与 x-app 已核实，版本取自 npm 最新发布。",
        verified = true,
    )

    /**
     * ZCode —— 兼容 Anthropic Messages 协议的第三方 Claude 客户端。
     *
     * **未核实**：这个客户端比较小众，没找到可引用的上游源码或抓包。
     * UA 用最保守的 `<name>/<version>` 形式 —— 前缀匹配型白名单认这个，
     * 严格校验型白名单反正也不会放行一个它不认识的客户端。
     * 如果你的中转站认的是别的字符串，用「自定义 UA」档位手填更靠谱。
     */
    val ZCODE = ClientSpoofProfile(
        id = "zcode",
        displayName = "ZCode",
        family = ClientSpoofFamily.ANTHROPIC,
        userAgent = "zcode/1.0.0",
        note = "Anthropic 兼容客户端。UA 形式未核实，仅做前缀匹配用。",
        verified = false,
    )

    // ── OpenAI 系 ──────────────────────────────────────────────────

    /**
     * Codex CLI（OpenAI 官方 Rust CLI）。
     *
     * **已核实**，这是所有伪装里最值得做的一个 —— Codex 的中转站生态最大。
     *
     * UA 构造在 codex-rs/login/src/auth/default_client.rs 的
     * `get_codex_user_agent()`：
     *   `format!("{}/{build_version} ({} {}; {}) {}", originator, os_type,
     *            os_version, arch, user_agent())`
     * 即 `codex_cli_rs/<ver> (Linux <kernel>; x86_64) <terminal_token>`。
     *
     * `originator` 头是关键：`DEFAULT_ORIGINATOR = "codex_cli_rs"`（同一文件
     * 第 42 行），`add_originator_header()` 会把它塞进请求头。很多中转站
     * 只查这个头不查 UA，所以两个都得带。
     *
     * 注意 **下划线** `codex_cli_rs`，不是 `codex-cli`。社区实测（cc-switch
     * 的 userAgentPresets.ts 注释）明确记录：`codex-cli` 会被 403，
     * 必须用带下划线的官方 originator 形态。
     *
     * 平台串写 Linux 而不是 Android：Codex CLI 没有 Android 构建，写 Android
     * 反而露馅。`vscode/1.96.2` 是它在 VS Code 终端里跑时的 terminal token
     * （terminal-detection/src/lib.rs 的 `TerminalName::VsCode` 分支）。
     */
    val CODEX = ClientSpoofProfile(
        id = "codex",
        displayName = "Codex CLI",
        family = ClientSpoofFamily.OPENAI,
        userAgent = "codex_cli_rs/0.66.0 (Linux 6.8.0; x86_64) vscode/1.96.2",
        extraHeaders = listOf(
            "originator" to "codex_cli_rs",
        ),
        note = "OpenAI 官方 Rust CLI。originator 头是核心指纹，多数中转站认这个。",
        verified = true,
    )

    /**
     * OpenCode 2.x（sst/opencode）。
     *
     * **部分核实**：查过 sst/opencode 的 packages/ai（协议层）和
     * packages/ai-rs（Rust 端口），**opencode 本身不设自定义 UA** ——
     * 它走 Vercel AI SDK，UA 是 SDK 默认的 `ai/<version>`。所以这里给的
     * `opencode/2.x` 不是它的真实 UA，只是"名字对得上"的前缀形式。
     *
     * 更要紧的一条实话：opencode 的免费层网关按 **JA4 TLS 指纹**判客户端
     * （TLS ClientHello 的 cipher 组合），光改 UA 骗不过去 —— OkHttp 的
     * TLS 栈和 Bun 的不是一回事。所以这个档位只对"查 UA 的普通中转站"
     * 有效，对 opencode 官方网关无效。
     *
     * 版本号 1.19.6 / 2.x 取自 npm 上 opencode-ai 的发布序列（1.x 是当前
     * 主线，2.x 是重构后的大版本）。要精确值请用自定义档位。
     */
    val OPENCODE = ClientSpoofProfile(
        id = "opencode",
        displayName = "OpenCode 2.x",
        family = ClientSpoofFamily.OPENAI,
        userAgent = "opencode/2.0.1",
        extraHeaders = listOf(
            "x-opencode-client" to "cli",
        ),
        note = "开源编程 agent。本身不设自定义 UA；对按 UA 白名单的中转站有效，官方免费网关按 TLS 指纹判定，改 UA 无效。",
        verified = false,
    )

    /**
     * OpenCode 1.x —— 老版本 UA，部分老中转站的白名单还停在 1.x。
     * 同 [OPENCODE] 的说明，前缀形式而非真实 UA。
     */
    val OPENCODE_V1 = ClientSpoofProfile(
        id = "opencode_v1",
        displayName = "OpenCode 1.x",
        family = ClientSpoofFamily.OPENAI,
        userAgent = "opencode/1.19.6",
        extraHeaders = listOf(
            "x-opencode-client" to "cli",
        ),
        note = "OpenCode 老版本标识，兼容只放行 1.x 的中转站。",
        verified = false,
    )

    /**
     * DeepSeek Harness —— DeepSeek 的 agent 框架。
     *
     * **未核实**：没找到公开发布的可引用 UA。用保守的 `<name>/<version>`。
     */
    val DEEPSEEK_HARNESS = ClientSpoofProfile(
        id = "deepseek_harness",
        displayName = "DeepSeek Harness",
        family = ClientSpoofFamily.OPENAI,
        userAgent = "deepseek-harness/1.0.0",
        note = "DeepSeek agent 框架标识。UA 形式未核实。",
        verified = false,
    )

    /**
     * Cursor —— 最流行的 AI IDE，中转站白名单里几乎必有。
     *
     * **未核实**：Cursor 闭源，社区流传 `cursor/<x.y.z>`。UA 形式按社区
     * 共识取 `cursor/0.45.11`，附加头 `X-Cursor-Client-Version` 是社区
     * 抓包常见的配套项，但没拿到官方源码佐证。
     */
    val CURSOR = ClientSpoofProfile(
        id = "cursor",
        displayName = "Cursor",
        family = ClientSpoofFamily.BOTH,
        userAgent = "cursor/0.45.11",
        extraHeaders = listOf(
            "X-Cursor-Client-Version" to "0.45.11",
        ),
        note = "AI IDE，Anthropic / OpenAI 双协议。UA 取自社区抓包，未获官方源码佐证。",
        verified = false,
    )

    /**
     * pi / omp —— 轻量 CLI agent。
     *
     * **未核实**：pi 是 badlogic/pi-mono 那套，omp 是 oh-my-pi。
     * npm 上 oh-my-pi 存在（0.2.0），但没确认它发什么 UA。
     */
    val PI_OMP = ClientSpoofProfile(
        id = "pi_omp",
        displayName = "pi / omp",
        family = ClientSpoofFamily.OPENAI,
        userAgent = "oh-my-pi/0.2.0",
        note = "轻量 CLI agent。UA 形式未核实。",
        verified = false,
    )

    /**
     * Kilo Code —— Cline 的分支，VS Code 插件形态。
     *
     * **已核实**：Kilo 的网关侧 UA 常量在
     * packages/kilo-gateway/src/api/constants.ts：
     *   `USER_AGENT_BASE = "opencode-kilo-provider"`
     * 但那是**网关**（Kilo 自己的 API 网关）用的。走第三方中转时，社区
     * 实测（cc-switch 的 userAgentPresets.ts 注释，PR #3671 对
     * api.kimi.com/coding 的 curl 实测）确认 `Kilo-Code/` 前缀能通过
     * UA 白名单，而 `codex-cli` 会被 403。所以这里用白名单实测通过的
     * `Kilo-Code/1.0`，不是网关那个值。
     */
    val KILO = ClientSpoofProfile(
        id = "kilo",
        displayName = "Kilo Code",
        family = ClientSpoofFamily.BOTH,
        userAgent = "Kilo-Code/1.0",
        note = "VS Code 插件，Cline 分支。Kilo-Code 前缀经中转站白名单实测通过。",
        verified = true,
    )

    /**
     * Cline —— 老牌 VS Code 编程 agent。
     *
     * **已核实**：sdk/packages/llms/src/providers/cline-client-headers.ts 的
     * `buildClineClientHeaders()`：
     *   `"User-Agent": \`Cline/${clientVersion}\``
     * 外加一整套 `X-CLIENT-TYPE` / `X-CLIENT-VERSION` / `X-PLATFORM` /
     * `X-PLATFORM-VERSION` / `X-IS-MULTIROOT`，以及默认的
     * `HTTP-Referer: https://cline.bot` + `X-Title: Cline`
     * （同目录 request-headers.ts 的 DEFAULT_CLINE_REQUEST_HEADERS）。
     * 整套一起带才像 —— 真实 Cline 请求一定带全套。
     */
    val CLINE = ClientSpoofProfile(
        id = "cline",
        displayName = "Cline",
        family = ClientSpoofFamily.BOTH,
        userAgent = "Cline/3.2.0",
        extraHeaders = listOf(
            "HTTP-Referer" to "https://cline.bot",
            "X-Title" to "Cline",
            "X-IS-MULTIROOT" to "false",
            "X-CLIENT-TYPE" to "cline-sdk",
            "X-CLIENT-VERSION" to "3.2.0",
            "X-PLATFORM" to "vscode",
            "X-PLATFORM-VERSION" to "1.96.2",
        ),
        note = "VS Code 编程 agent。整套 X-CLIENT-* 头来自上游源码，缺一个反而可疑。",
        verified = true,
    )

    /**
     * Roo Code —— Cline 的另一个分支。
     *
     * **已核实**：src/api/providers/openai-codex.ts 里：
     *   `originator: "roo-code"`
     *   `"User-Agent": \`roo-code/${Package.version} (${os.platform()} ${os.release()}; ${os.arch()}) node/${process.version.slice(1)}\``
     * 注意 originator 是 `roo-code`（连字符），跟 UA 前缀一致。
     */
    val ROO = ClientSpoofProfile(
        id = "roo",
        displayName = "Roo Code",
        family = ClientSpoofFamily.BOTH,
        userAgent = "roo-code/3.20.0 (linux 6.8.0; x64) node/22.11.0",
        extraHeaders = listOf(
            "originator" to "roo-code",
        ),
        note = "VS Code 编程 agent，Cline 分支。originator 与 UA 格式均来自上游源码。",
        verified = true,
    )

    /**
     * Trae —— 字节跳动的 AI IDE。
     *
     * **未核实**：闭源，没找到可引用的 UA。用保守形式。
     */
    val TRAE = ClientSpoofProfile(
        id = "trae",
        displayName = "Trae",
        family = ClientSpoofFamily.BOTH,
        userAgent = "Trae/1.0.0",
        note = "字节跳动 AI IDE。UA 形式未核实。",
        verified = false,
    )

    /**
     * GitHub Copilot Chat —— 指纹最复杂的一个，五个头一起看。
     *
     * **已核实**，而且是硬证据：@vscode/copilot-api 包 dist/index.js 的
     * `_mixinHeaders()` 原样写着：
     *   `r["X-GitHub-Api-Version"] = "2026-08-01"`
     *   `r["Editor-Plugin-Version"] = \`copilot-chat/${version}\``
     *   `r["Editor-Version"] = \`vscode/${vscodeVersion}\``
     *   `r["Copilot-Integration-Id"] = t`  // prod + 有授权 → "vscode-chat"
     *
     * 关键细节：同一个文件里，构造函数**明确禁止**把 integrationId 设成
     * `vscode-chat` 或 `code-oss`（"reserved and cannot be used"），
     * 那个值是服务端在授权通过后自己填的。但我们是伪造请求，目标就是
     * 让中转站看到 `vscode-chat` —— 所以这里照填。这不会影响我们自己的
     * 认证（我们用的是用户自己的 API key，不走 Copilot 的 token 体系）。
     *
     * 四个附加头必须成套：单独改 UA 而 Editor-Version 还是 Minis 的，
     * 反而比不伪装更容易被识别。
     */
    val GITHUB_COPILOT = ClientSpoofProfile(
        id = "github_copilot",
        displayName = "GitHub Copilot",
        family = ClientSpoofFamily.OPENAI,
        userAgent = "GitHubCopilotChat/0.44.0",
        extraHeaders = listOf(
            "Copilot-Integration-Id" to "vscode-chat",
            "Editor-Version" to "vscode/1.96.2",
            "Editor-Plugin-Version" to "copilot-chat/0.44.0",
            "X-GitHub-Api-Version" to "2026-08-01",
        ),
        note = "VS Code Copilot Chat。四个头成套，取值全部来自 @vscode/copilot-api 源码。",
        verified = true,
    )

    /**
     * Grok CLI —— xAI 的命令行。
     *
     * **未核实**：npm 上的 `grok-cli` 是个第三方 wrapper（把 Grok 包装成
     * Anthropic 兼容代理再跑 claude-code），不是 xAI 官方发布。xAI 官方
     * CLI 的 UA 没找到可引用来源。用保守形式。
     */
    val GROK_CLI = ClientSpoofProfile(
        id = "grok_cli",
        displayName = "Grok CLI",
        family = ClientSpoofFamily.OPENAI,
        userAgent = "grok-cli/1.0.0",
        note = "xAI CLI 标识。官方 UA 形式未核实。",
        verified = false,
    )

    /**
     * 全部可选档位，顺序即 UI 顺序。
     * 追加新档位只能加在末尾 —— 前面顺序变了老用户的选择位置会跳。
     */
    val ALL: List<ClientSpoofProfile> = listOf(
        CLAUDE_CODE,
        CODEX,
        GITHUB_COPILOT,
        CURSOR,
        OPENCODE,
        OPENCODE_V1,
        CLINE,
        ROO,
        KILO,
        TRAE,
        GROK_CLI,
        DEEPSEEK_HARNESS,
        PI_OMP,
        ZCODE,
    )

    private val byId: Map<String, ClientSpoofProfile> = ALL.associateBy { it.id }

    /** 按 id 查档位。未知 id（含 off/custom）返回 null。 */
    fun find(id: String?): ClientSpoofProfile? {
        if (id.isNullOrBlank()) return null
        return byId[id]
    }

    /** 这个档位能不能用在给定 family 的端点上。 */
    fun isApplicable(profile: ClientSpoofProfile, family: ClientSpoofFamily): Boolean =
        profile.family == family || profile.family == ClientSpoofFamily.BOTH
}

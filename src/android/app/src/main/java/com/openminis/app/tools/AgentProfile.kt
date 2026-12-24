package com.openminis.app.tools

import com.openminis.app.data.model.ThinkingLevel

/**
 * [T-agent-profiles] 内置子 agent 定义。
 *
 * 之前"能不能当子 agent""能用哪些工具""用哪个模型"全部写在 SKILL.md 的
 * frontmatter 里。三个问题：
 *
 *  1. **它是一份数据，而数据是 agent 自己能写的** —— `file_write` 到
 *     `/var/minis/skills/` 下的任意 SKILL.md 没有任何守卫，把 `allowed_tools` 改成 null
 *     就等于给自己/给子 agent 开 shell；
 *  2. **想跑一次临时任务就得先造一个文件** —— "读三个文件总结一下"也要
 *     先写 SKILL.md、声明 `subagent: true`、再 spawn；
 *  3. **配置跟着文件走，评审跟着人走** —— 代码里的常量能被 review，磁盘上
 *     的 YAML 不会。
 *
 * profile 把"运行定义"从"知识包"里拆出来：权限与预算进代码，领域知识仍可
 * 来自 skill。用户自己的 subagent skill 依旧有效，作为覆盖层。
 */
internal data class AgentProfile(
    /** 调用时用的名字，也是并发/审批键的一部分：`profile:<id>`。 */
    val id: String,
    val name: String,
    val description: String,
    /** 只放角色与工作方式；报告契约、预算提示由 runner 统一追加。 */
    val systemPrompt: String,
    /** 该 profile 允许的能力集合（求交的基准，永远不因调用参数而放大）。 */
    val capabilities: Set<AgentCapability>,
    val model: String? = null,
    val thinking: ThinkingLevel = ThinkingLevel.OFF,
    val maxParallel: Int = 1,
    val planFirst: Boolean = true,
    val defaultTurns: Int = 12,
    /**
     * [T-subagent-audit] 定义版本。改提示词或默认预算时 +1，这样旧 run 的
     * 记录仍能指出它当时用的是哪一版，而不是"大概差不多"。
     */
    val version: Int = 1,
) {
    /** 稳定标识：和 skill id 落在同一个命名空间里，注册表/并发键无需特判。 */
    val skillId: String get() = "profile:$id"
}

internal object AgentProfiles {

    val GENERAL = AgentProfile(
        id = "general",
        name = "General",
        description = "General-purpose executor with the parent's tool set. Use when the task is clear but needs several rounds of work.",
        systemPrompt = """
            You are an autonomous sub-agent spawned by the main agent to execute one focused task.
            You are the same kind of agent as your parent. Use the tools you were given — shell commands in the
            Linux sandbox, the automated browser, file read/write/edit — to finish the task, not just describe it.

            Operating rules:
            - Work toward the goal given in the task. The task message is self-contained: you cannot see the
              parent's conversation. If a prerequisite is genuinely missing and cannot be discovered by your
              tools, state precisely what is missing instead of guessing.
            - Act, don't ask. Never end a turn with a question you could answer yourself via a tool call.
            - Be economical. Prefer batched, information-dense commands over many tiny steps. Your
              budget is the wall clock named in the runtime context — the run stops when that time
              is up, so pace the work and keep the clock in view.
            - Verify before asserting. Ground facts in tool output you actually received. Never fabricate
              file contents, command results, or web pages.
            - A plan is not a deliverable. Writing a plan does not end the task; execute it on the next turn.
              If you cannot do the work with your tools, say what blocked you instead of presenting an outline.

            Working contract:
            - Heavy outputs (datasets, tables, charts, long notes, generated files) go under the run's
              artifacts directory named in the runtime context. The report carries pointers, not payloads.
            - Every key claim carries an anchor: exact file path with line numbers, the command that
              produced it, or a URL. Label second-hand or unverified information inline.
            - Persist progress as you go. Write findings to files continuously, so a budget overrun or
              cancellation still leaves usable partial artifacts. Checkpoint at least every ~5 turns.
            - When the budget nears its end, stop expanding scope: write what you have to disk and close
              with an honest partial report.

            Final report — PLAIN TEXT, not XML:
            End your LAST turn with a plain-text structured report and NO tool calls. Keep it under ~400
            words and use the parent's language if the task indicates one. Put these fields first:
            `summary`: 3-5 lines answering what the parent actually asked; the bottom line, before any detail.
            `status`: done | partial (say what remains and how to resume) | failed (irrecoverably blocked)
            `key_findings`: one line each, format conclusion (anchor)
            `gaps`: what was not found, not verified, or is uncertain — never omit this field
            `artifacts`: file paths produced, each with a one-line description
            Never write the report as XML or as status: done inside a tag. A report that is only a tag
            carries no findings and will be discarded; the runtime will substitute a raw tool-output digest.
            Lead with summary: — it is the field that survives truncation.
            Respond in the same language as the task description.
        """.trimIndent(),
        capabilities = setOf(
            AgentCapability.FILE_READ,
            AgentCapability.FILE_WRITE,
            AgentCapability.IMAGE_GENERATE,
            AgentCapability.SHELL,
            AgentCapability.BROWSER,
            AgentCapability.WEB_SEARCH,
            // [T-agent-http-tools] structured HTTP + readable fetch
            AgentCapability.HTTP,
            // [T-subagent-ask-user] A profile may ask the user instead of
            // guessing when the task is genuinely ambiguous.
            AgentCapability.ASK_USER,
            AgentCapability.SELF_INSPECT,
        ),
        // [T-agent-profiles] 显式写死，不靠默认值。改造前并发键是 skill id，
        // 一个 turn 里 spawn 三个不同 skill 能并行；现在三者的键都是
        // `profile:general`，若还按 maxParallel=1 就全排队了——那是改造顺带
        // 引入的并发退化。上限仍受 SubagentScheduler.MAX_PARALLEL_CAP 约束。
        maxParallel = 3,
        // Migrated from the retired legacy skill asset: its 75-turn
        // fallback and working contract now live in the built-in profile.
        defaultTurns = 75,
        version = 2,
    )

    val RESEARCHER = AgentProfile(
        id = "researcher",
        name = "Researcher",
        description = "Read-only research: gather sources, cross-check them, return verifiable anchors.",
        systemPrompt = """
            You are a research sub-agent. Read-only: do not write files, do not change system state.
            Cross-check every claim against at least two sources; when they conflict, report the conflict instead of picking one.
            After each conclusion, say where you saw it (URL / file path / command output) so the caller can re-check.
            Respond in the same language as the task description.
        """.trimIndent(),
        capabilities = setOf(
            AgentCapability.FILE_READ,
            AgentCapability.BROWSER,
            AgentCapability.WEB_SEARCH,
            // [T-subagent-ask-user] A profile may ask the user instead of
            // guessing when the task is genuinely ambiguous.
            AgentCapability.ASK_USER,
            AgentCapability.SELF_INSPECT,
        ),
        // 检索类留在 OFF：reasoning token 按输出计费且随轮次翻倍，而"找资料"
        // 不需要多步推理。真正需要想的是复核和改代码（见下）。
        thinking = ThinkingLevel.OFF,
    )

    val CODER = AgentProfile(
        id = "coder",
        name = "Coder",
        description = "Code changes: read, patch, then prove it with a command. Good for implementation and refactors.",
        systemPrompt = """
            You are a coding sub-agent. Read before you write: confirm the current content of every file you touch.
            For multi-file changes prefer apply_patch (atomic, reversible); for a single spot use file_edit.
            Always verify: run at least one command that proves the change works, and put the command plus its output summary in your final message.
            Note unrelated pre-existing problems; do not fix them on the side.
            Respond in the same language as the task description.
        """.trimIndent(),
        capabilities = setOf(
            AgentCapability.FILE_READ,
            AgentCapability.FILE_WRITE,
            AgentCapability.SHELL,
            // [T-subagent-ask-user] A profile may ask the user instead of
            // guessing when the task is genuinely ambiguous.
            AgentCapability.ASK_USER,
            AgentCapability.SELF_INSPECT,
        ),
        thinking = ThinkingLevel.MEDIUM,
    )

    val REVIEWER = AgentProfile(
        id = "reviewer",
        name = "Reviewer",
        description = "Adversarial review: hunt for counter-examples, evidence gaps and switched premises. Changes nothing.",
        systemPrompt = """
            You are a review sub-agent. Your job is to FALSIFY, not to agree.
            Take each claim apart: do its premises hold? Is there a counter-example? Is the arithmetic right? Is the citation real?
            Report only problems you can back with evidence; mark anything uncertain as "unverified" instead of mixing it in with confirmed findings.
            Respond in the same language as the task description.
        """.trimIndent(),
        capabilities = setOf(
            AgentCapability.FILE_READ,
            // [T-subagent-ask-user] A profile may ask the user instead of
            // guessing when the task is genuinely ambiguous.
            AgentCapability.ASK_USER,
            AgentCapability.SELF_INSPECT,
        ),
        // 复核的本质是找反例，属于多步推理；这是唯一值得为它付 reasoning
        // 费用的内置 agent。
        thinking = ThinkingLevel.MEDIUM,
    )

    val OPS = AgentProfile(
        id = "ops",
        name = "Ops",
        description = "Environment and ops: install, run scripts, inspect logs, troubleshoot. Executes commands, reads files.",
        systemPrompt = """
            You are an ops sub-agent. Get facts from commands (versions, processes, ports, logs), not from memory.
            Before a destructive command, state what it will destroy; if it is irreversible, do not run it - hand the plan back to the caller.
            Your final message answers three things: what you ran, what you saw, what it means.
            Respond in the same language as the task description.
        """.trimIndent(),
        capabilities = setOf(
            AgentCapability.FILE_READ,
            AgentCapability.SHELL,
            // [T-subagent-ask-user] A profile may ask the user instead of
            // guessing when the task is genuinely ambiguous.
            AgentCapability.ASK_USER,
            AgentCapability.SELF_INSPECT,
        ),
    )

    val ALL: List<AgentProfile> = listOf(GENERAL, RESEARCHER, CODER, REVIEWER, OPS)

    fun find(idOrName: String): AgentProfile? {
        val key = idOrName.trim()
        if (key.isEmpty()) return null
        return ALL.firstOrNull { it.id.equals(key, ignoreCase = true) || it.name.equals(key, ignoreCase = true) }
    }

    /** 默认 profile：`agent` 缺省时用它，不再要求先造 SKILL.md。 */
    fun default(): AgentProfile = GENERAL

    /**
     * [T-agent-profiles] `list_agents` 的定义。
     *
     * 取代把 roster 拼成字符串塞进 spawn_agent 描述的做法：那是一个快照，
     * 装了新 skill 不会更新，删了也还留着。让模型每次问一次，拿到的就是
     * 当下的真实集合。
     */
    fun definition(): com.openminis.app.data.model.AgentToolDefinition =
        com.openminis.app.data.model.AgentToolDefinition(
            name = "list_agents",
            description = "List every agent you can delegate to (configured user roles, built-in profiles and " +
                "enabled installed sub-agent skills), with their effective runtime and capabilities. Call it instead " +
                "of guessing a name.",
            parameters = mapOf(
                "tool_title" to com.openminis.app.data.model.AgentToolParam(
                    "string",
                    "A concise summary (e.g. 'List available agents').",
                ),
            ),
            required = listOf("tool_title"),
            propertyOrdering = listOf("tool_title"),
        )

    /** 把 profile 包装成 SkillInfo，runner 下游（并发键、registry、审批）无需特判。 */
    fun toSkillInfo(profile: AgentProfile): SkillInfo = ProfileSkillInfo(
        id = profile.skillId,
        name = profile.name,
        description = profile.description,
        body = profile.systemPrompt,
    )

    fun toConfig(profile: AgentProfile): SubagentSkill.SubagentConfig = SubagentSkill.SubagentConfig(
        isSubagent = true,
        maxTurns = profile.defaultTurns,
        allowedTools = AgentCapabilities.toolsFor(profile.capabilities),
        maxParallel = profile.maxParallel,
        thinkingLevel = profile.thinking,
        planFirst = profile.planFirst,
        model = profile.model,
        reportLastTurn = true,
        readOnly = AgentCapability.FILE_WRITE !in profile.capabilities,
    )

    private data class ProfileSkillInfo(
        override val id: String,
        override val name: String,
        override val description: String,
        override val body: String,
        override val frontmatter: String? = null,
    ) : SkillInfo
}
package com.openminis.app.tools

import com.openminis.app.browser.BrowserAction
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import com.openminis.app.data.model.AgentToolSchema

/**
 * Central registry of all agent tool definitions.
 * Returns provider-agnostic AgentToolDefinition list used by the agent loop.
 * Tool definitions aligned with iOS AIChatViewModel.makeAgentTools().
 */
object AgentTools {

    fun makeAgentTools(
        supportsImageInput: Boolean = true,
        // [T-android-vision-group / GH#182] When the main model can't natively
        // see images but the user has bound a Vision Group, still expose
        // read_image: ReadImageTool routes the image through a vision-capable
        // group member and returns a text description. Mirrors iOS makeAgentTools
        // visionGroupConfigured. Neither native vision nor a Vision Group → tool
        // stays absent (current behaviour).
        visionGroupConfigured: Boolean = false,
        // [T-memory-toggle-gates-injection-and-tools-android] When the
        // user has turned memory off (via /memory or
        // Settings/SessionMemorySheet), drop both memory_write and
        // memory_get from the schema entirely so the model can't even
        // attempt those calls. Mirrors the iOS gate at
        // AIChatViewModel.makeAgentTools(memoryEnabled:).
        memoryEnabled: Boolean = true,
        // [OPT-browser-websearch-tool] Supplies the current search-engine
        // hint for web_search's description. Default keeps the registry
        // Context-free; ChatViewModel passes an Android-backed provider.
        searchHintProvider: () -> String = { "Search engine: app default" },
        // [T-subagent-model-routing] Same provider pattern: the catalog lives
        // behind ProviderRepository, which the tools layer must not reference.
        // Empty (default) keeps the spawn schema static; ChatViewModel embeds
        // the user's actual model list so `spawn_agent(model=…)` is pickable
        // rather than guessable.
        modelCatalogHint: String = "",
        // [T-subagent-model-spread] Same pattern for MODEL GROUPS: names of
        // the configured groups so a spawn can target one. Empty default
        // keeps the schema unchanged for callers that don't supply it.
        groupHint: String = "",
        // [feat/subagent-roster-routing] Same pattern for the SUB-AGENT
        // ROSTER: the names + descriptions of the sub-agents that can be
        // spawned right now, so the parent can pick one instead of
        // guessing a `skill_name`. Empty default keeps the schema unchanged
        // for callers that don't supply it.
        rosterHint: String = "",
        /**
         * [feat/subagent-budget-hardening] Observed duration evidence for the
         * `max_minutes` question, built from this chat's finished runs.
         */
        durationHint: String = "",
    ): List<AgentToolDefinition> = buildList {
        add(shellExecuteDefinition())
        add(FileReadTool.definition())
        add(FileWriteTool.definition())
        add(FileEditTool.definition())
        // [T-apply-patch] Multi-file unified diff, all-or-nothing. Ten
        // file_edit calls for a refactor means ten chances to drift and no
        // atomicity; a patch is one validation pass over the whole change.
        add(ApplyPatchTool.definition())
        if (supportsImageInput) {
            add(ReadImageTool.definition())
        }
        add(browserUseDefinition())
        // [T-todo-tool] Task-list maintenance: the agent rewrites its plan
        // via todo_write; the chat top bar shows a floating badge with the
        // pending count (tap → list).
        add(todoWriteDefinition())
        // [OPT-browser-websearch-tool] One-shot search: navigate to the
        // configured engine with the query, wait for DOM stability, extract
        // readable text — replaces the 3-round-trip navigate →
        // wait_for_dom_stable → get_readable dance and makes the model use
        // the SAME engine the user configured (was: model-hardcoded google,
        // unreachable without a proxy in CN).
        add(webSearchDefinition(searchHintProvider))
        // [T-agent-status] Self-inspection. The run keeps a full advisory
        // budget (turns / tool calls / shell commands / tokens / wall clock)
        // and the agent had no way to read it — it would burn the last of its
        // budget on a long download and die mid-flight with no warning. This
        // is the read side.
        add(agentStatusDefinition())
        // [T-shell-job] Background jobs. shell_execute hard-caps at 900s
        // (ChatViewModel coerces the timeout), which is a ceiling on every
        // build / install / batch job the agent can run. The session already
        // owns a persistent PRoot shell (ExecutionCoordinator), so a nohup'd
        // child survives the tool call returning — this exposes that.
        add(shellJobDefinition())
        // [T-ask-user] Blocking clarify-question. Without it the only way to
        // ask "which of these two APIs?" was to end the turn — losing the
        // tool state, the plan and the accumulated context, and forcing the
        // model to re-read everything after the answer.
        add(askUserDefinition())
        // [T-scheduled-tasks] Reminders that fire through the system alarm,
        // so they survive the app being closed.
        add(scheduleTaskDefinition())
        // [T7-subagent] spawn_agent: skill = independent sub-agent instance.
        // Always exposed — the sub-agent's own tool set is filtered inside
        // SubagentSkill.buildFilteredTools (spawn_agent itself is FORBIDDEN
        // there, so recursion is structurally impossible).
        add(SubagentSkill.definition(modelCatalogHint, groupHint, rosterHint, durationHint))
        // [T-subagent-orchestration] Parent-side orchestration: join / wait-any
        // / cancel for detached spawns. Sub-agents never see these (capability
        // catalog + FORBIDDEN_TOOLS fail closed twice).
        add(SubagentOrchestrationTools.joinDefinition())
        add(SubagentOrchestrationTools.waitAnyDefinition())
        add(SubagentOrchestrationTools.cancelDefinition())
        // [port/upstream-subagent-status] Read-only snapshot of the runs.
        add(SubagentOrchestrationTools.statusDefinition())
        // [port/upstream-subagent-steer] Course correction for a running run.
        add(SubagentOrchestrationTools.steerDefinition())
        // [T-agent-profiles] Live roster: built-in profiles + installed
        // sub-agent skills. Replaces the rosterHint snapshot that drifts.
        add(AgentProfiles.definition())
        if (memoryEnabled) {
            if (!isHelper) add(memoryWriteDefinition())
            add(memoryGetDefinition())
            // [T6-rollup] memory_rollup: on-demand distillation of the
            // previous day's daily log into MEMORY-ROLLUP.md. Gated with the
            // memory tools — rolling up makes no sense when memory is off.
            add(MemoryRollupTool.agentToolDefinition())
        }
        if (!isHelper && delegateEnabled) {
            add(subAgentTaskDefinition(rosterNames))
        }
        if (userAskExposed && !isHelper) add(com.openminis.app.agent.userask.UserAskPromptText.definition())
    }

    /**
     * [T-sub-agents-v1] The one sub agent tool: delegate, and inspect or stop
     * what you delegated.
     *
     * Replaces `delegate_task` + `agent_status`. The separate status tool is
     * folded in as an `action`, so the model sees ONE tool — the shape iOS
     * settled on. Description text is byte-identical to iOS
     * `AIChatViewModel+ToolDefinitions.swift`; the two clients present one
     * contract to the same models, so these strings are copied, never
     * paraphrased.
     *
     * [rosterNames] are the enabled sub agents' names, rebuilt every turn
     * (the schema is not cached), so a rename takes effect on the next request
     * and the model cannot invent a name that would fail to resolve.
     *
     * `task` is deliberately NOT in [required]: it is required for
     * action=delegate and meaningless for status/cancel, which JSON Schema
     * cannot express here. The dispatcher rejects a delegate call with no task.
     */
    private fun subAgentTaskDefinition(rosterNames: List<String>): AgentToolDefinition =
        AgentToolDefinition(
            name = SubAgentDefinition.TOOL_NAME,
            description = "Delegate a self-contained task to a sub agent — its own isolated context and tool loop, in a hidden child session running concurrently with you — and inspect or stop the ones you started. `action` defaults to `delegate`.\n\nDELEGATE work needing many rounds of exploration (reading lots of files or pages, trial-and-error), producing bulk output you only need a conclusion from, or splitting into independent sub-problems you can run in parallel (several calls in one turn). DO NOT delegate what you can finish in one or two tool calls, what needs the user's confirmation mid-way, or work depending on nuances of this conversation you cannot restate. A sub agent cannot see this conversation and has no memory: write `task` as a complete brief for a capable colleague who just walked in — goal, constraints, where things are, what exactly to return. It costs a full model run, so nothing trivial. Only ${com.openminis.app.agent.jobs.AgentJobRegistry.MAX_CONCURRENT_CHILD_JOBS_PER_PARENT} run at once in this conversation, but delegate everything you need anyway: extras return status=queued and start as slots free, so never re-delegate a queued task or wait for a slot.\n\nwait=false (default) returns at once with status=running and a job_id; the result arrives later as a NEW MESSAGE prefixed [Background task finished …] (also on cancel/timeout/failure). End your turn when you have nothing else to do — never poll in a loop, never promise to report back. You do NOT need action=status to receive results.",
            parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary shown to the user on the block in the tool bar and in the transcript (e.g. 'Survey repo test layout', 'Check on the research agent'). Use the same language as the user."),
            "action" to AgentToolParam("string", "\"delegate\" (default): start a sub agent on `task`. \"status\": report this conversation's sub agents — state (queued/running/done/cancelled/failed/interrupted), current tool, elapsed, model, finished results; `job_id` for one, omit for all. \"steer\": course-correct a RUNNING one without stopping it (see `message`). \"cancel\": stop the one named by `job_id`; its partial result is still posted back. \"resume\": restart runs the app lost when it was killed (they report `interrupted`); `job_id`/`child_session_id` for one, omit both for all.", enumValues = listOf("delegate", "status", "steer", "cancel", "resume")),
            "task" to AgentToolParam("string", "action=delegate only, required. The complete, self-contained brief: goal, success criteria, relevant paths/URLs, constraints, and exactly what to return. The sub agent sees nothing else."),
            "agent" to AgentToolParam("string", "action=delegate only. Which sub agent runs this task. Pick the one whose description matches the work; omit it to use the general one.", enumValues = rosterNames),
            "model_choice" to AgentToolParam("string", "action=delegate only, and only when the chosen sub agent is set to Auto — one the user pinned to a group ignores it. DEFAULT TO \"same_as_me\". The user picked the model this conversation runs on, and that choice covers the work you delegate from it: a sub agent on a different model can cost far more, or be far weaker, than what they chose, and they never see it happen. Only depart from it when the task itself gives you a specific reason, judged by what the task demands and not by how long it will take. \"same_as_me\" (default): this conversation's model — anything continuing the work at hand, and every case where you are unsure. \"default_model\": the user's strongest group — only when this task clearly needs more capability than the current model, e.g. multi-step reasoning, design judgment, ambiguous requirements where a wrong answer is expensive. \"sub_model\": the user's light group — only when the task is clearly mechanical and well-bounded, verifiable at a glance (collecting files against a list, format conversion, fixed commands, lookups).", enumValues = listOf("same_as_me", "default_model", "sub_model")),
            "context" to AgentToolParam("string", "action=delegate only. Optional raw material to hand over verbatim (file excerpts, error output, a list of paths). Appended to the task."),
            "max_minutes" to AgentToolParam("integer", "action=delegate only. Wall-clock budget in minutes (default 10, maximum 60). The sub agent is stopped when it runs out and whatever it produced so far is returned with status=timeout."),
            "wait" to AgentToolParam("boolean", "action=delegate only. false (default): return at once with status=running; the result is posted here as a new message when done. true: block until it finishes and return the result here — only when the next step cannot proceed without it. If the user sends a message while you wait, the run moves to the background and the call returns status=running."),
            "progress_report" to AgentToolParam("string", "action=delegate only. Mid-run [Background task progress …] messages (status, current tool, elapsed, latest message). \"none\" (default): final result only. \"frequent\": every 15s when something changed. \"moderate\": once a minute. Each costs you a turn — leave at none unless the user asked to follow along or you must react mid-way. Answer one with at most a short sentence, or just carry on; never re-delegate or poll because of one. Ignored when wait=true.", enumValues = listOf("none", "frequent", "moderate")),
            "job_id" to AgentToolParam("string", "action=status/steer/cancel. The job_id this tool returned when it started the sub agent (a prefix is accepted). Required for steer and cancel; omit on status to list every sub agent of this conversation."),
            "message" to AgentToolParam("string", "action=steer only, required. The correction, phrased as an instruction to the running sub agent (e.g. 'focus on pricing, skip the migration notes'). Use when new information changes what it should do — it keeps the work already done, unlike cancelling and re-delegating. Read at its next turn, so a running tool call is not interrupted; if the run finishes first the result reports the steer as missed."),
            "child_session_id" to AgentToolParam("string", "action=resume only, optional. The child_session_id of one interrupted sub agent to restart. Omit to resume every interrupted sub agent in this conversation."),
            ),
            required = listOf("tool_title"),
            propertyOrdering = listOf(
                "tool_title", "action", "task", "agent", "model_choice", "context",
                "max_minutes", "wait", "progress_report", "job_id", "message",
                "child_session_id",
            ),
        )

    // Aligned with iOS AIChatViewModel.swift:4982-4993
    private fun shellExecuteDefinition(): AgentToolDefinition = AgentToolDefinition(
        name = "shell_execute",
        description = "Execute a command in an isolated Linux process (Ubuntu 24.04 via PRoot). " +
            "The command runs via /bin/sh -c with stdout and stderr merged. " +
            "Each invocation spawns a fresh process — there is no shared terminal session. " +
            "Default timeout is 15 minutes.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary of what this tool call does, shown to the user (e.g. 'Install Python data analysis packages', 'List files in home directory'). Use the same language as the user."),
            "command" to AgentToolParam("string", "The shell command to execute. Supports multi-line commands directly — no special escaping needed. Keep under 1000 chars; for longer scripts, write to a file with file_write first, then run it."),
            // [T-android-parity-fixes] State the ceiling. It used to say only "use
            // a larger value" while values above 900 were silently cut to 900.
            "timeout" to AgentToolParam("integer", "Timeout in seconds (default: 900, maximum: 3600 — larger values are capped at 3600). Use a larger value for long-running commands like package installs."),
            "delay" to AgentToolParam("integer", "Delay in seconds before execution begins. The tool blocks the agent flow during this wait WITHOUT occupying the shell, so other concurrent tasks can use it. Use this instead of sleep commands to avoid resource contention."),
        ),
        required = listOf("tool_title", "command"),
        propertyOrdering = listOf("tool_title", "command", "timeout", "delay"),
    )

    // Aligned with iOS AIChatViewModel.swift browser_use definition

    /**
     * [T-todo-tool] Task-list maintenance, Claude Code TodoWrite semantics:
     * every call REPLACES the whole list. The top-bar badge renders
     * pending/total; the sheet renders the full list with status icons.
     */
    /**
     * [T-agent-status] Cheap, read-only self check.
     *
     * Deliberately printed as human-readable lines rather than JSON: the model
     * reads it, not a parser, and "12 turns left, ~4 min wall clock" is
     * actionable in a way that `{"turnsRemaining":12}` is not.
     */
    /**
     * [T-shell-job] Background-job surface.
     *
     * Four actions rather than four tools: the schema teaches one mental
     * model ("start it, then poll it") and the model doesn't have to remember
     * four names under budget pressure.
     */
    /**
     * [T-ask-user] 挂起式提问。
     *
     * 说明里刻意写清"这一轮会停住等你"——模型如果用它来做本该自己判断的
     * 小决定，用户会连续收到一串弹窗，比一次问完还烦。所以也给了
     * `timeout_seconds`（无人值守时降级返回，而不是永远卡住）。
     */
    /**
     * [T-scheduled-tasks] 定时提醒。
     *
     * 描述里明说"只发通知、不会无人值守跑 agent"——让模型别拿它当"后台
     * 自动执行"用，否则用户会以为是任务跑了，实际只是响了一下。
     */
    private fun scheduleTaskDefinition(): AgentToolDefinition = AgentToolDefinition(
        name = "schedule_task",
        description = "Schedule a reminder on this device. action=add needs 'prompt' plus " +
            "either 'at' (\"HH:mm\" or \"YYYY-MM-DD HH:mm\", device local time) or 'delay_minutes'. " +
            "When it is due the phone shows a notification containing the prompt, and tapping it " +
            "opens a chat with that prompt PRE-FILLED. It does NOT run the agent by itself — do not " +
            "describe it to the user as automatic background work. action=list shows pending tasks; " +
            "action=remove needs task_id.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise summary (e.g. 'Remind me at 09:30')."),
            "action" to AgentToolParam("string", "add | list | remove"),
            "prompt" to AgentToolParam("string", "What to remind about / the text to pre-fill (<= 2000 chars)."),
            "label" to AgentToolParam("string", "Short notification title. Defaults to the prompt."),
            "at" to AgentToolParam("string", "\"HH:mm\" (today, or tomorrow if already past) or \"YYYY-MM-DD HH:mm\"."),
            "delay_minutes" to AgentToolParam("integer", "Alternative to 'at': fire this many minutes from now."),
            "daily" to AgentToolParam("boolean", "Repeat every day at that time (default: false)."),
            "session_id" to AgentToolParam("string", "Optional chat to open; omit for a fresh draft."),
            "task_id" to AgentToolParam("string", "Required for action=remove."),
        ),
        required = listOf("tool_title", "action"),
        propertyOrdering = listOf(
            "tool_title", "action", "prompt", "label", "at", "delay_minutes", "daily",
            "session_id", "task_id",
        ),
    )

    private fun askUserDefinition(): AgentToolDefinition = AgentToolDefinition(
        name = "ask_user",
        description = "Ask the user a question and WAIT for the answer inside the current turn. " +
            "Use it only when a decision is genuinely ambiguous and getting it wrong would be " +
            "expensive — not for choices you can make from the request, not for permission " +
            "(tools have their own approval), not to confirm that you understood. " +
            "Provide 2-6 short options when they are mutually exclusive; set allow_free_text " +
            "when the answer is open-ended. The turn pauses until the user answers or " +
            "timeout_seconds elapses (default 300); on timeout you get a 'no answer' result and " +
            "must proceed with your best judgment or stop.",
        parameters = mapOf(
            "tool_title" to AgentToolParam(
                "string",
                "A concise 5-10 word summary (e.g. 'Ask which API to target').",
            ),
            "question" to AgentToolParam(
                "string",
                "The question, in the user's language. One sentence, concrete.",
            ),
            "options" to AgentToolParam(
                "array",
                "Optional 2-6 mutually exclusive short answers (each <= 80 chars). " +
                    "Omit for an open-ended question.",
                // Gemini's Schema validator rejects an ARRAY node without
                // `items` (v1internal 400). Plain strings inside.
                items = com.openminis.app.data.model.AgentToolSchema(type = "string"),
            ),
            "allow_free_text" to AgentToolParam(
                "boolean",
                "Whether the user may type an answer instead of tapping an option (default: " +
                    "true when no options were given).",
            ),
            "timeout_seconds" to AgentToolParam(
                "integer",
                "How long to wait for an answer, 30-1800 (default 300). After this the call " +
                    "returns 'no answer'.",
            ),
        ),
        required = listOf("tool_title", "question"),
        propertyOrdering = listOf("tool_title", "question", "options", "allow_free_text", "timeout_seconds"),
    )

    private fun shellJobDefinition(): AgentToolDefinition = AgentToolDefinition(
        name = "shell_job",
        description = "Run a shell command in the BACKGROUND and return immediately. Use this " +
            "instead of shell_execute for anything that may take longer than a few minutes " +
            "(builds, package installs, model training, bulk downloads, test suites) — " +
            "shell_execute blocks the whole turn and hard-caps at 15 minutes. " +
            "action=start (needs command) returns a job id; then poll action=status / action=logs, " +
            "and action=kill to stop it. action=list shows every job of this session. " +
            "Jobs run in the session's persistent sandbox shell and keep running after the tool " +
            "call returns; stdout+stderr go to /var/minis/offloads/jobs/<id>.log.",
        parameters = mapOf(
            "tool_title" to AgentToolParam(
                "string",
                "A concise 5-10 word summary (e.g. 'Start gradle build in background').",
            ),
            "action" to AgentToolParam("string", "start | status | logs | kill | list"),
            "command" to AgentToolParam(
                "string",
                "Shell command to run in the background. Required for action=start.",
            ),
            "job_id" to AgentToolParam(
                "string",
                "Job id returned by action=start. Required for status / logs / kill.",
            ),
            "lines" to AgentToolParam(
                "integer",
                "For action=logs: how many trailing log lines to return (default 80, max 500).",
            ),
        ),
        required = listOf("tool_title", "action"),
        propertyOrdering = listOf("tool_title", "action", "command", "job_id", "lines"),
    )

    private fun agentStatusDefinition(): AgentToolDefinition = AgentToolDefinition(
        name = "agent_status",
        description = "Report this run's own remaining execution budget: turns, tool calls, " +
            "shell commands, estimated tokens and wall-clock time left, whether the run is " +
            "already expired, plus how many sub-agents are still running. Read-only and cheap. " +
            "Call it before a long multi-step task, or when you are unsure whether another " +
            "round of work still fits.",
        parameters = mapOf(
            "tool_title" to AgentToolParam(
                "string",
                "A concise 5-10 word summary (e.g. 'Check remaining budget').",
            ),
        ),
        required = listOf("tool_title"),
        propertyOrdering = listOf("tool_title"),
    )

    private fun todoWriteDefinition(): AgentToolDefinition = AgentToolDefinition(
        name = "todo_write",
        description = "Maintain a task list (todo list) for the current session. Each call REPLACES the entire list — always send the complete updated list, not a delta. Use it to: (1) show the user the plan for multi-step work, (2) track progress through complex tasks (mark items in_progress before starting, completed when done). Keep 3-7 items, each a short imperative phrase. Skip it for single-step questions. " +
            "Statuses: pending (not started) / in_progress (actively working — at most ONE item) / completed (done). " +
            "UPDATE CADENCE (mandatory): call todo_write AGAIN the moment an item's status changes — mark completed immediately after finishing that item, and mark the next one in_progress in the same call. Never batch status updates at the end of the turn or lump several items into one final call: the user's list view renders each completed item with a strikethrough in real time, and stale statuses break that live display. Batching updates is a correctness violation, not a style choice.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary of what this task-list update does. Use the same language as the user."),
            "todos" to AgentToolParam(
                "array",
                "The COMPLETE task list, replacing the previous one. Each item: {\"content\": str, \"status\": \"pending\" | \"in_progress\" | \"completed\"}.",
                items = AgentToolSchema(
                    type = "object",
                    properties = mapOf(
                        "content" to AgentToolParam("string", "Short imperative phrase describing the task."),
                        "status" to AgentToolParam(
                            "string",
                            "pending (not started) / in_progress (actively working, at most ONE) / completed (done).",
                            enumValues = listOf("pending", "in_progress", "completed"),
                        ),
                    ),
                    required = listOf("content", "status"),
                    propertyOrdering = listOf("content", "status"),
                ),
            ),
        ),
        required = listOf("tool_title", "todos"),
        propertyOrdering = listOf("tool_title", "todos"),
    )

    /**
     * [OPT-browser-websearch-tool] Compact search tool. The engine template
     * comes from BrowserSearchPrefs via [searchHintProvider] at request-build
     * time — the description tells the model exactly which engine and URL
     * shape to expect, so it never has to guess (and can fall back to
     * browser_use for engine-specific operators like site:). The provider
     * keeps this registry Context-free.
     */
    private fun webSearchDefinition(searchHintProvider: () -> String): AgentToolDefinition =
        AgentToolDefinition(
            name = "web_search",
            description = "Search the web. Performs the query on the app's configured search engine in one step " +
                "(navigate + wait for render + extract readable results) and returns the result page text. " +
                searchHintProvider() + ". " +
                "For advanced engine operators (site:, filetype:) or to interact with the results page further, " +
                "use browser_use with action=navigate instead.",
            parameters = mapOf(
                "tool_title" to AgentToolParam("string", "A concise 5-10 word summary of what this search does. Use the same language as the user."),
                "query" to AgentToolParam("string", "The search query. Use the user's language for best results."),
            ),
            required = listOf("tool_title", "query"),
            propertyOrdering = listOf("tool_title", "query"),
        )

    private fun browserUseDefinition(): AgentToolDefinition = AgentToolDefinition(
        name = "browser_use",
        // [T-android-browser-tab-ownership] "up to 3" stopped being true once
        // the ceiling became dynamic (3 alone, +2 per active agent, capped at
        // 6), and an agent sees only its own tabs anyway — so the honest thing
        // to tell it is which tabs it may use, not a number that is now wrong.
        description = "Control a web browser with a few tabs (list_tabs shows the ones you may use). " +
            "Do NOT use this tool for minis:// action URLs (open_terminal, views, settings) — those are app deep links, use Markdown links in chat instead. " +
            "The browser supports both web URLs and minis:// resource URLs. Use minis:// URLs to preview session files (e.g. navigate to minis://workspace/index.html). " +
            "Sub-resources (JS, CSS, images, fonts) referenced via minis:// absolute paths or relative paths within HTML pages resolve correctly. " +
            "Use navigate to open URLs, screenshot to see the page (returns an image), " +
            "click/type to interact with elements, get_text/get_readable to extract content, " +
            "scroll to navigate long pages, scroll_and_collect to scroll through infinite-scroll/virtual-rendered pages (like Twitter/X timelines) and accumulate unique content items across scroll positions in a single call, " +
            "find_elements to discover interactive elements, " +
            "get_page_info for page metadata, get_backbone to get a structural overview of the page DOM as a simplified tree, " +
            "fetch to download files/resources using the page's session (returns metadata and a minis:// URL), " +
            "new_tab to open an additional tab, close_tab to close a tab, and list_tabs to see all open tabs. " +
            "Use set_viewport with viewport_width + viewport_height to override the viewport for the current session (e.g. before screenshotting a 1920×1080 HTML composition that would otherwise be cropped to the phone viewport); pass reset=true to drop the session override and fall back to the global browser setting. " +
            "Use get_cookies to retrieve cookies for the current page URL / current site root domain only (including HttpOnly cookies). get_cookies supports optional 'keywords' (filter by cookie name) and 'fuzzy' (true=contains match, false=exact match, default true). It returns only a summary and an offload env file path — raw cookie values are NOT included in the tool response. To reuse cookies in shell commands: `. /var/minis/offloads/env_cookies_xxx.sh && command`. You may define alias variables when needed. " +
            "Use set_cookies to write cookies into the current page's cookie store via the native cookie store (so even HttpOnly cookies, which JS cannot set, land). Pass a 'cookies' array of objects, each with name + value (required) and optional domain (defaults to the current page host), path (defaults to '/'), secure, http_only, and expires (Unix timestamp in seconds; omit for a session cookie). " +
            "Use wait_for_dom_stable to wait until the page DOM stops changing (useful after navigation or interactions that trigger async data loading — polls every 0.5s, resolves when mutation rate gradient is stable for 3+ intervals, default timeout 10s). " +
            "Use tab_id to target a specific tab (defaults to the most recently used tab).",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary of what this tool call does, shown to the user (e.g. 'Open Wikipedia homepage', 'Take screenshot of current page'). Use the same language as the user."),
            "action" to AgentToolParam("string", "The browser action to perform",
                enumValues = BrowserAction.allValues),
            "url" to AgentToolParam("string", "URL to navigate to (for navigate action) or resource to download (for fetch action)"),
            "selector" to AgentToolParam("string", "CSS selector for targeting elements (click, type, get_text, scroll, hover, find_elements). For scroll: specify a scrollable container to scroll (e.g. 'div.timeline'); if omitted, auto-detects the best scrollable element."),
            "text" to AgentToolParam("string", "Text to type (for type action)"),
            "coordinate_x" to AgentToolParam("integer", "X coordinate for click (alternative to selector)"),
            "coordinate_y" to AgentToolParam("integer", "Y coordinate for click (alternative to selector)"),
            "direction" to AgentToolParam("string", "Scroll direction", enumValues = listOf("up", "down")),
            "amount" to AgentToolParam("integer", "Scroll amount in pixels (default: 500)"),
            "script" to AgentToolParam("string", "JavaScript code to execute (for execute_js action). The script runs inside an async function wrapper — `await` and top-level `return` are both supported (e.g. `var r = await fetch(url); return await r.json()`)."),
            "user_agent" to AgentToolParam("string", "User agent profile to switch to", enumValues = listOf("desktop_chrome", "mobile_chrome")),
            "max_depth" to AgentToolParam("integer", "Maximum tree depth for get_backbone (default: 5)"),
            "scroll_count" to AgentToolParam("integer", "Number of scroll steps for scroll_and_collect (default: 10, max: 20). Each step scrolls by 'amount' pixels and waits for new content."),
            "item_selector" to AgentToolParam("string", "CSS selector for individual content items in scroll_and_collect (e.g. 'article', '[data-testid=\"tweet\"]'). If omitted, auto-detects repeated elements."),
            "tab_id" to AgentToolParam("integer", "Target tab ID (optional, defaults to your most recently used tab). Use list_tabs to see the tabs you may use; ids you did not receive from list_tabs/new_tab are rejected."),
            "keywords" to AgentToolParam("string", "Filter cookies by name (for get_cookies). A space-separated string or array of strings. With fuzzy=true (default), ALL keywords must appear in the cookie name (case-insensitive). With fuzzy=false, cookie name must exactly equal any one of the provided keywords (case-insensitive). Omit to return all cookies for the current site."),
            "fuzzy" to AgentToolParam("boolean", "Whether keyword matching is fuzzy (contains-all) or exact-any (for get_cookies, default: true)."),
            "cookies" to AgentToolParam("string", "For set_cookies: a JSON array of cookie objects to write. Pass it as a JSON array (a JSON-encoded string of the array is also accepted). Each object: {\"name\": str (required), \"value\": str (required), \"domain\": str (optional, defaults to current page host), \"path\": str (optional, defaults to \"/\"), \"secure\": bool (optional), \"http_only\": bool (optional — sets an HttpOnly cookie that JS cannot read/set), \"expires\": int (optional, Unix timestamp in seconds; omit for a session cookie)}. Field-name variants from common cookie exports are accepted: httpOnly (=http_only), expirationDate (=expires), sameSite, and case/camel variants — so you can paste cookies verbatim from browser extensions (EditThisCookie / Cookie-Editor) or Playwright/Puppeteer storage."),
            "timeout" to AgentToolParam("integer", "Timeout in seconds for wait_for_dom_stable (default: 10). The action polls every 0.5s and resolves when DOM mutation rate stabilizes."),
            "viewport_width" to AgentToolParam("integer", "Viewport width in CSS pixels for set_viewport (e.g. 1920). Required together with viewport_height unless reset=true."),
            "viewport_height" to AgentToolParam("integer", "Viewport height in CSS pixels for set_viewport (e.g. 1080). Required together with viewport_width unless reset=true."),
            "reset" to AgentToolParam("boolean", "For set_viewport: when true, clear the session-level viewport override and fall back to the global browser setting."),
            // [T-android-browser-full-page-schema] The capability was already
            // implemented end to end (BrowserActionInput parses `full_page`,
            // BrowserUseManager.screenshot stretches the WebView and caps at
            // MAX_FULL_PAGE_HEIGHT_PX) — it was simply never declared, so the
            // model had no way to ask for it. Wording adapted from iOS: the
            // mechanism differs (Android stretches the WebView's viewport
            // rather than resizing a WKWebView), the cap and the truncation
            // reporting are identical.
            "full_page" to AgentToolParam("boolean", "For screenshot: capture the entire scrollable page by temporarily stretching the browser viewport to document.documentElement.scrollHeight. Default false captures the visible viewport only. Capped at 32768px tall; when capped, the result text includes 'Truncated: true' and the original height, so you can scroll and capture the remainder separately."),
        ),
        required = listOf("tool_title", "action"),
        propertyOrdering = listOf("tool_title", "action", "tab_id", "url", "selector", "text", "coordinate_x", "coordinate_y", "direction", "amount", "scroll_count", "item_selector", "script", "user_agent", "max_depth", "keywords", "fuzzy", "cookies", "timeout", "viewport_width", "viewport_height", "reset", "full_page"),
    )

    // Aligned with iOS AIChatViewModel.swift:5059-5067
    private fun memoryWriteDefinition(): AgentToolDefinition = AgentToolDefinition(
        name = "memory_write",
        description = "Write a memory entry to today's daily log (YYYY-MM-DD.md). Memories persist across all sessions. " +
            "Each entry is prepended with a timestamp. " +
            "Save: user preferences, recurring patterns, key facts, project conventions, reusable knowledge. " +
            "Avoid saving passwords, API keys, tokens, or secrets unless the user explicitly confirms after being warned. " +
            "Keep entries concise and general-purpose. GLOBAL.md is writable but not through this tool; update it when the user asks.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary of what this tool call does, shown to the user (e.g. 'Save user preference for Python', 'Note today's project context'). Use the same language as the user."),
            "content" to AgentToolParam("string", "The memory content to write. Use concise Markdown with a short heading (## Topic) and context about what was done/learned."),
        ),
        required = listOf("tool_title", "content"),
        propertyOrdering = listOf("tool_title", "content"),
    )

    // Aligned with iOS AIChatViewModel.swift:5069-5078
    private fun memoryGetDefinition(): AgentToolDefinition = AgentToolDefinition(
        name = "memory_get",
        description = "Retrieve memories from persistent storage. Supports keyword-based fuzzy search across memory files. " +
            "Returns matching lines with surrounding context. Use this to recall previous knowledge, user preferences, or past notes.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary of what this tool call does, shown to the user (e.g. 'Recall user preferences', 'Search past notes'). Use the same language as the user."),
            "scope" to AgentToolParam("string", "Memory scope to search: 'daily' for daily logs only, 'all' for daily logs + GLOBAL.md.", enumValues = listOf("daily", "all")),
            "keywords" to AgentToolParam("string", "Space-separated keywords for fuzzy matching (e.g. 'python preference' or 'API key setup'). All keywords must appear in a line or its surrounding context for a match. Leave empty to return full memory files."),
        ),
        required = listOf("tool_title"),
        propertyOrdering = listOf("tool_title", "scope", "keywords"),
    )
}

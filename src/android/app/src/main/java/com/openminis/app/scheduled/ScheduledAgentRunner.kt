package com.openminis.app.scheduled

import android.content.Context
import com.openminis.app.MinisApp
import com.openminis.app.browser.BrowserAction
import com.openminis.app.browser.BrowserActionInput
import com.openminis.app.browser.BrowserSearchPrefs
import com.openminis.app.browser.BrowserTabPool
import com.openminis.app.data.ScheduledTask
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.logging.AppLogger
import com.openminis.app.provider.LLMProvider
import com.openminis.app.provider.ProviderFactory
import com.openminis.app.tools.AgentTools
import com.openminis.app.tools.SubagentDelegation
import com.openminis.app.tools.SubagentOrchestration
import com.openminis.app.tools.SubagentOrchestrationTools
import com.openminis.app.tools.SubagentRunRegistry
import com.openminis.app.tools.SubagentRunner
import com.openminis.app.tools.SubagentScheduler
import com.openminis.app.tools.SubagentSkill
import com.openminis.app.tools.ToolExecutionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * [feat/scheduled-agent] Runs one scheduled task as a REAL agent turn, with
 * no UI and no ChatViewModel.
 *
 * Why reuse [SubagentRunner] instead of writing a second loop: the runner is
 * already the project's headless turn executor — it owns tool dispatch
 * (shell/file/browser/MCP), budget accounting, journals, artifacts and the
 * structured result envelope. A scheduled task is exactly "a task nobody is
 * watching", which is what a sub-agent run is. Building a parallel loop would
 * duplicate all of it and drift.
 *
 * Deliberate limits (all honest, none silent):
 *  - `ask_user` fails: there is nobody to answer at 07:00. The default Deps
 *    implementation returns an explicit error, so the model states its
 *    assumption instead of hanging.
 *  - sub-agents are disabled (`subagentEnabled = false`): a scheduled run
 *    must not fan out into more scheduled runs.
 *  - memory tools stay off the capability set, same as every sub-agent.
 *  - the run is bounded twice: the runner's own wall clock (max_minutes) and
 *    [HARD_TIMEOUT_MS] around the whole call, so a wedged provider cannot
 *    leave a foreground service alive forever.
 *
 * The result lands in TWO places on purpose:
 *  - the dedicated "Scheduled tasks" chat (user + assistant messages), so the
 *    user can read the full report and the history survives restarts;
 *  - the task record (`lastStatus` / `lastSummary`), so the task list shows
 *    the outcome without opening a chat.
 */
internal object ScheduledAgentRunner {

    private const val TAG = "ScheduledAgentRunner"

    /** Session title of the dedicated chat. Not localized: it is a stable key. */
    const val SESSION_TITLE = "⏰ Scheduled tasks"

    const val DEFAULT_MAX_MINUTES = 10
    const val MAX_MAX_MINUTES = 30

    /** Hard outer bound — the runner's own budget is the inner one. */
    private const val HARD_TIMEOUT_MS = 20L * 60L * 1000L

    /** Message body cap; ChatRepository caps the JSON again on insert. */
    private const val MAX_RESULT_CHARS = 20_000

    data class Outcome(
        val success: Boolean,
        /** Short, notification-sized summary (never the whole report). */
        val summary: String,
        /** Full text for the chat message. */
        val fullText: String,
        val sessionId: String?,
        val detail: String = "",
    )

    /**
     * [feat/scheduled-agent-ux] Live progress for the foreground notification.
     * `retryAttempt > 0` means the runner is waiting to retry, not running.
     */
    data class RunProgress(
        val turn: Int = 0,
        val toolName: String? = null,
        val retryAttempt: Int = 0,
        val maxAttempts: Int = ScheduledRunPolicy.MAX_ATTEMPTS,
    )

    suspend fun run(
        context: Context,
        task: ScheduledTask,
        onProgress: ((RunProgress) -> Unit)? = null,
    ): Outcome {
        val app = context.applicationContext as? MinisApp
            ?: return Outcome(false, "app not initialised", "", null, "application is not MinisApp")

        val candidates = resolveCandidates(app)
        if (candidates.isEmpty()) {
            return Outcome(
                false,
                "No model is configured — open the app and pick one.",
                "",
                null,
                "no model entry",
            )
        }

        val session = ensureSession(app, task, candidates.first().model.id)
            ?: return Outcome(false, "Could not open the task chat", "", null, "session create failed")

        // The prompt is recorded BEFORE the run so the chat shows what was
        // asked even if the process dies mid-run.
        runCatching {
            app.chatRepository.appendMessage(
                session.id,
                "user",
                partsText("[scheduled] ${task.label}\n\n${task.prompt}"),
            )
        }.onFailure { AppLogger.warning(TAG, "prompt persist failed: ${it.message}") }

        val budgetMs = ScheduledTask.clampAgentMinutes(task.maxMinutes) * 60_000L
        val startedAt = System.currentTimeMillis()
        var attempt = 0
        var candidateIndex = 0
        var last: Outcome? = null

        while (attempt < ScheduledRunPolicy.MAX_ATTEMPTS) {
            attempt++
            val entry = candidates[candidateIndex % candidates.size]
            val elapsed = System.currentTimeMillis() - startedAt
            val remainingMs = (budgetMs - elapsed).coerceAtLeast(60_000L)
            last = runOnce(app, context, task, entry, session.id, remainingMs, onProgress)
            if (last.success) return last

            val failureText = last.detail + "\n" + last.summary + "\n" + last.fullText.take(4_000)
            if (attempt >= ScheduledRunPolicy.MAX_ATTEMPTS) break
            if (!ScheduledRunPolicy.hasBudgetForRetry(System.currentTimeMillis() - startedAt, budgetMs)) break

            val providerFailure = ScheduledRunPolicy.isProviderFailure(failureText)
            val transient = ScheduledRunPolicy.isTransient(failureText)
            if (!providerFailure && !transient) break

            // A provider-shaped failure gets a different model when one is
            // configured; a plain network blip keeps the same model.
            if (providerFailure && candidates.size > 1) {
                candidateIndex = (candidateIndex + 1) % candidates.size
            }
            val nextLabel = candidates[candidateIndex % candidates.size].model.displayName
            onProgress?.invoke(
                RunProgress(retryAttempt = attempt + 1, maxAttempts = ScheduledRunPolicy.MAX_ATTEMPTS),
            )
            persistAssistant(
                app,
                session.id,
                "**Attempt $attempt failed** — ${clip(last.summary, 160)}\n\n" +
                    "Retrying in ${ScheduledRunPolicy.retryDelayMs(attempt) / 1000}s with $nextLabel…",
            )
            delay(ScheduledRunPolicy.retryDelayMs(attempt))
        }

        return last ?: Outcome(false, "The scheduled run did not start", "", session.id, "no attempt")
    }

    /**
     * One attempt with a fixed provider entry. Returns a normal [Outcome] for
     * every failure mode (missing instance/key, provider crash, timeout) so
     * the retry loop can classify it instead of unwinding the service.
     */
    private suspend fun runOnce(
        app: MinisApp,
        context: Context,
        task: ScheduledTask,
        entry: ModelEntry,
        sessionId: String,
        remainingMs: Long,
        onProgress: ((RunProgress) -> Unit)?,
    ): Outcome {
        val instance = app.providerRepository.instance(entry.providerInstanceId)
            ?: return Outcome(
                false,
                "Provider missing",
                "",
                sessionId,
                "provider instance ${entry.providerInstanceId} not found",
            )
        val apiKey = app.providerRepository.loadAnyUsableApiKey(instance.id)
            ?: return Outcome(false, "No usable API key", "", sessionId, "no usable api key for ${instance.id}")
        val provider = runCatching {
            ProviderFactory.create(instance, apiKey, entry.model, context)
        }.onFailure {
            AppLogger.warning(TAG, "provider build failed: ${it.message}")
        }.getOrNull()
            ?: return Outcome(false, "Provider could not be built", "", sessionId, "provider build failed for ${instance.id}")

        val registry = SubagentRunRegistry()
        val scheduler = SubagentScheduler(globalLimit = 1)
        val orchestration = SubagentOrchestration.Registries()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pool = BrowserTabPool(context)
        val deps = HeadlessDeps(
            app = app,
            provider = provider,
            sessionId = sessionId,
            scope = scope,
            pool = pool,
        )
        val runner = SubagentRunner(
            context = context,
            scheduler = scheduler,
            registry = registry,
            orchestration = orchestration,
            deps = deps,
        )

        val timeoutMs = remainingMs.coerceAtMost(HARD_TIMEOUT_MS).coerceAtLeast(60_000L)
        val minutes = ((timeoutMs + 59_999L) / 60_000L).toInt()
            .coerceIn(1, ScheduledTask.MAX_AGENT_MINUTES)
        // [feat/scheduled-role-binding] A configured roster name runs the task
        // AS THAT AGENT: the runner resolves it through SubagentDelegation, so
        // the roster entry's instructions, model group, tool denials and
        // standing budget all apply. An unknown name degrades to the general
        // runtime (the spawn result says so) instead of failing the wake-up —
        // a deleted roster entry must not silently stop a nightly job.
        val roleName = task.agentRole?.trim().orEmpty()
        // [feat/scheduled-silent-patrol] The output contract is part of the
        // PROMPT, not of the notification code, so the model knows it is being
        // read by a filter. It wraps the task text rather than replacing it.
        val promptText = if (task.silentWhenOk) {
            ScheduledRunPolicy.withSilentContract(task.prompt)
        } else {
            task.prompt
        }
        val args = JSONObject()
            .put("tool_title", task.label.take(60))
            .put("agent", roleName.ifBlank { "general" })
            .put("query", promptText)
            .put("max_minutes", minutes)
            .put("run_until", "inline")

        // [feat/scheduled-agent-ux] Poll the live run snapshot for the
        // foreground notification. Cheap (2 s) and stops with the scope.
        val progressJob = scope.launch {
            while (isActive) {
                val snap = registry.runs.value.firstOrNull()
                onProgress?.invoke(
                    RunProgress(
                        turn = snap?.turn ?: 0,
                        toolName = snap?.steps?.lastOrNull()?.toolName,
                    ),
                )
                delay(2_000L)
            }
        }

        val result: ToolExecutionResult? = withTimeoutOrNull(timeoutMs) {
            runCatching {
                runner.executeSpawnAgent(
                    argsJson = args.toString(),
                    blockId = "scheduled-${task.id}",
                    groupId = "",
                )
            }.onFailure {
                AppLogger.warning(TAG, "task ${task.id} crashed: ${it.message}")
            }.getOrNull()
        }
        progressJob.cancel()
        pool.dispose()
        scope.cancel()

        if (result == null) {
            val text = "The scheduled run did not finish within ${timeoutMs / 60_000} minute(s) " +
                "and was stopped. Partial work (if any) is in the run journal."
            persistAssistant(app, sessionId, text)
            return Outcome(false, clip(text), text, sessionId, "timeout")
        }

        val body = result.output.ifBlank {
            if (result.success) "(the run finished without a written report)" else "(no output)"
        }.take(MAX_RESULT_CHARS)
        val text = if (result.success) body else "**Scheduled run failed.**\n\n$body"
        persistAssistant(app, sessionId, text)

        return Outcome(
            success = result.success,
            summary = clip(body.lineSequence().firstOrNull { it.isNotBlank() } ?: body),
            fullText = text,
            sessionId = sessionId,
            detail = if (result.success) "" else "tool result reported failure",
        )
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /**
     * Model resolution for an unattended run, as an ordered candidate list:
     * the sub-task default group, the last model the user picked, the newest
     * text model, then every other visible text model. The first entry is the
     * normal choice; the rest exist so a provider-shaped failure can switch
     * models instead of failing the whole run.
     */
    private fun resolveCandidates(app: MinisApp): List<ModelEntry> {
        val repo = app.providerRepository
        val ordered = LinkedHashMap<String, ModelEntry>()
        fun add(entry: ModelEntry?) {
            if (entry != null && entry.model.isTextOutput) ordered.putIfAbsent(entry.id, entry)
        }
        add(repo.resolveTitleSubEntry())
        add(repo.lastUsedVisibleEntry())
        add(repo.newestProviderNewestTextEntry())
        repo.allVisibleEntries().forEach { add(it) }
        return ordered.values.take(4)
    }

    /**
     * [feat/scheduled-agent-ux] Output routing:
     *  - DEDICATED (default): one persistent "⏰ Scheduled tasks" chat, reused
     *    across runs so the history reads as a log;
     *  - SESSION: an existing root chat the user picked;
     *  - NEW: a fresh chat per run, titled with the task label + timestamp.
     * A deleted/child target falls back to the dedicated chat rather than
     * failing the run (the report still has to land somewhere).
     */
    private suspend fun ensureSession(
        app: MinisApp,
        task: ScheduledTask,
        modelId: String,
    ): ChatSessionEntity? = runCatching {
        when (task.outputMode) {
            ScheduledTask.OUTPUT_SESSION -> {
                val target = task.outputSessionId
                    ?.let { app.chatRepository.getSession(it) }
                    ?.takeIf { it.parentSessionId == null }
                target ?: dedicatedSession(app, modelId)
            }
            ScheduledTask.OUTPUT_NEW -> app.chatRepository.createSession(
                modelId = modelId,
                title = "⏰ ${task.label.take(40)} · " +
                    ScheduledTaskFormat.formatTrigger(System.currentTimeMillis()),
                memoryEnabled = true,
            )
            else -> dedicatedSession(app, modelId)
        }
    }.onFailure {
        AppLogger.warning(TAG, "scheduled session resolve failed: ${it.message}")
    }.getOrNull()

    private suspend fun dedicatedSession(app: MinisApp, modelId: String): ChatSessionEntity =
        app.chatRepository.listRootSessions()
            .firstOrNull { it.title == SESSION_TITLE && it.parentSessionId == null }
            ?: app.chatRepository.createSession(
                modelId = modelId,
                title = SESSION_TITLE,
                // Background runs must not inherit a per-chat memory switch.
                memoryEnabled = true,
            )

    private suspend fun persistAssistant(app: MinisApp, sessionId: String, text: String) {
        runCatching {
            app.chatRepository.appendMessage(sessionId, "assistant", partsText(text))
        }.onFailure { AppLogger.warning(TAG, "result persist failed: ${it.message}") }
    }

    /** See [ScheduledTaskFormat.partsText]. */
    internal fun partsText(text: String): String = ScheduledTaskFormat.partsText(text)

    /** See [ScheduledTaskFormat.clip]. */
    internal fun clip(text: String, max: Int = ScheduledTask.MAX_SUMMARY_CHARS): String =
        ScheduledTaskFormat.clip(text, max)

    /**
     * The headless host. Everything not overridden here keeps the runner's
     * documented default (notably `ask_user` → explicit error, `childSessions`
     * → none, `modelCatalog` → empty).
     */
    private class HeadlessDeps(
        private val app: MinisApp,
        private val provider: LLMProvider,
        private val sessionId: String,
        private val scope: CoroutineScope,
        private val pool: BrowserTabPool,
    ) : SubagentRunner.Deps {

        override fun findSkill(skillName: String) =
            app.skillRepository.skills.value.firstOrNull {
                it.name == skillName || it.id == skillName ||
                    com.openminis.app.tools.SubagentNameKey.normalize(it.name) ==
                    com.openminis.app.tools.SubagentNameKey.normalize(skillName)
            }

        override fun isSkillEnabledForSession(skillId: String): Boolean =
            app.skillRepository.isEnabledForSession(skillId, sessionId)

        /**
         * [feat/scheduled-role-binding] The configured roster, so `agent = <role>`
         * resolves in an UNATTENDED run exactly as it does in a chat.
         *
         * Without this the runner saw an empty roster, so a task bound to a
         * role fell through to "unknown agent" and failed at 07:00 with nobody
         * watching. Role limits (tool denials, standing budget) travel with the
         * mapping for the same reason: the headless host has no user to approve
         * an escalation, so the user's own cap is the only boundary there is.
         */
        override fun configuredSubagents(): List<SubagentDelegation.ConfiguredAgent> =
            app.providerRepository.subAgents.map { def ->
                SubagentDelegation.ConfiguredAgent(
                    name = def.name,
                    description = def.description,
                    instructions = def.instructions,
                    modelGroupId = def.modelGroupId,
                    thinkingLevelOverride = def.thinkingLevelOverride?.name,
                    allowedTools = def.allowedTools,
                    disallowedTools = def.disallowedTools,
                    maxMinutes = def.maxMinutes,
                    id = def.id,
                    isBuiltIn = def.isBuiltIn,
                )
            }

        /**
         * [feat/scheduled-agent] No sub-agents inside a scheduled run. The
         * runner ALSO filters the schema by the profile's capabilities
         * (spawn_agent is forbidden there), but a nightly job must not fan
         * out even if a future profile grows the capability — so the names
         * are removed here explicitly. `makeAgentTools(subagentEnabled=…)`
         * lands with the master-switch branch; this filter does not depend
         * on it.
         */
        override fun agentTools(): List<AgentToolDefinition> =
            AgentTools.makeAgentTools(memoryEnabled = true).filterNot { def ->
                def.name == SubagentSkill.NAME ||
                    def.name == SubagentOrchestrationTools.JOIN_NAME ||
                    def.name == SubagentOrchestrationTools.WAIT_ANY_NAME ||
                    def.name == SubagentOrchestrationTools.CANCEL_NAME ||
                    def.name == SubagentOrchestrationTools.STATUS_NAME ||
                    def.name == SubagentOrchestrationTools.STEER_NAME ||
                    def.name == SubagentOrchestrationTools.EXTEND_NAME ||
                    def.name == "image_generate" ||
                    def.name == "list_agents"
            }

        override fun currentProvider(): LLMProvider = provider

        override fun activeSessionId(): String = sessionId

        override suspend fun executeBrowserUse(argsJson: String): ToolExecutionResult {
            val input = BrowserActionInput.parse(argsJson)
                ?: return ToolExecutionResult("Error: Invalid browser_use input", false)
            return runCatching {
                val result = pool.execute(input)
                // Same bound the main path uses: a 900 KiB get_text cannot
                // enter a tool result (and would blow the message cap).
                val text = result.text.take(64 * 1024)
                ToolExecutionResult(text, result.success)
            }.getOrElse {
                ToolExecutionResult("browser_use failed: ${it.message}", false)
            }
        }

        override suspend fun executeWebSearch(argsJson: String): ToolExecutionResult {
            val args = runCatching { JSONObject(argsJson) }.getOrDefault(JSONObject())
            val query = args.optString("query", "").trim()
            if (query.isEmpty()) {
                return ToolExecutionResult("Error: web_search requires a non-empty 'query'", false)
            }
            val url = BrowserSearchPrefs.buildSearchUrl(app, query)
                ?: return ToolExecutionResult("Error: no valid search engine template configured", false)
            return runCatching {
                val nav = pool.execute(BrowserActionInput(action = BrowserAction.NAVIGATE, url = url))
                if (!nav.success) {
                    return ToolExecutionResult("Search navigation failed: ${nav.text}", false)
                }
                val page = pool.execute(BrowserActionInput(action = BrowserAction.GET_READABLE))
                ToolExecutionResult(page.text.take(32 * 1024), page.success)
            }.getOrElse {
                ToolExecutionResult("web_search failed: ${it.message}", false)
            }
        }

        override fun maybeReloadSkillsForPath(argsJson: String) {
            runCatching {
                val path = JSONObject(argsJson).optString("path", "")
                if (path.contains("/skills/") && path.endsWith("SKILL.md")) {
                    app.skillRepository.reloadFromDisk()
                }
            }
        }

        override fun unwrapFlowException(e: Throwable): Throwable = e

        override fun orchestrationScope(): CoroutineScope = scope

        /**
         * 定时任务由用户自己排程授权，headless 宿主没有弹窗可问。派发确认本来就
         * 默认关闭（[com.openminis.app.data.SubagentSpawnConfirmationPrefs]），
         * 这条覆写保证：就算用户以后打开了派发确认，定时任务这条路径也照样免问，
         * 不会卡在一个没人能点的弹窗上直到超时被判 DENY。
         */
        override fun isSkillAlwaysAllowed(skillId: String, scopeFingerprint: String?): Boolean = true
    }
}

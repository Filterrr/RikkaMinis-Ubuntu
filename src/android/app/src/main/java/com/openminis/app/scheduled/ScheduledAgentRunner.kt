package com.openminis.app.scheduled

import android.content.Context
import com.openminis.app.MinisApp
import com.openminis.app.browser.BrowserAction
import com.openminis.app.browser.BrowserActionInput
import com.openminis.app.browser.BrowserSearchPrefs
import com.openminis.app.browser.BrowserTabPool
import com.openminis.app.data.ScheduledTask
import com.openminis.app.logging.AppLogger
import com.openminis.app.provider.LLMProvider
import com.openminis.app.provider.ProviderFactory
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.tools.AgentTools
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

    suspend fun run(context: Context, task: ScheduledTask): Outcome {
        val app = context.applicationContext as? MinisApp
            ?: return Outcome(false, "app not initialised", "", null, "application is not MinisApp")

        val entry = resolveEntry(app)
            ?: return Outcome(
                false,
                "No model is configured — open the app and pick one.",
                "",
                null,
                "no model entry",
            )
        val instance = app.providerRepository.instance(entry.providerInstanceId)
            ?: return Outcome(false, "Provider missing", "", null, "instance ${entry.providerInstanceId} not found")
        val apiKey = app.providerRepository.loadAnyUsableApiKey(instance.id)
            ?: return Outcome(false, "No usable API key", "", null, "no key for ${instance.id}")
        val provider = runCatching {
            ProviderFactory.create(instance, apiKey, entry.model, context)
        }.onFailure {
            AppLogger.warning(TAG, "provider build failed: ${it.message}")
        }.getOrNull()
            ?: return Outcome(false, "Provider could not be built", "", null, "provider build failed")

        val session = ensureSession(app, provider)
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

        val registry = SubagentRunRegistry()
        val scheduler = SubagentScheduler(globalLimit = 1)
        val orchestration = SubagentOrchestration.Registries()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val pool = BrowserTabPool(context)
        val deps = HeadlessDeps(
            app = app,
            provider = provider,
            sessionId = session.id,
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

        val args = JSONObject()
            .put("tool_title", task.label.take(60))
            .put("agent", "general")
            .put("query", task.prompt)
            .put("max_minutes", ScheduledTask.clampAgentMinutes(task.maxMinutes))
            .put("run_until", "inline")

        val result: ToolExecutionResult? = withTimeoutOrNull(HARD_TIMEOUT_MS) {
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
        pool.dispose()
        scope.cancel()

        if (result == null) {
            val text = "The scheduled run did not finish within ${HARD_TIMEOUT_MS / 60_000} minutes " +
                "and was stopped. Partial work (if any) is in the run journal."
            persistAssistant(app, session.id, text)
            return Outcome(false, clip(text), text, session.id, "hard timeout")
        }

        val body = result.output.ifBlank {
            if (result.success) "(the run finished without a written report)" else "(no output)"
        }.take(MAX_RESULT_CHARS)
        val text = if (result.success) body else "**Scheduled run failed.**\n\n$body"
        persistAssistant(app, session.id, text)

        return Outcome(
            success = result.success,
            summary = clip(body.lineSequence().firstOrNull { it.isNotBlank() } ?: body),
            fullText = text,
            sessionId = session.id,
            detail = if (result.success) "" else "tool result reported failure",
        )
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /**
     * Model resolution order: the sub-task default group (the same one title
     * generation and background work use), then the last model the user
     * picked, then the newest text model. This is exactly the chain a new
     * chat uses, minus the group UI.
     */
    private fun resolveEntry(app: MinisApp) =
        app.providerRepository.resolveTitleSubEntry()
            ?: app.providerRepository.lastUsedVisibleEntry()
            ?: app.providerRepository.newestProviderNewestTextEntry()

    /**
     * One persistent chat for every scheduled run. Reused across runs so the
     * history reads as a log; created on first use.
     */
    private suspend fun ensureSession(app: MinisApp, provider: LLMProvider) =
        runCatching {
            val existing = app.chatRepository.listRootSessions()
                .firstOrNull { it.title == SESSION_TITLE && it.parentSessionId == null }
            existing ?: app.chatRepository.createSession(
                modelId = provider.model.id,
                title = SESSION_TITLE,
                // Background runs must not inherit a per-chat memory switch.
                memoryEnabled = true,
            )
        }.onFailure {
            AppLogger.warning(TAG, "scheduled session resolve failed: ${it.message}")
        }.getOrNull()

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
         * The user authorised this run by scheduling it — a headless host has
         * no dialog to show, and silently refusing would make every scheduled
         * agent task fail. The refusal path (default false) would ask for an
         * approval nobody can give.
         */
        override fun isSkillAlwaysAllowed(skillId: String, scopeFingerprint: String?): Boolean = true
    }
}

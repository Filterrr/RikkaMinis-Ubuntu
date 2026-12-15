package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-collab-upgrades] Wiring guards.
 *
 * The pure logic in [SubagentHandoff] / [SubagentGroupMemo] /
 * [SubagentIsolation] / [SubagentRoleLimits] is unit-tested on its own. This
 * file pins the CHAIN, because every link is somewhere a later refactor can
 * drop the feature while all the unit tests stay green:
 *
 *   schema → runner parsing → preamble injection → both execution paths
 *   roster editor → data model → delegation → runner narrowing
 *   detail page → holder → runner steer mailbox
 *   schedule_task → ScheduledTask → store → unattended runner → notifier
 */
class SubagentCollaborationWiringTest {

    private val skill = ProductionSources.read("tools/SubagentSkill.kt")
    private val runner = ProductionSources.read("tools/SubagentRunner.kt")
    private val delegation = ProductionSources.read("tools/SubagentDelegation.kt")
    private val definition = ProductionSources.read("data/model/SubAgentDefinition.kt")
    private val viewModel = ProductionSources.read("ui/chat/ChatViewModel.kt")
    private val detail = ProductionSources.read("ui/subagent/SubagentDetailScreen.kt")
    private val editor = ProductionSources.read("ui/settings/SubAgentManagementScreen.kt")
    private val taskStore = ProductionSources.read("data/ScheduledTaskStore.kt")
    private val taskActions = ProductionSources.read("scheduled/ScheduledTaskActions.kt")
    private val agentRunner = ProductionSources.read("scheduled/ScheduledAgentRunner.kt")
    private val agentService = ProductionSources.read("scheduled/ScheduledAgentService.kt")
    private val scheduleEditor = ProductionSources.read("ui/settings/ScheduledTaskEditorDialog.kt")
    private val notifier = ProductionSources.read("notification/SubagentAskNotifier.kt")

    // ── Pipeline hand-off ────────────────────────────────────────────────

    @Test
    fun `spawn schema advertises pipe_from and isolation`() {
        assertTrue(skill.contains("\"pipe_from\" to AgentToolParam("))
        assertTrue(skill.contains("\"isolation\" to AgentToolParam("))
        assertTrue(skill.contains("\"depends_on\", \"pipe_from\", \"isolation\","))
    }

    @Test
    fun `runner validates pipe_from before registering a run`() {
        assertTrue(runner.contains("val pipeFrom = SubagentHandoff.parseIds("))
        assertTrue(runner.contains("val dependencyIds = (dependsOn + pipeFrom).distinct()"))
        assertTrue(runner.contains("unknown = dependencyIds.filter"))
        // both waits use the UNION, or a piped run starts before its source ends
        assertFalse(runner.contains("awaitDependencies(run, dependsOn, deadlineNanos)"))
    }

    @Test
    fun `hand-off reaches BOTH execution paths`() {
        assertTrue(runner.contains("private suspend fun prepareRunPreamble("))
        assertTrue(runner.contains("SubagentHandoff.build(sources)"))
        assertTrue(runner.contains("private fun mergePreamble(resumeContext: String, runPreamble: String)"))
        assertTrue("inline path", runner.contains("resumeContext = mergePreamble(resumeContext, runPreamble)"))
        // one call site per path
        val calls = Regex("prepareRunPreamble\\(").findAll(runner).count()
        assertTrue("expected 3 occurrences (definition + 2 call sites), got $calls", calls >= 3)
    }

    // ── Group scratchpad ─────────────────────────────────────────────────

    @Test
    fun `runner creates the batch board and tells the child where it is`() {
        assertTrue(runner.contains("SubagentGroupMemo.pathFor(groupId)"))
        assertTrue(runner.contains("SubagentGroupMemo.ensure(hostFile)"))
        assertTrue(runner.contains("SubagentGroupMemo.briefLine(sandboxPath, members)"))
        assertTrue(runner.contains("SubagentGroupMemo.readTail(file)"))
    }

    // ── Write isolation ──────────────────────────────────────────────────

    @Test
    fun `isolation prepares a copy and degrades loudly`() {
        assertTrue(runner.contains("val isolationMode = SubagentIsolation.normalize("))
        assertTrue(runner.contains("SubagentIsolation.copyTree(sharedHost, copyHost)"))
        assertTrue(runner.contains("SubagentIsolation.briefBlock(copyRoot, sharedRoot)"))
        // a failed copy must still start the run, with a notice
        assertTrue(runner.contains("[isolation failed:"))
        assertTrue(runner.contains("Isolation unavailable"))
    }

    // ── Role limits ──────────────────────────────────────────────────────

    @Test
    fun `roster carries the limits through every layer`() {
        assertTrue(definition.contains("var allowedTools: List<String>? = null,"))
        assertTrue(definition.contains("var disallowedTools: List<String> = emptyList(),"))
        assertTrue(definition.contains("var maxMinutes: Int = 0,"))
        assertTrue(definition.contains("var maxTokens: Long = 0L,"))
        // clamped on load, not only in the editor
        assertTrue(definition.contains("maxMinutes = maxMinutes.coerceIn("))
        assertTrue(delegation.contains("val allowedTools: List<String>? = null,"))
        assertTrue(viewModel.contains("disallowedTools = def.disallowedTools,"))
    }

    @Test
    fun `runner narrows role tools and only clamps wall clock minutes`() {
        assertTrue(runner.contains("SubagentRoleLimits.narrowAllowed("))
        assertTrue(runner.contains("SubagentRoleLimits.unionDenied("))
        assertTrue(runner.contains("SubagentRoleLimits.clampMinutes("))
        assertFalse(runner.contains("SubagentRoleLimits.clampTokens("))
    }

    @Test
    fun `legacy cumulative token arguments cannot set a run cap`() {
        assertFalse(skill.contains("\"max_tokens\" to AgentToolParam("))
        assertFalse(runner.contains("args.optLong(\"max_tokens\""))
        assertFalse(runner.contains("SubagentTokenBudget"))
        assertTrue(runner.contains("Legacy max_tokens arguments are deliberately ignored"))
    }

    @Test
    fun `roster editor exposes the switches and persists them`() {
        assertTrue(editor.contains("R.string.sub_agent_role_allow_shell"))
        assertTrue(editor.contains("R.string.sub_agent_role_allow_browser"))
        assertTrue(editor.contains("R.string.sub_agent_role_allow_writes"))
        assertTrue(editor.contains("disallowedTools = deniedTools,"))
        assertTrue(editor.contains("allowedTools = allowedTools.takeIf { it.isNotEmpty() }"))
        assertTrue(editor.contains("maxMinutes = maxMinutesText.toIntOrNull()"))
        assertTrue(editor.contains("maxTokens = 0L,"))
        assertFalse(editor.contains("maxTokensText"))
        // The whole denial list now remains editable; unchanged unrelated denials survive.
        assertTrue(editor.contains("initial?.disallowedTools.orEmpty().joinToString"))
        assertTrue(editor.contains("deniedTools.filterNot { it in tools }"))
    }

    // ── Live steer ───────────────────────────────────────────────────────

    @Test
    fun `detail page has a persistent steer composer wired to the holder`() {
        assertTrue(detail.contains("bottomBar = {"))
        assertTrue(detail.contains("SteerComposerBar("))
        assertTrue(detail.contains("ChatSubagentRunsHolder.steerRun"))
        assertTrue(detail.contains("private fun SteerComposerBar("))
    }

    // ── ask_user passthrough ─────────────────────────────────────────────

    @Test
    fun `a sub-agent question reaches the tray and is cleared on answer`() {
        assertTrue(notifier.contains("CHANNEL_ID = \"minis_subagent_question_v1\""))
        assertTrue(notifier.contains("minis://session/"))
        assertTrue(viewModel.contains("askingAgentLabel: String? = null,"))
        assertTrue(viewModel.contains("SubagentAskNotifier.notify("))
        assertTrue(viewModel.contains("SubagentAskNotifier.clear("))
        assertTrue(viewModel.contains("askingAgentLabel = agentLabel,"))
    }

    // ── Scheduled role binding + silent patrol ───────────────────────────

    @Test
    fun `task row persists the role and the silent flag`() {
        assertTrue(taskStore.contains("val agentRole: String? = null,"))
        assertTrue(taskStore.contains("val silentWhenOk: Boolean = false,"))
        assertTrue(taskStore.contains(".put(\"agentRole\", t.agentRole ?: JSONObject.NULL)"))
        assertTrue(taskStore.contains(".put(\"silentWhenOk\", t.silentWhenOk)"))
        assertTrue(taskStore.contains("o.optBoolean(\"silentWhenOk\", false)"))
        assertTrue(taskActions.contains("agentRole = draft.agentRole"))
        assertTrue(taskActions.contains("silentWhenOk = draft.silentWhenOk,"))
    }

    @Test
    fun `the unattended runner runs as the named role and applies the contract`() {
        assertTrue(agentRunner.contains("val roleName = task.agentRole?.trim().orEmpty()"))
        assertTrue(agentRunner.contains(".put(\"agent\", roleName.ifBlank { \"general\" })"))
        assertTrue(agentRunner.contains("ScheduledRunPolicy.withSilentContract(task.prompt)"))
        // without this the roster is empty in headless runs and the role fails
        assertTrue(agentRunner.contains("override fun configuredSubagents()"))
    }

    @Test
    fun `the service stays quiet only when the run is clear`() {
        assertTrue(agentService.contains("if (task.silentWhenOk &&"))
        assertTrue(agentService.contains("!ScheduledRunPolicy.isAlert("))
    }

    @Test
    fun `editor offers the role picker and the silent switch`() {
        assertTrue(scheduleEditor.contains("agentRoles: List<String> = emptyList(),"))
        assertTrue(scheduleEditor.contains("R.string.scheduled_task_agent_role"))
        assertTrue(scheduleEditor.contains("R.string.scheduled_task_silent_title"))
        assertTrue(scheduleEditor.contains("agentRole = if (mode == ScheduledTask.MODE_AGENT) agentRole else null,"))
    }

    @Test
    fun `schedule_task validates a role name against the roster`() {
        assertTrue(viewModel.contains("val agentRole = args.optString(\"agent_role\""))
        assertTrue(viewModel.contains("no configured sub-agent is named"))
        assertTrue(viewModel.contains("val silentWhenOk = mode == com.openminis.app.data.ScheduledTask.MODE_AGENT"))
    }
}
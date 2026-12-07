package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch3-user-controls] The runtime had steer/resume/extend logic, but only
 * the MODEL could reach them — a user watching a detached run had no direct
 * control. These guards pin the whole chain, because every link is a place
 * where a refactor can silently drop the feature:
 *
 *   holder (nav bridge) → ChatScreen publishing → ChatViewModel methods →
 *   registry / runner. Plus the detail-page affordances themselves.
 */
class SubagentUserControlsTest {

    private val holder = ProductionSources.read("ui/subagent/ChatSubagentRunsHolder.kt")
    private val chatScreen = ProductionSources.read("ui/chat/ChatScreen.kt")
    private val viewModel = ProductionSources.read("ui/chat/ChatViewModel.kt")
    private val detail = ProductionSources.read("ui/subagent/SubagentDetailScreen.kt")
    private val runner = ProductionSources.read("tools/SubagentRunner.kt")

    // ── Holder ──────────────────────────────────────────────────────────

    @Test
    fun `holder carries the three user actions and clears them`() {
        assertTrue(holder.contains("var steerRun: ((String, String) -> String)?"))
        assertTrue(holder.contains("var extendRun: ((String) -> String)?"))
        assertTrue(holder.contains("var resumeRun: ((String) -> String)?"))
        assertTrue(holder.contains("steerRun = onSteer"))
        assertTrue(holder.contains("extendRun = onExtend"))
        assertTrue(holder.contains("resumeRun = onResume"))
        assertTrue(holder.contains("steerRun = null"))
        assertTrue(holder.contains("extendRun = null"))
        assertTrue(holder.contains("resumeRun = null"))
    }

    @Test
    fun `chat screen publishes the actions from the view model`() {
        assertTrue(chatScreen.contains("onSteer = { id, message -> viewModel.steerSubagentRun(id, message) }"))
        assertTrue(chatScreen.contains("onExtend = { id -> viewModel.extendSubagentRun(id) }"))
        assertTrue(chatScreen.contains("onResume = { id -> viewModel.resumeSubagentRun(id) }"))
    }

    // ── ViewModel ───────────────────────────────────────────────────────

    @Test
    fun `steer goes through the same bounded mailbox as the model tool`() {
        assertTrue(viewModel.contains("fun steerSubagentRun(runId: String, message: String): String"))
        assertTrue(viewModel.contains("subagentRunRegistry.enqueueSteer(runId, clean)"))
        // A finished run must be refused, not silently queued.
        assertTrue(viewModel.contains("if (!run.isActive)"))
    }

    @Test
    fun `extend is the only caller of the runner budget entry`() {
        assertTrue(viewModel.contains("fun extendSubagentRun(runId: String, minutes: Int = 5): String"))
        assertTrue(viewModel.contains("subagentRunner.extendRunBudget(runId, minutes)"))
        assertTrue(runner.contains("fun extendRunBudget(runId: String, minutes: Int): Int?"))
        // The model's tool dispatch must not offer it.
        assertTrue(!runner.contains("\"extend_run\""))
        assertTrue(runner.contains("registry.appendNotice("))
    }

    @Test
    fun `resume spawns a detached continuation with the resume id`() {
        assertTrue(viewModel.contains("fun resumeSubagentRun(runId: String): String"))
        assertTrue(viewModel.contains("put(\"resume_run_id\", runId)"))
        assertTrue(viewModel.contains("put(\"run_until\", \"detach\")"))
        assertTrue(viewModel.contains("subagentRunner.executeSpawnAgent("))
        assertTrue(viewModel.contains("blockId = \"ui-resume-"))
    }

    // ── Detail page ─────────────────────────────────────────────────────

    @Test
    fun `detail page offers steer and extend for a live run`() {
        assertTrue(detail.contains("ChatSubagentRunsHolder.steerRun != null"))
        assertTrue(detail.contains("ChatSubagentRunsHolder.extendRun != null"))
        assertTrue(detail.contains("steerFeedback = null; steerOpen = true"))
        assertTrue(detail.contains("ChatSubagentRunsHolder.extendRun?.invoke(run.id)"))
    }

    @Test
    fun `detail page offers resume for a finished run only`() {
        assertTrue(detail.contains("!run.isActive && ChatSubagentRunsHolder.resumeRun != null"))
        assertTrue(detail.contains("ChatSubagentRunsHolder.resumeRun?.invoke(run.id)"))
        assertTrue(detail.contains("resumeConfirm = true"))
    }

    @Test
    fun `steer dialog is honest about turn-boundary delivery`() {
        val cleanDetail = SubagentSourceText.stripComments(detail)
        assertTrue(cleanDetail.contains("R.string.subagent_detail_steer_hint"))
        val resources = ProductionSources.mainRoot()!!.parentFile.parentFile.parentFile.parentFile
            .resolve("res/values/strings.xml").readText()
        assertTrue(resources.contains("next turn boundary"))
        assertTrue(resources.contains("is not interrupted"))
    }
}

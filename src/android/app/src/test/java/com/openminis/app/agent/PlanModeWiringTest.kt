package com.openminis.app.agent

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/main-agent-plan-mode] Source-grep wiring guard.
 *
 * [PlanModeGateTest] covers the DECISION. This pins the INTEGRATION, because
 * a perfectly tested gate that nobody calls protects nothing — the exact
 * shape of the sub-agent allowlist incident (see
 * `SubagentAllowedTools` header: the schema filter existed, the runtime
 * check did not, and a read-only researcher wrote files for real).
 *
 * Each assertion fails loudly and cannot flake: they are string checks on the
 * production tree.
 */
class PlanModeWiringTest {

    private fun vm(): String = ProductionSources.read("ui/chat/ChatViewModel.kt")

    private fun tools(): String = ProductionSources.read("tools/AgentTools.kt")

    private fun builder(): String = ProductionSources.read("agent/SystemPromptBuilder.kt")

    private fun assembler(): String = ProductionSources.read("agent/SystemPromptAssembler.kt")

    @Test
    fun `tool schema is filtered by the live plan flag`() {
        val t = tools()
        assertTrue(
            "makeAgentTools must accept planMode",
            t.contains("planMode: Boolean = false"),
        )
        assertTrue(
            "makeAgentTools must filter through PlanModeGate.schemaVisible",
            t.contains("PlanModeGate.schemaVisible("),
        )
        assertTrue(
            "ChatViewModel must pass the live flag, not a constant",
            vm().contains("val planMode = _planMode.value") && vm().contains("buildAgentTools(memoryOn, planMode)"),
        )
    }

    @Test
    fun `runtime gate sits inside executeTool before dispatch`() {
        val src = vm()
        assertTrue(
            "executeTool must consult PlanModeGate.check",
            src.contains("PlanModeGate\n            .check(_planMode.value, name, argsJson)"),
        )
        // The refusal must be returned BEFORE budget accounting and before
        // the dispatcher, otherwise a denied call still burns a tool slot or
        // (worse) reaches the tool branch.
        val gateIdx = src.indexOf("PlanModeGate\n            .check(")
        val budgetIdx = src.indexOf("T7-A: 观察 —— 工具调用消耗 tool_calls 预算")
        val dispatchIdx = src.indexOf("when (name) {\n                FileReadTool.NAME")
        assertTrue("gate must precede budget accounting", gateIdx in 0 until budgetIdx)
        assertTrue("gate must precede the dispatcher", gateIdx in 0 until dispatchIdx)
    }

    @Test
    fun `prompt carries the directive only when plan mode is on`() {
        assertTrue(
            "buildSystemPrompt must pass planModeFragment from the flag",
            vm().contains("planModeFragment = if (planMode)"),
        )
        assertTrue(
            "builder must forward planModeFragment",
            builder().contains("planMode = planModeFragment"),
        )
        val a = assembler()
        assertTrue(
            "assembler must append the plan directive",
            a.contains("if (fragments.planMode != null)"),
        )
        assertFalse(
            "plan directive must NOT be gated by memoryOn (it is not a memory surface)",
            a.substringAfter("if (fragments.planMode != null)").substringBefore("if (fragments.recentErrors")
                .contains("memory"),
        )
    }

    @Test
    fun `slash command toggles the gate`() {
        val src = vm()
        assertTrue(src.contains("id = \"plan\","))
        assertTrue(src.contains("\"plan\" -> setPlanMode(!_planMode.value)"))
        assertTrue(src.contains("if (name == \"plan\" || name == \"plan go\")"))
        assertTrue(
            "toggling mid-stream must be refused, not silently applied",
            src.contains("R.string.sysmsg_plan_mode_wait_turn"),
        )
        assertTrue(
            "session load must reset the flag (never persisted)",
            src.contains("_planMode.value = false"),
        )
    }
}

/*
 * [feat/main-agent-plan-mode] The drift guard.
 *
 * AgentTools.makeAgentTools registers ~20 tools. PlanModeGate keeps a
 * hardcoded allowlist; a NEW tool added to the roster but not classified
 * here would be silently dropped from the plan-mode schema. That is usually
 * the safe direction (fail-closed) — the real risk is the reverse: a read
 * tool silently vanishing and the model flailing, or a write tool being
 * assumed blocked because nobody wrote down what "blocked" means.
 *
 * This test makes the roster explicit: every wire name AgentTools can
 * register must be classified. Adding a tool without deciding its plan-mode
 * fate fails at build time, not in production.
 */
class PlanModeRosterParityTest {

    private val CALL_SITE_WIRE_NAMES = mapOf(
        "FileReadTool" to "file_read",
        "FileWriteTool" to "file_write",
        "FileEditTool" to "file_edit",
        "ApplyPatchTool" to "apply_patch",
        "ReadImageTool" to "read_image",
        "MemoryRollupTool" to "memory_rollup",
        "AgentProfiles" to "list_agents",
        "SubagentOrchestrationTools" to "join_subagents",
        // [T-agent-file-tools]
        "FileGlobTool" to "file_glob",
        "GrepSearchTool" to "grep_search",
        "PdfExtractTool" to "pdf_extract",
        "OcrTool" to "ocr",
        // [T-agent-http-tools]
        "HttpRequestTool" to "http_request",
        "WebFetchTool" to "web_fetch",
        // [T-agent-data-tools]
        "SessionSearchTool" to "session_search",
        "ArtifactListTool" to "artifact_list",
        "SkillListTool" to "skill_list",
        "SkillReadTool" to "skill_read",
        "ProjectListTool" to "project_list",
        "ProjectBindTool" to "project_bind",
        "ModelListTool" to "model_list",
        "UsageSummaryTool" to "usage_summary",
        "WorkflowListTool" to "workflow_list",
        "ShareTextTool" to "share_text",
        "ReadAloudTool" to "read_aloud",
    )

    /** Tools the roster can hold that plan mode never offers. */
    private val plannedOut = setOf(
        "file_write", "file_edit", "apply_patch", "memory_write",
        "memory_rollup", "spawn_agent", "schedule_task", "shell_job",
        // [T-agent-http-tools] http_request can POST/PUT/DELETE — not read-only
        "http_request",
        // [T-agent-data-tools] mutating / UI side effects
        "project_bind", "share_text", "read_aloud",
    )

    private fun roster(): Set<String> {
        val src = ProductionSources.read("tools/AgentTools.kt")
        val fromLiteral = Regex("\\bname\\s*=\\s*\"([a-z_]+)\"")
            .findAll(src).map { it.groupValues[1] }.toSet()
        val fromCall = Regex("add\\((\\w+)\\.(?:definition|agentToolDefinition)\\(\\)\\)")
            .findAll(src).map { it.groupValues[1] }.toSet()
        val unmapped = fromCall.filter { it !in CALL_SITE_WIRE_NAMES }
        assertTrue(
            "definition() helper(s) $unmapped appear in AgentTools with no " +
                "wire-name mapping in this test",
            unmapped.isEmpty(),
        )
        return fromLiteral + fromCall.mapNotNull { CALL_SITE_WIRE_NAMES[it] }.toSet()
    }

    @Test
    fun `every roster tool is classified by PlanModeGate`() {
        val unknown = roster() - PlanModeGate.SCHEMA_TOOLS - plannedOut
        assertTrue(
            "new tool(s) $unknown are in AgentTools but not classified by " +
                "PlanModeGate. Decide: SCHEMA_TOOLS (safe read-only during " +
                "planning) or plannedOut in this test.",
            unknown.isEmpty(),
        )
    }

    @Test
    fun `no tool is classified twice`() {
        val overlap = PlanModeGate.SCHEMA_TOOLS intersect plannedOut
        assertTrue("tool classified twice: $overlap", overlap.isEmpty())
    }

    @Test
    fun `every schema-visible tool actually passes the runtime gate`() {
        // The directive promises these tools; if check() refuses one, the
        // prompt lies. Same contradiction the sub-agent contract fixed.
        PlanModeGate.SCHEMA_TOOLS
            .filter { it != "shell_execute" }
            .forEach { name ->
                assertNull(
                    "schema advertises $name but check() refuses it",
                    PlanModeGate.check(true, name, "{}"),
                )
            }
    }

    @Test
    fun `planned-out tools are refused at runtime`() {
        plannedOut.forEach { name ->
            assertNotNull(
                "$name is planned-out but check() lets it through",
                PlanModeGate.check(true, name, "{}"),
            )
        }
    }
}

/**
 * [feat/main-agent-plan-mode] "New chat starts unlocked" guard.
 *
 * Why this exists: New Chat can land on the SAME ChatViewModel instance
 * (ComposerDraftStore reuses a draft id while the slot is occupied, and
 * ChatViewModelStore keys VMs by sessionId). The VM's `init { loadSession() }`
 * runs once, so a per-VM flag armed in the previous chat survives into what
 * the user sees as a brand-new conversation. The agent then refuses to write
 * for no visible reason.
 *
 * The reset therefore has to live at every LEAVE-THIS-CHAT boundary, not in
 * loadSession — and every entry point has to call the same method, because
 * there are four of them (drawer, toolbar, context-exhausted dialog, clear).
 */
class PlanModeNewSessionResetTest {

    private fun vm(): String = ProductionSources.read("ui/chat/ChatViewModel.kt")

    private fun screen(): String = ProductionSources.read("ui/chat/ChatScreen.kt")

    @Test
    fun `new session helper exists and disarms plan mode`() {
        val src = vm()
        val idx = src.indexOf("fun beginNewSessionFromThisChat(onReady:")
        assertTrue("beginNewSessionFromThisChat must exist", idx >= 0)
        val body = src.substring(idx, idx + 400)
        assertTrue(
            "the new-session boundary must reset plan mode",
            body.contains("_planMode.value = false"),
        )
        assertTrue(
            "it must still promote a non-empty draft (text must not be lost)",
            body.contains("promoteDraftIfNeeded()"),
        )
    }

    @Test
    fun `every New Chat entry point goes through the reset`() {
        val s = screen()
        // Three navigation entry points: drawer row, toolbar pencil, and the
        // context-exhausted dialog's "New Chat".
        assertEquals(
            "all New Chat entry points must call beginNewSessionFromThisChat",
            3,
            Regex("viewModel\\.beginNewSessionFromThisChat\\s*\\{").findAll(s).count(),
        )
        assertFalse(
            "an entry point still calls promoteDraftIfNeeded directly — it " +
                "would skip the plan-mode reset",
            s.contains("viewModel.promoteDraftIfNeeded()"),
        )
    }

    @Test
    fun `clear chat disarms plan mode too`() {
        val src = vm()
        val idx = src.indexOf("fun clearChat()")
        assertTrue("clearChat must exist", idx >= 0)
        val body = src.substring(idx, idx + 2000)
        assertTrue(
            "clearChat must reset plan mode — a cleared chat is a fresh start",
            body.contains("_planMode.value = false"),
        )
    }

    @Test
    fun `in-session toggling is still allowed and not persisted`() {
        val src = vm()
        // The requirement is "reset on NEW session, keep within a session" —
        // so there must be an assignment that is NOT a reset-to-false, and no
        // persistence of the flag.
        assertTrue(
            "setPlanMode must still assign the chosen value inside a session",
            src.contains("_planMode.value = enabled"),
        )
        assertFalse(
            "plan mode must not be written to the session row (it is not " +
                "a persisted preference)",
            Regex("update[A-Za-z]*\\([^)]*planMode").containsMatchIn(src),
        )
    }
}

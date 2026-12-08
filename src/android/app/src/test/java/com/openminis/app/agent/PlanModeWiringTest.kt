package com.openminis.app.agent

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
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
            vm().contains("planMode = _planMode.value"),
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
            vm().contains("planModeFragment = if (_planMode.value)"),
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

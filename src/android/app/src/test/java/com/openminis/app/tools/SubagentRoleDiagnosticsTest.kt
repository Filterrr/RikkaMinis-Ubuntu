package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch3-role-diagnostics] The pre-spawn preview must state what will
 * ACTUALLY run. Each test pins one layer of the composition, because the
 * bug class this replaces is "the editor showed one thing and the runtime
 * did another".
 */
class SubagentRoleDiagnosticsTest {

    private fun input(
        name: String = "coder",
        description: String = "writes code",
        instructions: String = "be careful",
        modelGroupId: String? = null,
        thinking: String? = null,
        isBuiltIn: Boolean = false,
        conflict: String? = null,
        skills: Set<String> = emptySet(),
        groups: Map<String, String> = emptyMap(),
    ) = SubagentRoleDiagnostics.Input(
        name = name,
        description = description,
        instructions = instructions,
        modelGroupId = modelGroupId,
        thinkingLabel = thinking,
        isBuiltIn = isBuiltIn,
        conflictName = conflict,
        installedSkillNames = skills,
        modelGroupNames = groups,
        artifactsDirTemplate = "/var/minis/workspace/subagents",
    )

    private fun SubagentRoleDiagnostics.Report.line(label: String): String? =
        lines.firstOrNull { it.label == label }?.value

    @Test
    fun `a custom role without a skill runs on the default runtime and says so`() {
        val report = SubagentRoleDiagnostics.diagnose(input())
        assertEquals(
            "general-agent (no installed skill named 'coder' — runs on general-agent)",
            report.line("runtime"),
        )
        assertTrue(report.ok)
    }

    @Test
    fun `a name matching an installed skill runs as that skill`() {
        val report = SubagentRoleDiagnostics.diagnose(input(skills = setOf("coder")))
        assertEquals("coder (installed skill)", report.line("runtime"))
        assertTrue(report.ok)
    }

    @Test
    fun `empty instructions are reported as runtime default, not a defect`() {
        val report = SubagentRoleDiagnostics.diagnose(input(instructions = ""))
        assertTrue(report.line("instructions")!!.contains("runtime default only"))
        assertTrue(report.ok)
    }

    @Test
    fun `auto group is valid and pinned group shows its name`() {
        val auto = SubagentRoleDiagnostics.diagnose(input())
        assertTrue(auto.line("model group")!!.startsWith("Auto"))

        val pinned = SubagentRoleDiagnostics.diagnose(
            input(modelGroupId = "g1", groups = mapOf("g1" to "Fast")),
        )
        assertEquals("Fast (pinned)", pinned.line("model group"))
        assertTrue(pinned.ok)
    }

    @Test
    fun `a dangling model group is a warning, not silence`() {
        val report = SubagentRoleDiagnostics.diagnose(input(modelGroupId = "deleted"))
        assertTrue(report.line("model group")!!.startsWith("MISSING"))
        assertFalse(report.ok)
        assertTrue(report.warnings.any { it.text.contains("no longer exists") })
    }

    @Test
    fun `thinking override vs inherit is stated`() {
        assertEquals(
            "inherit from the resolved model group",
            SubagentRoleDiagnostics.diagnose(input()).line("thinking"),
        )
        assertEquals(
            "High (override)",
            SubagentRoleDiagnostics.diagnose(input(thinking = "High")).line("thinking"),
        )
    }

    @Test
    fun `duplicate folded name warns that one entry will be dropped`() {
        val report = SubagentRoleDiagnostics.diagnose(input(conflict = "Coder"))
        assertFalse(report.ok)
        assertTrue(report.warnings.any { it.text.contains("Coder") && it.text.contains("dropped") })
    }

    @Test
    fun `invalid wire name warns for custom roles but not the built-in`() {
        val bad = SubagentRoleDiagnostics.diagnose(input(name = "我的角色"))
        assertTrue(bad.warnings.any { it.text.contains("enum") })

        val builtIn = SubagentRoleDiagnostics.diagnose(
            input(name = "General Sub Agent", isBuiltIn = true),
        )
        assertTrue("the built-in's space is deliberate", builtIn.ok)
    }

    @Test
    fun `empty description blocks discovery`() {
        val report = SubagentRoleDiagnostics.diagnose(input(description = ""))
        assertTrue(report.warnings.any { it.text.contains("description is empty") })
    }

    @Test
    fun `over-limit instructions and description report truncation`() {
        val report = SubagentRoleDiagnostics.diagnose(
            input(instructions = "x".repeat(4100), description = "d".repeat(210)),
        )
        assertTrue(report.warnings.any { it.text.contains("instructions are") })
        assertTrue(report.warnings.any { it.text.contains("description is over") })
    }

    @Test
    fun `workspace template is shown`() {
        val report = SubagentRoleDiagnostics.diagnose(input())
        assertEquals(
            "/var/minis/workspace/subagents/<run-id>",
            report.line("workspace"),
        )
    }

    @Test
    fun `report lines explain every layer`() {
        val labels = SubagentRoleDiagnostics.diagnose(input()).lines.map { it.label }
        assertEquals(
            listOf("runtime", "instructions", "model group", "thinking", "workspace"),
            labels,
        )
    }

    // ── UI wiring guards (Compose cannot compile on the pure JVM) ────────

    @Test
    fun `editor offers the diagnostics before spawn`() {
        val src = com.openminis.app.ProductionSources.read(
            "ui/settings/SubAgentManagementScreen.kt",
        )
        assertTrue(src.contains("SubagentRoleDiagnostics.diagnose("))
        assertTrue(src.contains("sub_agent_roster_test_role"))
        assertTrue(src.contains("SubagentRoleDiagnostics.Input("))
        assertTrue(
            "diagnostics must receive the installed skill names",
            src.contains("installedSkillNames = availableSkillNames()"),
        )
    }
}

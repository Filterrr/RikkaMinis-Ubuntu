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
        name: String = "my-writer",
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
            "general (no installed skill or built-in profile named 'my-writer' — " +
                "runs on general with this role's instructions appended)",
            report.line("runtime"),
        )
        assertTrue(report.ok)
    }

    @Test
    fun `a name matching an installed skill runs as that skill`() {
        val report = SubagentRoleDiagnostics.diagnose(input(name = "coder", skills = setOf("coder")))
        assertEquals("coder (installed sub-agent skill)", report.line("runtime"))
        assertTrue(report.ok)
    }

    /**
     * [fix/role-diagnostics] Built-in profiles ARE runtimes
     * (`AgentProfiles.find(n) != null` in the runner's `skillExists`). The
     * preview used to call a role named `researcher` "no installed skill — runs
     * on a retired skill name", which was both false and a different runtime than the
     * runner picked.
     */
    @Test
    fun `a name matching a built-in profile runs that profile`() {
        val report = SubagentRoleDiagnostics.diagnose(input(name = "researcher"))
        assertEquals("researcher (built-in profile)", report.line("runtime"))
        assertTrue(report.ok)
    }

    /** The runtime matches names through nameKey folding, not `==`. */
    @Test
    fun `profile matching folds case like the resolver does`() {
        val report = SubagentRoleDiagnostics.diagnose(input(name = "  RESEARCHER  "))
        assertEquals("researcher (built-in profile)", report.line("runtime"))
    }

    /**
     * [fix/role-diagnostics] A Chinese name is a perfectly good role name: the
     * editor's rule is Unicode-letter based, resolution folds through
     * SubagentNameKey, and `spawn_agent.agent` is a string, not an enum. The
     * diagnostics used to flag it — the exact bug reported from the app.
     */
    @Test
    fun `a Chinese role name is valid and reported honestly`() {
        val report = SubagentRoleDiagnostics.diagnose(input(name = "调研员"))
        assertTrue(
            "no name warning for a Unicode name: ${report.warnings.map { it.text }}",
            report.warnings.isEmpty(),
        )
        assertEquals(
            "general (no installed skill or built-in profile named '调研员' — " +
                "runs on general with this role's instructions appended)",
            report.line("runtime"),
        )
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
    fun `a name the editor would refuse is warned about, the built-in is not`() {
        // Same rule as the editor now — a leading digit is refused by both.
        val bad = SubagentRoleDiagnostics.diagnose(input(name = "1-writer"))
        assertTrue(
            "warning: ${bad.warnings.map { it.text }}",
            bad.warnings.any { it.text.contains("must start with a letter") },
        )

        val builtIn = SubagentRoleDiagnostics.diagnose(
            input(name = "General Sub Agent", isBuiltIn = true),
        )
        assertTrue("the built-in's space is deliberate", builtIn.ok)
    }

    /**
     * [fix/role-diagnostics] ONE rule, one place. The editor and the preview
     * each carried a regex; the editor's accepted Unicode, the preview's was
     * ASCII-only, so the same screen contradicted itself.
     */
    @Test
    fun `editor and diagnostics share one name rule`() {
        val editor = com.openminis.app.ProductionSources.read(
            "ui/settings/SubAgentManagementScreen.kt",
        )
        val diag = com.openminis.app.ProductionSources.read(
            "tools/SubagentRoleDiagnostics.kt",
        )
        assertTrue("editor must use the shared rule", editor.contains("SubAgentRoster.isValidName(name)"))
        assertFalse(
            "no second regex in the editor",
            editor.contains("Regex(\"^[") || editor.contains("Regex(\"^[\\"),
        )
        assertTrue("diagnostics must use the shared rule", diag.contains("SubAgentRoster.isValidName(input.name)"))
        assertFalse("no ASCII-only rule left", diag.contains("[A-Za-z][A-Za-z0-9_-]"))
    }

    /**
     * The constants the preview uses to describe the runtime must track the
     * real catalogue, or the preview drifts again.
     */
    @Test
    fun `runtime constants mirror the profile catalogue`() {
        assertEquals(
            AgentProfiles.ALL.map { it.id }.toSet(),
            SubagentRoleDiagnostics.DEFAULT_BUILT_IN_PROFILE_IDS,
        )
        assertEquals(AgentProfiles.default().id, SubagentRoleDiagnostics.DEFAULT_RUNTIME)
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
        // [fix/role-diagnostics] The report must be ONE text block with
        // explicit newlines: separate Text nodes get concatenated when the
        // dialog content is copied, and the user read it as one run-on line.
        assertTrue(
            "facts render as one newline-joined block",
            src.contains("report.lines.joinToString(\"\\n\")"),
        )
        assertTrue(
            "warnings render as one newline-joined block",
            src.contains("report.warnings.joinToString(\"\\n\")"),
        )
    }
}

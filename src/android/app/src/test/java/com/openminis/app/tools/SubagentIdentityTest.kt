package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.*
import org.junit.Test

/** Actual selected identity, not the shared implementation runtime or task title. */
class SubagentIdentityTest {
    private fun run(
        name: String = "General",
        skillId: String = "profile:general",
        kind: String = "profile",
        selected: String = "",
        title: String = "Sub-agent",
    ) = SubagentRunRegistry.Run(
        id = "run-identity", blockId = "block", skillId = skillId,
        skillName = name, query = "check the patch", title = title,
        agentKind = kind, agentDisplayName = selected,
    )

    @Test fun `every built-in profile keeps its actual identity`() {
        for (profile in AgentProfiles.ALL) {
            val identity = SubagentStackSummary.identity(run(profile.name, profile.skillId))
            assertEquals(profile.name, identity.label)
            assertTrue(identity.builtIn)
            assertEquals(profile.id == "general", identity.useGeneralLabel)
            assertNull(identity.detail)
        }
    }

    @Test fun `configured Chinese roles on General are not renamed to General`() {
        for (name in listOf("验校员", "代码侦查", "数据员", "调研员")) {
            val identity = SubagentStackSummary.identity(run(selected = name))
            assertEquals(name, identity.label)
            assertFalse(identity.useGeneralLabel)
        }
    }

    @Test fun `configured role name beats a non-general profile runtime as well`() {
        val identity = SubagentStackSummary.identity(
            run("Researcher", "profile:researcher", selected = "调研员"),
        )
        assertEquals("调研员", identity.label)
        assertFalse(identity.useGeneralLabel)
    }

    @Test fun `installed skill keeps its actual name even when named General`() {
        val identity = SubagentStackSummary.identity(run("General", "skill-1", "skill"))
        assertEquals("General", identity.label)
        assertFalse(identity.builtIn)
        assertFalse(identity.useGeneralLabel)
    }

    @Test fun `an installed same-name profile override is not mislabeled built-in`() {
        val identity = SubagentStackSummary.identity(run("researcher", "skill-1", "skill"))
        assertEquals("researcher", identity.label)
        assertFalse(identity.builtIn)
        assertFalse(identity.useGeneralLabel)
    }

    @Test fun `a named role preserves the task title as detail`() {
        val identity = SubagentStackSummary.identity(run(selected = "代码侦查", title = "检查解析器"))
        assertEquals("代码侦查", identity.label)
        assertEquals("检查解析器", identity.detail)
    }

    @Test fun `a title equal to a selected role is not repeated`() {
        val identity = SubagentStackSummary.identity(run(selected = "CodeScout", title = "codescout"))
        assertEquals("CodeScout", identity.label)
        assertNull(identity.detail)
    }

    @Test fun `surrounding whitespace never hides the selected role`() {
        val identity = SubagentStackSummary.identity(run(selected = "  调研员  ", title = " Sub-agent "))
        assertEquals("调研员", identity.label)
        assertFalse(identity.useGeneralLabel)
        assertNull(identity.detail)
    }

    @Test fun `legacy records without selected identity keep their runtime name`() {
        val identity = SubagentStackSummary.identity(run("Reviewer", "profile:reviewer"))
        assertEquals("Reviewer", identity.label)
        assertFalse(identity.useGeneralLabel)
    }

    @Test fun `missing names fall back to stable profile or skill identifiers`() {
        assertEquals("ops", SubagentStackSummary.identity(run("", "profile:ops")).label)
        assertEquals("my-skill", SubagentStackSummary.identity(run("", "my-skill", "skill")).label)
        assertTrue(SubagentStackSummary.identity(run("", "profile:general")).useGeneralLabel)
    }

    @Test fun `profile ids override a misleading General display name`() {
        val identity = SubagentStackSummary.identity(run("General", "profile:reviewer"))
        assertFalse(identity.useGeneralLabel)
    }

    private fun role(name: String, builtIn: Boolean = false) = SubagentDelegation.ConfiguredAgent(
        name = name, description = "route for $name", instructions = "inspect the evidence",
        isBuiltIn = builtIn,
    )

    @Test fun `role identity flows from routing through queued registry into title`() {
        val selected = SubagentDelegation.resolve(
            "代码侦查", emptyList(), listOf(role("General Sub Agent", true), role("代码侦查")),
            { false }, "general",
        )!!
        assertEquals("general", selected.skillName)
        assertEquals("代码侦查", selected.displayName)
        val registry = SubagentRunRegistry()
        val result = registry.registerOrReuse(
            "b", "profile:general", "General", "q", "审查改动", 10,
            queued = true, agentKind = "profile", agentDisplayName = selected.displayName,
        )
        assertTrue(result.run.isQueued)
        val identity = SubagentStackSummary.identity(result.run)
        assertEquals("代码侦查", identity.label)
        assertEquals("审查改动", identity.detail)
        assertFalse(identity.useGeneralLabel)
        registry.markExecuting(result.run.id)
        assertEquals("代码侦查", SubagentStackSummary.identity(registry.runs.value.single()).label)
        registry.finish(result.run.id, SubagentRunRegistry.RunStatus.SUCCESS)
        assertEquals("代码侦查", SubagentStackSummary.identity(registry.runs.value.single()).label)
    }

    @Test fun `default aliases retain general localization instead of roster wire name`() {
        for (alias in listOf("", "general", "builtin.general", "General Sub Agent")) {
            val selected = SubagentDelegation.resolve(
                alias, emptyList(), listOf(role("General Sub Agent", true)), { false }, "general",
            )!!
            assertEquals("", selected.displayName)
            assertTrue(SubagentStackSummary.identity(run(selected = selected.displayName)).useGeneralLabel)
        }
    }

    @Test fun `matched role names preserve canonical spelling rather than request spelling`() {
        val selected = SubagentDelegation.resolve(
            "  reviewer ", emptyList(), listOf(role("Reviewer")), { true }, "general",
        )!!
        assertEquals("Reviewer", selected.displayName)
        assertEquals("Reviewer", selected.skillName)
    }

    @Test fun `a configured fallback on an installed skill retains the role name`() {
        val selected = SubagentDelegation.resolve(
            "验校员", emptyList(), listOf(role("验校员")), { false }, "fixture-agent",
        )!!
        assertEquals("fixture-agent", selected.skillName)
        val identity = SubagentStackSummary.identity(
            run("fixture-agent", "installed-general", "skill", selected.displayName),
        )
        assertEquals("验校员", identity.label)
        assertFalse(identity.useGeneralLabel)
    }

    @Test fun `plain skills have no configured role overlay`() {
        val selected = SubagentDelegation.resolve(
            "research-skill", listOf(SubagentRosterHint.Entry("research-skill", "read-only")),
            emptyList(), { true }, "general",
        )!!
        assertEquals("", selected.displayName)
        assertEquals("research-skill", selected.skillName)
    }

    @Test fun `register and registerOrReuse both retain selected identity`() {
        val registry = SubagentRunRegistry()
        val direct = registry.register("b1", "s1", "General", "q1", "task", 10, agentDisplayName = "验校员")
        assertEquals("验校员", direct.agentDisplayName)
        val first = registry.registerOrReuse("b2", "s2", "General", "q2", "task", 10, agentDisplayName = "调研员")
        val duplicate = registry.registerOrReuse("b3", "s2", "General", "q2", "task", 10, agentDisplayName = "调研员")
        assertTrue(duplicate.reused)
        assertEquals(first.run.id, duplicate.run.id)
        assertEquals("调研员", duplicate.run.agentDisplayName)
    }

    @Test fun `archive round trip preserves selected identity and reads old archives`() {
        val snapshot = SubagentResumeArchive.Snapshot(
            runId = "r", skillId = "profile:general", skillName = "General", status = "SUCCESS",
            error = "", turns = 1, maxTurns = 10, report = "verified", artifacts = emptyList(),
            agentKind = "profile", agentDisplayName = "数据员",
        )
        val json = SubagentResumeArchive.toJson(snapshot)
        assertEquals(snapshot, SubagentResumeArchive.parse(json))
        val legacy = org.json.JSONObject(json).apply { remove("agentDisplayName") }.toString()
        assertEquals("", SubagentResumeArchive.parse(legacy)!!.agentDisplayName)
    }

    @Test fun `both UI titles use general-only localization and keep built-in badge separate`() {
        val row = ProductionSources.read("ui/chat/SubagentPromptRow.kt")
        val detail = ProductionSources.read("ui/subagent/SubagentDetailScreen.kt")
        assertTrue(row.contains("val nameText = if (identity.useGeneralLabel)"))
        assertTrue(row.contains("if (identity.builtIn)"))
        assertTrue(detail.contains("identity.useGeneralLabel -> builtInName"))
        assertFalse(detail.contains("identity.builtIn -> builtInName"))
        assertTrue(detail.contains("else -> identity.label"))
    }

    @Test fun `runtime registers and archives resolved role identity`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("agentDisplayName = delegation?.displayName.orEmpty()"))
        assertTrue(runner.contains("agentDisplayName = s.agentDisplayName"))
    }
}

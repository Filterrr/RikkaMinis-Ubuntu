package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [fix/subagent-roster-discovery] The splice that was missing.
 *
 * `ChatViewModel.agentTools` used to build the FULL roster (names + routing
 * descriptions, up to 1600 chars) on every turn and hand it to
 * `SubagentSkill.definition`, which never read the parameter: dead weight on
 * every request, and the reason a role the user just saved in Settings was
 * only reachable if the model happened to call `list_agents` on its own.
 *
 * The names-only list ([SubagentRosterHint.names], see the roster tests for
 * its budget rules) now actually reaches the `agent` parameter. These tests
 * fail if that wiring regresses — the exact failure mode that made "saved a
 * sub-agent, nobody ever calls it" look like a persistence bug.
 */
class SubagentConfiguredRolesSchemaTest {

    @Test
    fun `the spawn schema names the configured roles`() {
        val def = SubagentSkill.definition(configuredRoles = "Reviewer, Writer")
        val agentParam = def.parameters["agent"]
        assertEquals("the schema must still declare agent", "string", agentParam?.type)
        val description = agentParam?.description.orEmpty()
        assertTrue(
            "configured role names must reach the model: $description",
            description.contains("Roles the user configured") &&
                description.contains("Reviewer, Writer"),
        )
        assertTrue(
            "the routing descriptions stay behind list_agents",
            description.contains("list_agents"),
        )
    }

    @Test
    fun `an empty configured roster leaves the schema untouched`() {
        val def = SubagentSkill.definition(configuredRoles = "")
        val description = def.parameters["agent"]?.description.orEmpty()
        assertFalse(
            "no roles must not add an empty sentence",
            description.contains("Roles the user configured"),
        )
        // The pre-existing pointer lives on the TOOL description, not the
        // parameter: installed skills are still discovered through
        // list_agents, so that sentence must survive untouched.
        assertTrue(
            "the tool-level list_agents pointer must survive: ${def.description}",
            def.description.contains("list_agents"),
        )
    }

    @Test
    fun `the built-in profile menu is still spelled out`() {
        // The splice must not have replaced the static guidance; it is an
        // addition, not a rewrite.
        val description = SubagentSkill.definition(configuredRoles = "Reviewer")
            .parameters["agent"]?.description.orEmpty()
        assertTrue(description.contains("general | researcher | coder | reviewer | ops"))
    }
}
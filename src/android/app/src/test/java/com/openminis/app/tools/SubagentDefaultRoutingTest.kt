package com.openminis.app.tools

import org.junit.Assert.*
import org.junit.Test

class SubagentDefaultRoutingTest {
    private val builtIn = SubagentDelegation.ConfiguredAgent(
        name = "General Sub Agent", description = "Default", instructions = "Keep evidence",
        modelGroupId = "cheap-group", thinkingLevelOverride = "high", isBuiltIn = true,
    )
    @Test fun `default aliases carry user settings into general profile`() {
        for (name in listOf("", "general", "General", "builtin.general", "General Sub Agent")) {
            val target = SubagentDelegation.resolve(name, emptyList(), listOf(builtIn), { false }, "general")!!
            assertEquals("general", target.skillName)
            assertEquals("Keep evidence", target.extraInstructions)
            assertEquals("cheap-group", target.modelGroupId)
            assertEquals("high", target.thinkingLevelOverride)
        }
    }
    @Test fun `configured specialty needs no installed runtime skill`() {
        val custom = builtIn.copy(name = "审计员", isBuiltIn = false, instructions = "Read only")
        val target = SubagentDelegation.resolve("审计员", emptyList(), listOf(builtIn, custom), { false }, "general")!!
        assertEquals("general", target.skillName)
        assertEquals("Read only", target.extraInstructions)
    }
    @Test fun `empty roster defaults to runtime supplied by host`() {
        assertEquals("general", SubagentDelegation.resolve(null, emptyList(), emptyList(), { false }, "general")!!.skillName)
    }
}

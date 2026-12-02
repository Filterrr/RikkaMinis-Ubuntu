package com.openminis.app.tools

import com.openminis.app.ProductionSources
import com.openminis.app.data.model.SubAgentDefinition
import com.openminis.app.data.model.SubAgentRoster
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch2] The editor used to accept a duplicate name, save "successfully",
 * and then SubAgentRoster.normalize silently dropped the later entry — the
 * row vanished on reload with no error anywhere. These pin the shared
 * conflict rule (same nameKey folding as minis-config's SubAgentsCollection)
 * and the UI wiring that refuses the save before it happens.
 */
class SubagentRosterNameConflictTest {

    private fun def(name: String, id: String = name) =
        SubAgentDefinition(id = id, name = name, description = "d")

    @Test
    fun `exact duplicate conflicts`() {
        val roster = listOf(def("Coder"))
        assertTrue(SubAgentRoster.nameConflict("Coder", roster, excludingId = null))
    }

    @Test
    fun `folded duplicate conflicts — case diacritics whitespace`() {
        val roster = listOf(def("Resume-Agent"))
        // nameKey folds case, diacritics and outer whitespace (NOT -/_).
        assertTrue(SubAgentRoster.nameConflict("resume-agent", roster, excludingId = null))
        assertTrue(SubAgentRoster.nameConflict("RESUME-AGENT", roster, excludingId = null))
        assertTrue(SubAgentRoster.nameConflict("  Resume-Agent  ", roster, excludingId = null))
        assertTrue(SubAgentRoster.nameConflict("Résumé-Agent", roster, excludingId = null))
        // Dash vs underscore are DISTINCT keys — same rule as the resolver.
        assertFalse(SubAgentRoster.nameConflict("Resume_Agent", roster, excludingId = null))
    }

    @Test
    fun `editing own row is not a conflict with itself`() {
        val roster = listOf(def("Coder", id = "id-1"), def("Tester", id = "id-2"))
        assertFalse(SubAgentRoster.nameConflict("coder", roster, excludingId = "id-1"))
        // …but still conflicts with the OTHER row.
        assertTrue(SubAgentRoster.nameConflict("tester", roster, excludingId = "id-1"))
    }

    @Test
    fun `distinct names do not conflict`() {
        val roster = listOf(def("Coder"))
        assertFalse(SubAgentRoster.nameConflict("Reviewer", roster, excludingId = null))
    }

    @Test
    fun `blank never conflicts — the blank check owns that error`() {
        val roster = listOf(def("Coder"))
        assertFalse(SubAgentRoster.nameConflict("", roster, excludingId = null))
        assertFalse(SubAgentRoster.nameConflict("   ", roster, excludingId = null))
    }

    @Test
    fun `conflict rule agrees with normalize drop behaviour`() {
        // The bug being fixed: normalize keeps the FIRST folded name and
        // drops the rest. Whatever normalize would drop must be refused by
        // nameConflict — the two must never disagree.
        val first = def("Code-Review", id = "a")
        val dup = def("code-review", id = "b")
        val normalized = SubAgentRoster.normalize(listOf(first, dup))
        // normalize always pins the built-in at the front: 1 built-in + 1 kept.
        assertEquals(2, normalized.size)
        assertTrue(normalized.none { it.id == "b" })
        assertTrue(SubAgentRoster.nameConflict(dup.name, listOf(first), excludingId = dup.id))
    }

    // ── UI wiring guards (Compose screen cannot compile on pure JVM) ──────

    @Test
    fun `editor validates duplicates before save`() {
        val src = ProductionSources.read("ui/settings/SubAgentManagementScreen.kt")
        assertTrue(
            "editor must call the shared conflict rule",
            src.contains("SubAgentRoster.nameConflict(name, definitions, excludingId = initial?.id)"),
        )
        assertTrue(src.contains("sub_agent_roster_name_duplicate"))
        // The dialog must actually receive the roster to check against.
        assertTrue(src.contains("definitions: List<SubAgentDefinition>"))
        assertTrue(src.contains("definitions = definitions,"))
    }

    @Test
    fun `model group control always renders and flags dangling ids`() {
        val src = ProductionSources.read("ui/settings/SubAgentManagementScreen.kt")
        assertFalse(
            "hiding the control when modelGroups is empty made dangling ids unfixable",
            src.contains("if (modelGroups.isNotEmpty()) {"),
        )
        assertTrue(src.contains("val groupMissing = modelGroupId != null && selectedGroup == null"))
        assertTrue(src.contains("sub_agent_roster_group_missing"))
        assertTrue(src.contains("isError = groupMissing"))
    }

    @Test
    fun `new strings exist in default and zh resources`() {
        for (res in listOf("values", "values-zh")) {
            val xml = ProductionSources.read("../../../../res/$res/strings.xml")
            assertTrue("$res missing duplicate string", xml.contains("sub_agent_roster_name_duplicate"))
            assertTrue("$res missing group-missing string", xml.contains("sub_agent_roster_group_missing"))
        }
    }
}
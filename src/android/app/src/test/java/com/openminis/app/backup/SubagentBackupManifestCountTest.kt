package com.openminis.app.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/backup-subagents] Custom sub agents are part of a backup, and the
 * backup screen must SAY so.
 *
 * The export/restore pipeline for them already existed (`data/sub_agents.jsonl`,
 * ported from iOS), but the manifest never counted them: a user with eight
 * providers and three customized agents was shown "8 providers" and had no
 * evidence their agents were in the package at all — so people re-entered them
 * by hand after a restore that had actually carried them across.
 *
 * The count is deliberately separate from `entries`, for the same reason
 * thinking rules are: agents ride in the `providers` category (a new category
 * would change the cross-platform category set) but they are not providers,
 * and "11 providers" for 8 providers + 3 agents is the exact class of lie the
 * category-count fix already had to remove once.
 */
class SubagentBackupManifestCountTest {

    private fun stat(subAgents: Int? = null, thinkingRules: Int? = null) =
        BackupManifest.CategoryStat(
            entries = 8,
            bytes = 26_000,
            encrypted = false,
            includesCredentials = true,
            thinkingRules = thinkingRules,
            subAgents = subAgents,
        )

    @Test
    fun `agents are counted separately from providers`() {
        val s = stat(subAgents = 3)
        assertEquals("8 providers, not 11", 8, s.entries)
        assertEquals(3, s.subAgents)
    }

    @Test
    fun `agents and thinking rules coexist without touching entries`() {
        val s = stat(subAgents = 3, thinkingRules = 2)
        assertEquals(8, s.entries)
        assertEquals(3, s.subAgents)
        assertEquals(2, s.thinkingRules)
    }

    /**
     * `takeIf { it > 0 }` at the export site means "no custom agents" is an
     * ABSENT field, so the UI picks the plain "N providers" line instead of
     * "N providers · 0 sub-agents".
     */
    @Test
    fun `no custom agents leaves the field absent rather than zero`() {
        val json = BackupFormat.json.encodeToString(
            BackupManifest.CategoryStat.serializer(),
            stat(),
        )
        assertFalse("absent, not zero: $json", json.contains("sub_agents"))
    }

    @Test
    fun `the agent count serialises under its snake_case wire key`() {
        val json = BackupFormat.json.encodeToString(
            BackupManifest.CategoryStat.serializer(),
            stat(subAgents = 2),
        )
        assertTrue(json.contains("\"sub_agents\":2"))
        assertEquals(
            2,
            BackupFormat.json.decodeFromString(
                BackupManifest.CategoryStat.serializer(), json,
            ).subAgents,
        )
    }

    /**
     * A package written before agents were counted must still decode, and must
     * not gain an invented number — the UI falls back to the generic label
     * when the detail field is null.
     */
    @Test
    fun `an older package without the agent count still decodes`() {
        val decoded = BackupFormat.json.decodeFromString(
            BackupManifest.CategoryStat.serializer(),
            """{"entries":8,"bytes":1000,"encrypted":false,"thinking_rules":1}""",
        )
        assertEquals(8, decoded.entries)
        assertEquals(1, decoded.thinkingRules)
        assertNull("absent means 'not stated', not zero", decoded.subAgents)
    }

    // ── Export set ────────────────────────────────────────────────────────

    /**
     * The built-in is never written: it ships with the app and its name and
     * description are canonical, so an old package's copy must not overwrite a
     * newer build's. Only the user's own agents are counted and exported.
     */
    @Test
    fun `the built-in does not inflate the exported agent count`() {
        val builtIn = com.openminis.app.data.model.SubAgentDefinition.makeBuiltIn()
        val custom = com.openminis.app.data.model.SubAgentDefinition(
            id = "a1", name = "reviewer", description = "d", instructions = "",
            sortOrder = 0, updatedAt = 1_000L,
        )
        val exportable = BackupSubAgentMapping.exportable(listOf(builtIn, custom))
        assertEquals(1, exportable.size)
        assertEquals("a1", exportable.single().id)
    }
}

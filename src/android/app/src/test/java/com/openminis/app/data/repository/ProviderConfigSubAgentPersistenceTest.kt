package com.openminis.app.data.repository

import com.openminis.app.data.db.ProviderConfigMetaEntity
import com.openminis.app.data.db.ProviderConfigMetaKeys
import com.openminis.app.data.db.ProviderConfigSnapshot
import com.openminis.app.data.db.toProviderConfig
import com.openminis.app.data.db.toSnapshot
import com.openminis.app.data.model.ProviderConfig
import com.openminis.app.data.model.SubAgentDefinition
import com.openminis.app.data.model.SubAgentRoster
import com.openminis.app.data.model.ThinkingLevel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [fix/subagent-roster-persistence] The roster lives on [ProviderConfig] but
 * had no column in `provider.db`, so the DB round-trip that EVERY save and
 * every cold start goes through rebuilt the config without it:
 *
 *  - `saveConfig` → `persistToDbAndMirror` → `toProviderConfig` published a
 *    config with an empty roster, so a just-saved sub-agent vanished from
 *    Settings the moment the dialog closed;
 *  - the next config write then serialized that empty roster into the JSON
 *    mirror, making the loss permanent;
 *  - a cold start with DB rows present and a matching sync hash returned the
 *    DB-assembled config and never looked at the mirror at all.
 *
 * These tests pin the mapping contract that closes it: the roster must ride
 * the DB snapshot (as the additive `sub_agents_json` meta row, no Room
 * migration needed) and come back byte-equivalent.
 */
class ProviderConfigSubAgentPersistenceTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private fun roster(): List<SubAgentDefinition> = listOf(
        SubAgentDefinition.makeBuiltIn(sortOrder = 0),
        SubAgentDefinition(
            id = "custom-reviewer",
            name = "Reviewer",
            description = "Read-only code reviewer.",
            instructions = "Read the diff, never patch it.\nSecond line kept verbatim.",
            modelGroupId = "group-1",
            thinkingLevelOverride = ThinkingLevel.HIGH,
            disallowedTools = listOf("shell_execute", "browser_use", "web_search"),
            maxMinutes = 15,
            maxTokens = 120_000L,
            sortOrder = 1,
        ),
    )

    @Test
    fun `snapshot carries the roster and the DB round-trip keeps it`() {
        val config = ProviderConfig(subAgents = roster().toMutableList())

        val snapshot = config.toSnapshot(json)
        val row = snapshot.meta.firstOrNull { it.key == ProviderConfigMetaKeys.SUB_AGENTS_JSON }
        assertNotNull("the roster must be written to provider.db", row)
        assertTrue("the blob must actually contain the agent", row!!.value!!.contains("custom-reviewer"))

        // This is exactly what saveConfig publishes and what a cold start
        // assembles from DB rows.
        val restored = snapshot.toProviderConfig(json)
        assertEquals(
            config.subAgents.map { it.id },
            restored.subAgents.map { it.id },
        )
        val original = config.subAgents[1]
        val back = restored.subAgents[1]
        assertEquals(original.name, back.name)
        assertEquals(original.description, back.description)
        assertEquals(original.instructions, back.instructions)
        assertEquals(original.modelGroupId, back.modelGroupId)
        assertEquals(original.thinkingLevelOverride, back.thinkingLevelOverride)
        assertEquals(original.disallowedTools, back.disallowedTools)
        assertEquals(original.maxMinutes, back.maxMinutes)
        assertEquals(original.maxTokens, back.maxTokens)
        assertEquals(original.sortOrder, back.sortOrder)

        // DB mapping preserves the wire value; the repository's roster boundary normalizes it.
        val normalized = SubAgentRoster.normalize(restored.subAgents)
        assertTrue(normalized.all { it.maxTokens == 0L })
        val savedAgain = ProviderConfig(subAgents = normalized.toMutableList())
            .toSnapshot(json).toProviderConfig(json)
        assertTrue(savedAgain.subAgents.all { it.maxTokens == 0L })
    }

    @Test
    fun `clamp and roster normalization discard every legacy token value only`() {
        for (legacy in listOf(Long.MIN_VALUE, -1L, 0L, 120_000L, Long.MAX_VALUE)) {
            val original = roster()[1].copy(maxTokens = legacy)
            assertEquals(original.copy(maxTokens = 0L), original.clamped())
            assertEquals(legacy, original.maxTokens)
            val normalized = SubAgentRoster.normalize(listOf(
                SubAgentDefinition.makeBuiltIn().copy(maxTokens = legacy), original,
            ))
            assertTrue(normalized.all { it.maxTokens == 0L })
            assertEquals(original.copy(maxTokens = 0L), normalized[1])
        }
    }

    @Test
    fun `an empty roster writes no meta row and decodes back to empty`() {
        val empty = ProviderConfig()

        val snapshot = empty.toSnapshot(json)
        assertNull(
            "no custom agents must not leave a stale row behind",
            snapshot.meta.firstOrNull { it.key == ProviderConfigMetaKeys.SUB_AGENTS_JSON },
        )
        assertTrue(snapshot.toProviderConfig(json).subAgents.isEmpty())
    }

    @Test
    fun `a corrupt roster blob degrades to empty instead of throwing`() {
        // A hand-edited / truncated prefs blob must never take the whole
        // provider load down (which would wipe providers from the UI).
        val snapshot = ProviderConfigSnapshot(
            instances = emptyList(),
            entries = emptyList(),
            groups = emptyList(),
            loopIds = emptyList(),
            meta = listOf(
                ProviderConfigMetaEntity(ProviderConfigMetaKeys.SUB_AGENTS_JSON, "{not json at all"),
            ),
        )
        assertTrue(snapshot.toProviderConfig(json).subAgents.isEmpty())
    }

    @Test
    fun `the meta row replaces rather than accumulates`() {
        // Two saves in a row must not leave the earlier roster behind: the
        // DAO's deleteMetaNotIn keeps only the keys in the current snapshot,
        // and toSnapshot emits exactly one roster row.
        val first = ProviderConfig(subAgents = roster().toMutableList()).toSnapshot(json)
        val second = ProviderConfig(
            subAgents = mutableListOf(
                SubAgentDefinition.makeBuiltIn(),
                SubAgentDefinition(id = "custom-writer", name = "Writer", description = "Writes docs."),
            ),
        ).toSnapshot(json)
        assertEquals(
            1,
            first.meta.count { it.key == ProviderConfigMetaKeys.SUB_AGENTS_JSON },
        )
        assertEquals(
            1,
            second.meta.count { it.key == ProviderConfigMetaKeys.SUB_AGENTS_JSON },
        )
        val restored = second.toProviderConfig(json)
        assertEquals(listOf("builtin.general", "custom-writer"), restored.subAgents.map { it.id })
        assertTrue(restored.subAgents.none { it.name == "Reviewer" })
    }
}
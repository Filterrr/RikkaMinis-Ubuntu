package com.openminis.app.tools

import com.openminis.app.data.model.SubAgentDefinition
import com.openminis.app.data.model.SubAgentLimits
import com.openminis.app.data.model.SubAgentRoster
import com.openminis.app.data.model.SubAgentTemplates
import com.openminis.app.data.model.ThinkingLevel
import org.junit.Assert.*
import org.junit.Test

class SubagentRoleTemplatesTest {
    @Test fun `templates only create independent drafts and leave the roster untouched`() {
        val existing = listOf(SubAgentDefinition.makeBuiltIn())
        val drafts = SubAgentTemplates.Kind.entries.map(SubAgentTemplates::draft)
        assertEquals(1, existing.size)
        assertEquals(5, drafts.size)
        assertEquals(5, drafts.map { it.id }.distinct().size)
        assertTrue(drafts.none { it.isBuiltIn })
        assertTrue(SubAgentTemplates.draft(SubAgentTemplates.Kind.BLANK).name.isEmpty())
        assertNotEquals(drafts.first().id, SubAgentTemplates.draft(SubAgentTemplates.Kind.BLANK).id)
        drafts.drop(1).forEach { assertTrue(SubAgentRoster.isValidName(it.name)); assertTrue(it.description.isNotBlank()) }
    }

    @Test fun `review template enforces a nonempty read only scope including against shell and browser bypasses`() {
        val role = SubAgentTemplates.draft(SubAgentTemplates.Kind.READ_ONLY_REVIEW)
        val effective = SubagentRoleLimits.narrowAllowed(role.allowedTools, null)
        val denied = SubagentRoleLimits.unionDenied(role.disallowedTools, null)
        assertEquals(setOf("file_read", "web_search"), effective)
        assertTrue(SubagentAllowedTools.isAllowed("file_read", effective, denied))
        assertTrue(SubagentAllowedTools.isAllowed("web_search", effective, denied))
        listOf("shell_execute", "browser_use", "file_write", "file_edit", "apply_patch", "todo_write", "mcp__server__mutate", "unknown_future_write").forEach {
            assertFalse("must not execute $it", SubagentAllowedTools.isAllowed(it, effective, denied))
        }
        assertEquals(setOf("file_read"), SubagentRoleLimits.narrowAllowed(role.allowedTools, setOf("file_read", "shell_execute")))
    }

    @Test fun `duplicated built in becomes a valid ordinary editor draft and preserves all limits`() {
        val source = SubAgentDefinition.makeBuiltIn().copy(
            instructions = "Keep this", modelGroupId = "group", thinkingLevelOverride = ThinkingLevel.HIGH,
            allowedTools = listOf("file_read"), disallowedTools = listOf("shell_execute"),
            maxMinutes = 13, maxTokens = 12345,
        )
        val copy = SubAgentTemplates.editorDraft(SubagentRoleTransfer.duplicate(source, listOf(source), 42), listOf(source))
        assertNotEquals(source.id, copy.id)
        assertFalse(copy.isBuiltIn)
        assertEquals(42L, copy.updatedAt)
        assertTrue(SubAgentRoster.isValidName(copy.name))
        assertEquals(source.instructions, copy.instructions)
        assertEquals(source.modelGroupId, copy.modelGroupId)
        assertEquals(source.thinkingLevelOverride, copy.thinkingLevelOverride)
        assertEquals(source.allowedTools, copy.allowedTools)
        assertEquals(source.disallowedTools, copy.disallowedTools)
        assertEquals(source.maxMinutes, copy.maxMinutes)
        assertEquals(source.maxTokens, copy.maxTokens)
    }

    @Test fun `copy names avoid folded collisions and stay within UTF16 bound`() {
        val source = SubAgentDefinition(name = "Résumé", description = "Analyze")
        val existing = listOf(source, source.copy(id = "2", name = "RESUME_COPY"), source.copy(id = "3", name = "résumé_copy_2"))
        val copy = SubAgentTemplates.editorDraft(SubagentRoleTransfer.duplicate(source, existing), existing)
        assertTrue(SubAgentRoster.isValidName(copy.name))
        assertFalse(SubAgentRoster.nameConflict(copy.name, existing, null))
        val long = source.copy(name = "研".repeat(40))
        val longCopy = SubAgentTemplates.editorDraft(SubagentRoleTransfer.duplicate(long, listOf(long)), listOf(long))
        assertTrue(longCopy.name.length <= SubAgentLimits.NAME_MAX_LENGTH)
        assertTrue(SubAgentRoster.isValidName(longCopy.name))
        val supplementary = source.copy(name = String(Character.toChars(0x10400)).repeat(20))
        val unicodeCopy = SubAgentTemplates.editorDraft(SubagentRoleTransfer.duplicate(supplementary, listOf(supplementary)), listOf(supplementary))
        assertTrue(SubAgentRoster.isValidName(unicodeCopy.name))
        assertTrue(unicodeCopy.name.length <= 40)
        assertFalse(unicodeCopy.name.last().isHighSurrogate())
    }

    @Test fun `editor normalization handles invalid starts spaces and existing case folds`() {
        val raw = SubAgentDefinition(name = "9 café copy", description = "Analyze")
        val existing = listOf(raw.copy(id = "other", name = "AGENT_9_CAFE_COPY"))
        val normalized = SubAgentTemplates.editorDraft(raw, existing)
        assertTrue(SubAgentRoster.isValidName(normalized.name))
        assertFalse(SubAgentRoster.nameConflict(normalized.name, existing, null))
    }

    @Test fun `ninth slot can be copied but tenth slot refuses without mutating existing`() {
        val existing = (1..9).map { SubAgentDefinition(name = "Role$it", description = "Analyze") }
        val draft = SubAgentTemplates.editorDraft(SubagentRoleTransfer.duplicate(existing[0], existing), existing)
        assertEquals(9, existing.size)
        val full = existing + draft
        try {
            SubagentRoleTransfer.duplicate(existing[0], full)
            fail("must reject the eleventh role")
        } catch (error: SubagentRoleTransfer.TransferException) {
            assertEquals(SubagentRoleTransfer.Failure.ROSTER_FULL, error.reason)
        }
        assertEquals(10, full.size)
    }
}

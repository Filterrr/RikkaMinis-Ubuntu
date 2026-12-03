package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-role-limits] Narrow-only arithmetic.
 *
 * Every case here is a privilege question: the tests are written so that a
 * change which WIDENS any layer fails, not only one which breaks the happy
 * path.
 */
class SubagentRoleLimitsTest {

    @Test
    fun `all layers unrestricted stays unrestricted`() {
        assertNull(SubagentRoleLimits.narrowAllowed(null, null))
    }

    @Test
    fun `an empty role list means no opinion, not no tools`() {
        assertEquals(setOf("file_read"), SubagentRoleLimits.narrowAllowed(emptyList(), setOf("file_read")))
        assertEquals(setOf("file_read"), SubagentRoleLimits.narrowAllowed(listOf("  "), setOf("file_read")))
    }

    @Test
    fun `role allowlist narrows the skill allowlist`() {
        assertEquals(
            setOf("file_read"),
            SubagentRoleLimits.narrowAllowed(listOf("file_read", "shell_execute"), setOf("file_read", "web_search")),
        )
    }

    @Test
    fun `role allowlist without a skill allowlist becomes the allowlist`() {
        assertEquals(
            setOf("file_read", "shell_execute"),
            SubagentRoleLimits.narrowAllowed(listOf("file_read", "shell_execute"), null),
        )
    }

    @Test
    fun `denials union and role can only add`() {
        assertEquals(
            setOf("shell_execute", "browser_use"),
            SubagentRoleLimits.unionDenied(listOf("shell_execute"), setOf("browser_use")),
        )
        assertEquals(emptySet<String>(), SubagentRoleLimits.unionDenied(null, null))
    }

    @Test
    fun `minutes clamp takes the smaller of the two`() {
        assertEquals(10, SubagentRoleLimits.clampMinutes(10, 30))
        assertEquals(5, SubagentRoleLimits.clampMinutes(10, 5))
    }

    @Test
    fun `a role budget applies when the caller supplied none`() {
        assertEquals(10, SubagentRoleLimits.clampMinutes(10, 0))
    }

    @Test
    fun `no role budget leaves the caller's estimate alone`() {
        assertEquals(30, SubagentRoleLimits.clampMinutes(0, 30))
        assertEquals(0, SubagentRoleLimits.clampMinutes(0, 0))
    }

    @Test
    fun `negative values never become unlimited by accident`() {
        assertEquals(0, SubagentRoleLimits.clampMinutes(-5, 0))
        assertEquals(7, SubagentRoleLimits.clampMinutes(-5, 7))
    }

    @Test
    fun `token clamp mirrors the minutes rule`() {
        assertEquals(1_000L, SubagentRoleLimits.clampTokens(1_000, 50_000))
        assertEquals(500L, SubagentRoleLimits.clampTokens(1_000, 500))
        assertEquals(1_000L, SubagentRoleLimits.clampTokens(1_000, 0))
        assertEquals(50_000L, SubagentRoleLimits.clampTokens(0, 50_000))
    }

    @Test
    fun `describe summarises the effective scope`() {
        val text = SubagentRoleLimits.describe(
            allowedTools = listOf("file_read"),
            disallowedTools = listOf("shell_execute"),
            maxMinutes = 5,
            maxTokens = 200_000,
        )
        assertTrue(text.contains("tools: file_read"))
        assertTrue(text.contains("denied: shell_execute"))
        assertTrue(text.contains("≤ 5 min"))
        assertTrue(text.contains("≤ 200000 tok"))
    }

    @Test
    fun `describe says runtime default when nothing is pinned`() {
        assertTrue(
            SubagentRoleLimits.describe(null, emptyList(), 0, 0L).contains("runtime default"),
        )
    }
}
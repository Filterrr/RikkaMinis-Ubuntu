package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-max-turns-75] Guards for the built-in general turn budget.
 *
 * Three things have to be true for "75 turns" to mean anything at runtime:
 *
 *  1. the PROFILE declares it — a number nothing reads is a wish;
 *  2. the RUNTIME config carries it — the parser clamps to [1, 100] and
 *     falls back to 12, so a profile the runtime mis-reads would silently
 *     change the number;
 *  3. the CLOCK can deliver it — the run stops at whichever limit comes
 *     first, so a 75-turn run under a 900s wall-clock budget is killed at
 *     ~turn 60 and the parent sees a TIMED_OUT verdict that reads like the
 *     model ran out of patience.
 */
class SubagentTurnBudgetWiringTest {

    /** The built-in profile that now carries the retired general turn budget. */
    private val generalProfile = AgentProfiles.GENERAL

    // ── 1. the profile declares it ────────────────────────────────────────

    @Test
    fun `the general profile declares the 75-turn budget`() {
        assertEquals("general profile must default to 75 turns", 75, generalProfile.defaultTurns)
    }

    // ── 2. the runtime config carries it ──────────────────────────────────

    @Test
    fun `the runtime actually resolves 75 turns from the general profile`() {
        val config = AgentProfiles.toConfig(generalProfile)
        assertTrue("general profile must be a sub-agent", config.isSubagent)
        assertEquals("general profile must resolve to 75 turns at runtime", 75, config.maxTurns)
    }

    @Test
    fun `the runtime turn budget agrees with the shipped constant`() {
        // One number, one source. If the constant and the profile disagree,
        // the constant is a lie the clock is calibrated against.
        assertEquals(
            "SHIPPED_SUBAGENT_MAX_TURNS must match the general profile",
            75,
            SubagentSkill.SHIPPED_SUBAGENT_MAX_TURNS,
        )
    }

    // ── 3. the clock can deliver it ───────────────────────────────────────

    @Test
    fun `the default wall-clock budget can deliver the advertised turn budget`() {
        // This is the invariant that was broken: 900s covered ~60 turns, so
        // a 75-turn skill died on the clock at turn 60 and reported
        // TIMED_OUT — indistinguishable, to the parent, from the model
        // giving up.
        val required = SubagentSkill.wallClockSecondsForTurnBudget(
            SubagentSkill.SHIPPED_SUBAGENT_MAX_TURNS,
        )
        assertNotNull(
            "the 75-turn budget must be deliverable within the max timeout",
            required,
        )
        assertTrue(
            "the default wall-clock budget ($required s required, " +
                "${SubagentSkill.DEFAULT_TIMEOUT_SECONDS} s default) must cover the turn budget",
            required!! <= SubagentSkill.DEFAULT_TIMEOUT_SECONDS,
        )
    }

    @Test
    fun `a turn budget beyond the wall-clock ceiling is reported as unreachable`() {
        // The failure mode has to be LOUD. If the ceiling cannot deliver the
        // turns, the function returns null instead of a number that silently
        // promises something impossible.
        assertEquals(
            "a zero turn budget needs no time",
            0,
            SubagentSkill.wallClockSecondsForTurnBudget(0),
        )
        // assertEquals(null, x) would bind to the assertEquals(String, Object)
        // overload and read the null as the MESSAGE — assert it explicitly.
        val unreachable = SubagentSkill.wallClockSecondsForTurnBudget(
            (SubagentSkill.MAX_TIMEOUT_SECONDS / SubagentSkill.SECONDS_PER_TURN_ESTIMATE) + 10,
        )
        assertTrue(
            "a turn budget above the ceiling must be unreachable, not clamped (got $unreachable)",
            unreachable == null,
        )
    }

    // ── the spawn site actually applies it ───────────────────────────────

    @Test
    fun `the spawn site derives the wall-clock budget from the turn budget`() {
        // The pure function is worth nothing if nobody calls it. The call
        // must be at the SPAWN SITE, where the skill's config is known and
        // the timeout is chosen.
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(
            "the spawn site must resolve ONE budget (parent minutes → turns + clock)",
            runner.contains("SubagentSkill.resolveRunBudget("),
        )
        assertTrue(
            "the parent's max_minutes answer must be what feeds that resolution",
            runner.contains("parentMinutes = requestedMinutes,"),
        )
        assertTrue(
            "the role cap must be applied to the parent's estimate, not replace it",
            runner.contains("SubagentRoleLimits.clampMinutes("),
        )
        assertTrue(
            "the resolved turn budget must replace the skill's fallback max_turns",
            runner.contains("val budgetConfig = config.copy(maxTurns = runBudget.maxTurns)"),
        )
        assertTrue(
            "the resolved wall clock must actually feed the run's timeout",
            runner.contains("val timeoutSeconds = runBudget.timeoutSeconds"),
        )
    }

    // ── 4. profile version is bumped when behavior changes ────────────────

    @Test
    fun `the general profile carries a version for audit snapshots`() {
        assertTrue(
            "general profile version must be bumped above the pre-migration v1",
            generalProfile.version > 1,
        )
    }
}

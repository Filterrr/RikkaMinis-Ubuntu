package com.openminis.app.tools

import com.openminis.app.ProductionSources
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-max-turns-75] Guards for the shipped sub-agent turn budget.
 *
 * Three separate things have to be true for "max_turns: 75" to mean
 * anything at runtime, and each one has its own way of silently failing:
 *
 *  1. the SHIPPED asset declares it — a number in a file nothing reads is
 *     a wish;
 *  2. the RUNTIME parses it — the parser clamps to [1, 100] and falls back
 *     to 12, so a frontmatter the parser mis-reads turns 75 into something
 *     else with no error;
 *  3. the CLOCK can deliver it — the run stops at whichever limit comes
 *     first, so a 75-turn skill under a 900s wall-clock budget is killed
 *     at ~turn 60 and the parent sees a TIMED_OUT verdict that reads like
 *     the model ran out of patience.
 *
 * The fourth guard is about DELIVERY: bundled skills are version-gated
 * (`SkillRepository.installBundledSkill` skips an installed skill whose
 * version is same-or-newer), so changing `max_turns` without bumping
 * `version` leaves every already-installed app on the OLD number forever —
 * the change is in the APK and never reaches the device.
 */
class SubagentTurnBudgetWiringTest {

    /** The built-in profile that now carries the retired general turn budget. */
    private val generalProfile = AgentProfiles.GENERAL

    /** Semantic-ish compare: 1.10.0 > 1.9.0 (a lexical compare gets this wrong). */
    private fun compareVersions(a: String, b: String): Int {
        fun parts(raw: String) = raw.trim().removePrefix("v").split('.')
            .map { it.trim().toIntOrNull() ?: 0 }
        val ap = parts(a)
        val bp = parts(b)
        for (i in 0 until maxOf(ap.size, bp.size)) {
            val av = ap.getOrElse(i) { 0 }
            val bv = bp.getOrElse(i) { 0 }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }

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
        // One number, one source. If the constant and the assets disagree,
        // the constant is a lie the clock is calibrated against.
        assertEquals(
            "SHIPPED_SUBAGENT_MAX_TURNS must match what the skills declare",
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

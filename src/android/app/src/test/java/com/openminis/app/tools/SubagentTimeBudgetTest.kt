package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-time-only-budget] Time is the only budget a sub-agent run
 * obeys. These guards pin the three things that makes true:
 *
 *  1. the model loop stops on the clock, with only a runaway turn fuse;
 *  2. the parent can ADD time to a live run (`extend_subagent`), bounded per
 *     call and in total, and the sub-agent can never call it itself;
 *  3. the last-stretch report-only turn is triggered by the clock, not by a
 *     turn count.
 */
class SubagentTimeBudgetTest {

    // ── the clock: bounded extension ───────────────────────────────────────

    @Test
    fun `extendWithinCap adds minutes until the total cap is reached`() {
        val clock = SubagentBudgetClock.startRun(600, nowNanos = 0L)
        assertEquals(600_000L, clock.remainingMillis())

        val first = clock.extendWithinCap(300_000L, maxTotalMillis = 600_000L)
        assertEquals(300_000L, first)
        assertEquals(900_000L, clock.remainingMillis())
        assertEquals(300_000L, clock.extendedMillis())

        val second = clock.extendWithinCap(300_000L, maxTotalMillis = 600_000L)
        assertEquals(300_000L, second)
        assertEquals(1_200_000L, clock.remainingMillis())

        // Cap reached: nothing more is granted.
        val third = clock.extendWithinCap(300_000L, maxTotalMillis = 600_000L)
        assertEquals(0L, third)
        assertEquals(1_200_000L, clock.remainingMillis())
    }

    @Test
    fun `extendWithinCap grants only the remaining room when the request overruns the cap`() {
        val clock = SubagentBudgetClock.startRun(300, nowNanos = 0L)
        clock.extendWithinCap(240_000L, maxTotalMillis = 300_000L)
        val granted = clock.extendWithinCap(240_000L, maxTotalMillis = 300_000L)
        assertEquals("only 60 s of room was left", 60_000L, granted)
        assertEquals(300_000L, clock.extendedMillis())
    }

    @Test
    fun `non-positive extension is a no-op and never moves the deadline`() {
        val clock = SubagentBudgetClock.startRun(300, nowNanos = 0L)
        assertEquals(0L, clock.extendWithinCap(0L, 600_000L))
        assertEquals(0L, clock.extendWithinCap(-5_000L, 600_000L))
        assertEquals(300_000L, clock.remainingMillis())
    }

    // ── the parent tool: wiring ────────────────────────────────────────────

    @Test
    fun `extend_subagent is parent-only - forbidden for sub-agents and mapped to SPAWN_AGENT`() {
        val skill = ProductionSources.read("tools/SubagentSkill.kt")
        assertTrue(
            "FORBIDDEN_TOOLS must include the extend tool",
            skill.contains("SubagentOrchestrationTools.EXTEND_NAME"),
        )
        val caps = ProductionSources.read("tools/AgentCapabilities.kt")
        val line = Regex("\"extend_subagent\"\\s*->\\s*AgentCapability\\.([A-Z_]+)").find(caps)
        assertNotNull("extend_subagent needs a capability mapping", line)
        assertEquals("SPAWN_AGENT", line!!.groupValues[1])
    }

    @Test
    fun `the parent extension is bounded per call and in total`() {
        assertEquals(30, SubagentSkill.PARENT_EXTEND_MAX_MINUTES_PER_CALL)
        assertEquals(120, SubagentSkill.PARENT_EXTEND_MAX_TOTAL_MINUTES)
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(
            "the parent entry must enforce the per-call clamp",
            runner.contains("SubagentSkill.PARENT_EXTEND_MAX_MINUTES_PER_CALL"),
        )
        assertTrue(
            "the parent entry must enforce the total cap",
            runner.contains("SubagentSkill.PARENT_EXTEND_MAX_TOTAL_MINUTES"),
        )
        assertTrue(
            "the extension must record who added the time",
            runner.contains("[parent agent extended the run budget by"),
        )
    }

    // ── the loop: time only, with a fuse ───────────────────────────────────

    @Test
    fun `the loop runs against the runaway fuse, never against the turn estimate`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertFalse(
            "the loop must not stop at the telemetry turn estimate",
            runner.contains("while (turns < config.maxTurns)"),
        )
        assertTrue(runner.contains("while (turns < SubagentSkill.HARD_TURN_FUSE)"))
        assertTrue(
            "the fuse must sit above what the clock can deliver at the fastest pace",
            SubagentSkill.HARD_TURN_FUSE >=
                SubagentSkill.MAX_TIMEOUT_SECONDS / SubagentSkill.MIN_SECONDS_PER_TURN,
        )
    }

    @Test
    fun `the final stretch is time-triggered and honours reportLastTurn`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("isFinalStretch("))
        assertFalse(runner.contains("config.reportLastTurn && turns >= config.maxTurns"))
        assertTrue(
            "the report-only final turn must still be opt-outable",
            runner.contains("config.reportLastTurn &&"),
        )
    }

    @Test
    fun `a spent clock still ends the run as TIMED_OUT`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("if (timeExhausted) {"))
        assertTrue(runner.contains("SubagentRunRegistry.RunStatus.TIMED_OUT"))
        assertTrue(runner.contains("SubagentRunAssessment.Outcome.TIMED_OUT"))
    }

    @Test
    fun `scheduled agents never see the extend tool`() {
        val scheduled = ProductionSources.read("scheduled/ScheduledAgentRunner.kt")
        assertTrue(
            "a scheduled run must not expose extend_subagent",
            scheduled.contains("SubagentOrchestrationTools.EXTEND_NAME"),
        )
    }
}

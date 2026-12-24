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
        assertTrue(runner.contains("while (turns < SubagentSkill.turnFuseForTimeoutSeconds("))
        assertTrue(
            "the fuse must sit above what the clock can deliver at the fastest pace",
            SubagentSkill.HARD_TURN_FUSE >=
                SubagentSkill.MAX_TIMEOUT_SECONDS / SubagentSkill.MIN_SECONDS_PER_TURN,
        )
    }

    @Test
    fun `the final stretch is time-triggered and honours reportLastTurn`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("SubagentSkill.isFinalStretch("))
        assertFalse(runner.contains("config.reportLastTurn && turns >= config.maxTurns"))
        assertTrue(
            "the report-only final turn must still be opt-outable",
            runner.contains("config.reportLastTurn &&"),
        )
    }

    // ── the final stretch: boundaries ─────────────────────────────────────

    @Test
    fun `a one-minute budget is not final-stretch from its first turn`() {
        // Regression: the window was "last 60 s OR last 10 %", so a 60 s
        // budget was 100 % "final" on turn 1 — every tool except
        // file_write/file_edit was refused and the run could do nothing.
        assertFalse(SubagentSkill.isFinalStretch(60, 60))
        assertFalse(SubagentSkill.isFinalStretch(60, 120))
        assertFalse(SubagentSkill.isFinalStretch(300, 300))
    }

    @Test
    fun `the final stretch is the last tenth, floored at 60 s but capped at a quarter`() {
        // Long run: last 10 % (180 s of 1800 s) — the 60 s floor is smaller.
        assertFalse(SubagentSkill.isFinalStretch(181, 1800))
        assertTrue(SubagentSkill.isFinalStretch(180, 1800))
        // Mid run: the 60 s floor keeps the report window usable.
        assertFalse(SubagentSkill.isFinalStretch(61, 600))
        assertTrue(SubagentSkill.isFinalStretch(60, 600))
        // Short run: the floor is capped at a quarter of the budget.
        assertFalse(SubagentSkill.isFinalStretch(16, 60))
        assertTrue(SubagentSkill.isFinalStretch(15, 60))
    }

    @Test
    fun `a spent clock is always final stretch and an unknown clock is not`() {
        assertTrue(SubagentSkill.isFinalStretch(0, 600))
        assertTrue(SubagentSkill.isFinalStretch(-5, 600))
        assertFalse(SubagentSkill.isFinalStretch(300, 0))
    }

    @Test
    fun `the notes and the final turn measure against the extended total`() {
        // After extend_subagent the run has more time than it was spawned
        // with; measuring percentages against the ORIGINAL budget would put
        // the run in "90 % — write the report NOW" the moment it was extended.
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("val effectiveTimeoutSeconds = timeoutSeconds +"))
        assertTrue(runner.contains("totalSeconds = effectiveTimeoutSeconds"))
        assertTrue(runner.contains("totalSeconds = effectiveTimeoutSeconds,"))
        assertTrue(runner.contains("TIMED OUT after \${effectiveTimeoutSeconds}s"))
        assertTrue(runner.contains("exceeded the \$effectiveTimeoutSeconds-second run budget"))
    }

    @Test
    fun `the fuse covers the largest possible wall clock including extension`() {
        val maxSeconds = SubagentSkill.MAX_TIMEOUT_SECONDS +
            SubagentSkill.PARENT_EXTEND_MAX_TOTAL_MINUTES * 60
        assertTrue(
            "the fuse must sit above what the largest budget can deliver at the fastest pace",
            SubagentSkill.turnFuseForTimeoutSeconds(maxSeconds) >
                maxSeconds / SubagentSkill.MIN_SECONDS_PER_TURN,
        )
    }

    @Test
    fun `the fuse scales with the run's actual clock so UI extensions cannot outrun it`() {
        // The UI extend button has no total cap: after several clicks the run
        // has more clock than a FIXED fuse would cover at the fastest pace.
        val extended = SubagentSkill.MAX_TIMEOUT_SECONDS + 5 * 60 * 60
        assertTrue(
            "the fuse must grow with the clock",
            SubagentSkill.turnFuseForTimeoutSeconds(extended) >
                SubagentSkill.turnFuseForTimeoutSeconds(SubagentSkill.MAX_TIMEOUT_SECONDS),
        )
        assertTrue(
            "the fuse must still sit above the fastest pace for that clock",
            SubagentSkill.turnFuseForTimeoutSeconds(extended) >
                extended / SubagentSkill.MIN_SECONDS_PER_TURN,
        )
        // The floor keeps short budgets from a trip-happy fuse.
        assertEquals(SubagentSkill.HARD_TURN_FUSE, SubagentSkill.turnFuseForTimeoutSeconds(60))
    }

    @Test
    fun `the loop condition reads the extended clock, not the spawn budget`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("turnFuseForTimeoutSeconds("))
        assertTrue(runner.contains("runClocks[run.id]?.extendedMillis()"))
    }

    @Test
    fun `a queued run is told the truth when the parent tries to extend it`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("is still QUEUED"))
        assertTrue(runner.contains("its clock starts when it begins executing"))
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

    // ── extension lands on the display row too ────────────────────────────

    @Test
    fun `addTimeoutSeconds grows the row's clock and ignores runs without one`() {
        val registry = SubagentRunRegistry()
        val run = registry.register(
            blockId = "b1", skillId = "s", skillName = "s", query = "q", title = "t",
            maxTurns = 40, timeoutSeconds = 600,
        )
        registry.addTimeoutSeconds(run.id, 300)
        assertEquals(900, registry.runs.value.first { it.id == run.id }.timeoutSeconds)

        // A run with no clock (0) must not be turned into a tiny budget.
        val noClock = registry.register(
            blockId = "b2", skillId = "s", skillName = "s", query = "q2", title = "t2",
            maxTurns = 40, timeoutSeconds = 0,
        )
        registry.addTimeoutSeconds(noClock.id, 300)
        assertEquals(0, registry.runs.value.first { it.id == noClock.id }.timeoutSeconds)

        // Non-positive input is a no-op.
        registry.addTimeoutSeconds(run.id, 0)
        registry.addTimeoutSeconds(run.id, -5)
        assertEquals(900, registry.runs.value.first { it.id == run.id }.timeoutSeconds)
    }

    @Test
    fun `remainingMillisAt reads the real clock while remainingMillis stays test-driven`() {
        val now = System.nanoTime()
        val clock = SubagentBudgetClock.startRun(600, nowNanos = now)
        // remainingMillis() reads the frozen nowNanos — full budget.
        assertEquals(600_000L, clock.remainingMillis())
        // remainingMillisAt() accepts an explicit timestamp: 5 minutes later.
        assertEquals(300_000L, clock.remainingMillisAt(now + 300L * 1_000_000_000L))
        // Never negative.
        assertEquals(0L, clock.remainingMillisAt(now + 999L * 1_000_000_000L))
    }

    @Test
    fun `production extension notices read the real clock, not the frozen one`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("clock.remainingMillisAt()"))
        assertFalse(
            "the extension path must not read the frozen test clock",
            runner.contains("clock.remainingMillis() / 60_000L"),
        )
    }
}

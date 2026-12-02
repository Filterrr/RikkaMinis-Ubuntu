package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [fix/subagent-queue-budget] The run budget must not be consumed by the
 * time a spawn waits for a concurrency slot.
 */
class SubagentBudgetClockTest {

    @Test
    fun `the run clock starts full`() {
        val clock = SubagentBudgetClock.startRun(900, nowNanos = 0L)
        assertEquals(900_000L, clock.remainingMillis())
        assertFalse(clock.isExhausted())
    }

    @Test
    fun `a fresh run has its whole budget even after a long queue wait`() {        // The parent spent 10 minutes waiting for a slot. The run starts
        // AFTER that, so it must still have its full 15 minutes.
        val queueWaitNanos = 600L * 1_000_000_000L
        val clock = SubagentBudgetClock.startRun(900, nowNanos = queueWaitNanos)
        assertEquals(900_000L, clock.remainingMillis())
        assertFalse(
            "the queue wait must not eat the run budget",
            clock.isExhausted(),
        )
    }

    @Test
    fun `the budget drains as the run proceeds`() {
        val clock = SubagentBudgetClock.startRun(900, nowNanos = 0L)
        clock.check(nowNanos = 300L * 1_000_000_000L)
        assertEquals(600_000L, clock.remainingMillis())
    }

    @Test
    fun `the budget is exhausted exactly at the deadline`() {
        val clock = SubagentBudgetClock.startRun(900, nowNanos = 0L)
        assertEquals(
            SubagentBudgetClock.Verdict.OK,
            clock.check(nowNanos = 899L * 1_000_000_000L),
        )
        assertEquals(
            SubagentBudgetClock.Verdict.RUN_BUDGET_EXHAUSTED,
            clock.check(nowNanos = 900L * 1_000_000_000L),
        )
        assertTrue(clock.isExhausted())
    }

    @Test
    fun `remaining never goes negative`() {
        val clock = SubagentBudgetClock.startRun(900, nowNanos = 0L)
        clock.check(nowNanos = 5_000L * 1_000_000_000L)
        assertEquals(0L, clock.remainingMillis())
    }

    @Test
    fun `user extend adds wall-clock budget to a live run`() {
        val clock = SubagentBudgetClock.startRun(300, nowNanos = 0L)
        clock.check(nowNanos = 200L * 1_000_000_000L) // 100s left
        clock.extend(300_000L) // +5 min
        assertEquals(400_000L, clock.remainingMillis())
        assertEquals(
            SubagentBudgetClock.Verdict.OK,
            clock.check(nowNanos = 350L * 1_000_000_000L),
        )
    }

    @Test
    fun `extend is a no-op for non-positive input`() {
        val clock = SubagentBudgetClock.startRun(300, nowNanos = 0L)
        clock.extend(0L)
        clock.extend(-5_000L)
        assertEquals(300_000L, clock.remainingMillis())
    }

    @Test
    fun `extend while paused survives the pause shift`() {
        val clock = SubagentBudgetClock.startRun(300, nowNanos = 0L)
        clock.pause(nowNanos = 100L * 1_000_000_000L)
        clock.extend(60_000L) // +1 min while the user answers a question
        clock.resume(nowNanos = 400L * 1_000_000_000L)
        // 300s − 100s already spent (=200s) + 60s added = 260s.
        assertEquals(260_000L, clock.remainingMillis())
    }

    @Test
    fun `user extend is not reachable from the model tool catalogue`() {
        // The UI action is the ONLY caller: a sub-agent must not enlarge its
        // own budget. Pin that the runner's extend entry is not dispatched
        // from executeSubagentTool / executeOrchestrationTool.
        val src = com.openminis.app.ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(src.contains("fun extendRunBudget("))
        assertTrue(
            "extendRunBudget must not be wired to a tool name",
            !src.contains("\"extend_run\" ->") && !src.contains("EXTEND_RUN"),
        )
    }

    @Test
    fun `the old behaviour would have starved a queued run`() {
        // Reproduces the OLD semantics: one absolute deadline computed at
        // spawn time, consumed by both the queue wait and the run.
        val spawnAt = 0L
        val timeoutNanos = 900L * 1_000_000_000L
        val oldDeadline = spawnAt + timeoutNanos
        val queueWaitNanos = 600L * 1_000_000_000L
        val runStartsAt = spawnAt + queueWaitNanos

        val oldRemainingMs = ((oldDeadline - runStartsAt) / 1_000_000L).coerceAtLeast(0L)
        assertEquals(
            "the old single-deadline semantics leave only 5 minutes",
            300_000L,
            oldRemainingMs,
        )

        val newClock = SubagentBudgetClock.startRun(900, nowNanos = runStartsAt)
        assertEquals(
            "the new semantics give the run its full budget",
            900_000L,
            newClock.remainingMillis(),
        )
    }
}

package com.openminis.app.tools

import org.junit.Assert.*
import org.junit.Test

class SubagentHumanWaitBudgetTest {
    @Test fun `human wait preserves execution headroom and pause is idempotent`() {
        val clock = SubagentBudgetClock.startRun(120, 0L)
        clock.check(20_000_000_000L)
        assertEquals(100_000L, clock.remainingMillis())
        clock.pause(20_000_000_000L)
        clock.pause(30_000_000_000L)
        clock.check(200_000_000_000L)
        assertEquals(100_000L, clock.remainingMillis())
        clock.resume(200_000_000_000L)
        clock.resume(200_000_000_000L)
        assertEquals(300_000_000_000L, clock.runDeadlineNanos)
        assertEquals(SubagentBudgetClock.Verdict.OK, clock.check(220_000_000_000L))
        assertEquals(80_000L, clock.remainingMillis())
        assertEquals(SubagentBudgetClock.Verdict.RUN_BUDGET_EXHAUSTED, clock.check(300_000_000_000L))
    }
}

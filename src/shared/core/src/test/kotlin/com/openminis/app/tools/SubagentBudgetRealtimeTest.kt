package com.openminis.app.tools

import kotlin.test.*

class SubagentBudgetRealtimeTest {
    @Test fun productionReadUsesActualClockWithoutCheck() {
        val before = System.nanoTime()
        val clock = SubagentBudgetClock.startRun(60, before - 5_000_000_000L)
        val remaining = clock.remainingMillisAt()
        assertTrue(remaining in 0L..55_000L)
        assertTrue(remaining >= 50_000L, "No five-second stall expected in a clock read")
        assertEquals(60_000L, clock.remainingMillis(), "Legacy test read is deliberately frozen")
        assertEquals(54_000L, clock.remainingMillisAt(before + 1_000_000_000L))
    }

    @Test fun totalExtensionCapCountsAllExtensionsAndRejectsNonPositive() {
        val clock = SubagentBudgetClock.startRun(10, 0L)
        clock.extend(2_000L)
        assertEquals(3_000L, clock.extendWithinCap(3_000L, 6_000L))
        assertEquals(1_000L, clock.extendWithinCap(3_000L, 6_000L))
        assertEquals(0L, clock.extendWithinCap(1L, 6_000L))
        assertEquals(0L, clock.extendWithinCap(-1L, 10_000L))
        assertEquals(0L, clock.extendWithinCap(0L, 10_000L))
        assertEquals(0L, clock.extendWithinCap(1L, -1L))
        assertEquals(6_000L, clock.extendedMillis())
        assertEquals(16_000L, clock.remainingMillisAt(0L))
    }

    @Test fun extensionWhilePausedKeepsCapAndRemainingBudget() {
        val clock = SubagentBudgetClock.startRun(10, 0L)
        clock.pause(2_000_000_000L)
        assertEquals(2_000L, clock.extendWithinCap(5_000L, 2_000L))
        assertEquals(10_000L, clock.remainingMillisAt(100_000_000_000L))
        clock.resume(100_000_000_000L)
        assertEquals(9_000L, clock.remainingMillisAt(101_000_000_000L))
    }

    @Test fun nonPositiveStartHasNoBudgetAndSmallRoleBudgetWins() {
        for (seconds in listOf(-5, 0)) {
            val clock = SubagentBudgetClock.startRun(seconds, 12L)
            assertEquals(0L, clock.remainingMillis())
            assertEquals(SubagentBudgetClock.Verdict.RUN_BUDGET_EXHAUSTED, clock.check(12L))
        }
        val minutes = SubagentRoleLimits.clampMinutes(1, 30)
        val clock = SubagentBudgetClock.startRun(minutes * 60, 0L)
        assertEquals(60_000L, clock.remainingMillis())
        assertEquals(1, SubagentRoleLimits.clampMinutes(30, 1))
        assertEquals(emptySet(), SubagentRoleLimits.narrowAllowed(listOf("read"), emptyList()))
    }
}

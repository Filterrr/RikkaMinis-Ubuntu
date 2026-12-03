package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [fix/subagent-queue-budget] The run's wall-clock budget must start when
 * the RUN starts, not when the spawn was requested — otherwise the time
 * spent queueing for a concurrency slot eats the task's own budget.
 *
 * The pure clock is only worth anything if the CALL SITES use it, so these
 * guards pin the call sites.
 */
class SubagentBudgetClockWiringTest {

    private val runnerSource: String by lazy {
        ProductionSources.read("tools/SubagentRunner.kt")
    }

    @Test
    fun `the run budget is started from the run clock, not from the spawn deadline`() {
        // Both the detached path and the inline path must start the clock
        // where the run actually begins.
        val starts = runnerSource.windowed("SubagentBudgetClock.startRun(timeoutSeconds)".length)
            .count { it == "SubagentBudgetClock.startRun(timeoutSeconds)" }
        assertTrue(
            "both spawn paths must start the run clock: found $starts",
            starts >= 2,
        )
    }

    @Test
    fun `the spawn-time deadline is not passed to executeLoop`() {
        // The old bug: the spawn-time absolute deadline was handed straight
        // to executeLoop, so the queue wait was charged to the run.
        //
        // The guard has to distinguish the two uses of the same identifier:
        // `scheduler.run(..., deadlineNanos = deadlineNanos, ...)` is
        // CORRECT (that is the queue bound), while
        // `executeLoop(..., deadlineNanos = deadlineNanos, ...)` is the bug.
        // So the assertion is scoped to the executeLoop call sites — and it
        // checks ALL of them, because a single missed call site is exactly
        // how the bug survived the first fix.
        // Each site is matched by its OWN argument list: from `executeLoop(`
        // to the first line that is only whitespace plus a closing paren. A
        // plain `split` + take(N) drifted the moment unrelated code was added
        // inside a branch: the window then swallowed the NEXT call's queue
        // deadline and reported a bug that was not there.
        // `(?s)` instead of RegexOption.DOTALL: the harness compiles this
        // file against a stub stdlib where the enum has no reliable name,
        // and an inline flag is the same regex with no import.
        val callSites: List<String> = Regex("(?s)executeLoop\\((.*?)\\n\\s*\\)\\s*\\n")
            .findAll(runnerSource)
            .map { it.groupValues[1] }
            .toList()
        assertTrue(
            "expected at least two executeLoop call sites, found ${callSites.size}",
            callSites.size >= 2,
        )
        for ((i, site) in callSites.withIndex()) {
            assertFalse(
                "executeLoop call site #$i must not receive the spawn-time deadline:\n$site",
                site.contains("deadlineNanos = deadlineNanos,"),
            )
        }
        assertTrue(
            "executeLoop must receive a clock started at run start",
            runnerSource.contains(
                "deadlineNanos = SubagentBudgetClock.startRun(timeoutSeconds).runDeadlineNanos,",
            ),
        )
    }

    @Test
    fun `the spawn-time deadline survives only as the queue bound`() {
        // The queue deadline is still needed — a spawn must not wait forever
        // for a slot — but it is a QUEUE budget, not the run's budget.
        assertTrue(
            "the scheduler must still get a queue bound",
            runnerSource.contains("scheduler.run(skill.id, config.maxParallel, deadlineNanos)"),
        )
    }
}

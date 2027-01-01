package com.openminis.app.tools

/**
 * [fix/subagent-queue-budget] Separates the two budgets a spawn has:
 * the time it may WAIT for a concurrency slot, and the time it may RUN once
 * it has one.
 *
 * The bug: the run's deadline was computed at SPAWN time and handed to the
 * scheduler, which used it for BOTH the queue wait and the run. So a task
 * that sat in the queue for ten minutes started with only five minutes of
 * its fifteen-minute budget left — and the parent, which had already spent
 * its own wall-clock waiting, saw the child die of "timeout" after doing
 * almost nothing.
 *
 * The wait is a property of the QUEUE (how busy the app is); the run budget
 * is a property of the TASK (how much work it needs). Charging the queue's
 * delay to the task made the second number depend on the first, and the
 * failure looked like "the sub-agent is too slow" when the truth was "the
 * sub-agent never started".
 *
 * The clock is started when the run actually BEGINS. The queue wait gets its
 * own, separate deadline.
 */
class SubagentBudgetClock private constructor(
    /** The wall-clock deadline for the run, in [System.nanoTime] units. */
    runDeadlineNanos: Long,
    /** The moment the run started. */
    val startedAtNanos: Long,
) {
    @Volatile private var deadline = runDeadlineNanos
    @Volatile private var pausedAt: Long? = null
    @Volatile private var extendedMillis: Long = 0L
    val runDeadlineNanos: Long get() = deadline

    /** Total time added via [extend] since the run started (ms). */
    fun extendedMillis(): Long = extendedMillis

    /** Human waits do not spend execution budget. Nesting is deliberately idempotent. */
    @Synchronized fun pause(nowNanos: Long = System.nanoTime()) {
        if (pausedAt == null) pausedAt = nowNanos
        this.nowNanos = nowNanos
    }
    @Synchronized fun resume(nowNanos: Long = System.nanoTime()) {
        pausedAt?.let { deadline += (nowNanos - it).coerceAtLeast(0L) }
        pausedAt = null
        this.nowNanos = nowNanos
    }

    /**
     * [batch3-user-controls] Add wall-clock budget to a LIVE run — the
     * explicit user "extend" action on the detail page.
     *
     * Deliberately NOT reachable from the model's tools: a sub-agent must
     * not silently enlarge its own budget. The caller records an audit
     * notice so the transcript shows who added the time and when.
     */
    @Synchronized fun extend(millis: Long) {
        // [batch3-user-controls] `deadline` is in System.nanoTime units;
        // the public API takes MILLISECONDS so callers cannot forget the
        // ×1_000_000 and silently add 0.3 ms instead of 5 minutes.
        if (millis > 0L) {
            deadline += millis * 1_000_000L
            extendedMillis += millis
        }
    }

    /**
     * [feat/subagent-time-only-budget] Extend with a TOTAL cap: adds at most
     * what remains of [maxTotalMillis] across all extensions of this run.
     * Returns the milliseconds actually added (0 when the cap is reached).
     */
    @Synchronized fun extendWithinCap(millis: Long, maxTotalMillis: Long): Long {
        if (millis <= 0L) return 0L
        val room = (maxTotalMillis - extendedMillis).coerceAtLeast(0L)
        val granted = minOf(millis, room)
        if (granted <= 0L) return 0L
        deadline += granted * 1_000_000L
        extendedMillis += granted
        return granted
    }

    /** The outcome of asking the clock whether a run may still proceed. */
    enum class Verdict {
        /** Plenty of budget left — keep going. */
        OK,

        /** The run budget is exhausted. */
        RUN_BUDGET_EXHAUSTED,
    }


    private var nowNanos: Long = startedAtNanos

    /**
     * Milliseconds left in the run budget at the last [check] (never
     * negative). Test-facing: it reads the frozen [nowNanos] so a test can
     * drive the clock with explicit timestamps.
     */
    fun remainingMillis(): Long = remainingMillisAt(nowNanos)

    /**
     * Milliseconds left at [nowNanos] (default: the real clock).
     *
     * Production readers must use THIS, not [remainingMillis]: the runner
     * never calls [check] on the run clock, so [nowNanos] is frozen at
     * start/pause/resume and [remainingMillis] would report the FULL budget
     * (plus extensions) no matter how long the run has been going.
     */
    fun remainingMillisAt(nowNanos: Long = System.nanoTime()): Long {
        val left = deadline - (pausedAt ?: nowNanos)
        return if (left <= 0L) 0L else left / 1_000_000L
    }

    /** True when the run budget is exhausted. */
    fun isExhausted(): Boolean = remainingMillis() <= 0L

    /**
     * Advance the clock to [nowNanos] and report whether the run may
     * continue.
     */
    fun check(nowNanos: Long = System.nanoTime()): Verdict {
        this.nowNanos = nowNanos
        return if (isExhausted()) Verdict.RUN_BUDGET_EXHAUSTED else Verdict.OK
    }

    companion object {
        /**
         * Start a run clock. [timeoutSeconds] is the wall-clock budget for
         * the run itself; the time spent waiting for a slot is NOT counted.
         */
        fun startRun(timeoutSeconds: Int, nowNanos: Long = System.nanoTime()): SubagentBudgetClock =
            SubagentBudgetClock(
                runDeadlineNanos = nowNanos + timeoutSeconds.coerceAtLeast(0) * 1_000_000_000L,
                startedAtNanos = nowNanos,
            )
    }
}

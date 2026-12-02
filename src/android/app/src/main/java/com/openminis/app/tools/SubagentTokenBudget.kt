package com.openminis.app.tools

/**
 * [batch3-token-budget] A per-RUN token cap that actually stops the run.
 *
 * Before this, the only token dimension in the subsystem was DISPLAY:
 * `SubagentCostLedger` reported what the provider said, and the parent
 * budget's token pool was disabled (`maxEstimatedTokens = null`). Nothing
 * stopped a delegated run that kept burning tokens — the wall clock and the
 * turn cap were the only brakes.
 *
 * Scope and honesty rules:
 *  - the cap counts INPUT + OUTPUT as reported by the provider. Providers
 *    that report nothing leave the total at 0, so the cap cannot fire — the
 *    run's own notices never claim a budget it could not measure;
 *  - 80% produces ONE wrap-up notice (the model is told to finish and
 *    deliver, not to start new work);
 *  - 100% stops the run at the next TURN BOUNDARY, never mid-stream: the
 *    partial report stays coherent and is journaled like any other stop;
 *  - the cap is set at spawn (`max_tokens`), never by the model at runtime.
 *
 * Pure and thread-confined (the run loop is single-threaded); the `warned`
 * latch is why [check] is not idempotent and must be called once per turn.
 */
class SubagentTokenBudget(val maxTokens: Long) {

    enum class Action { NONE, WARN, EXHAUSTED }

    private var warned = false

    val isEnabled: Boolean get() = maxTokens > 0L

    /** Fraction of the cap already spent, 0..1 (0 when disabled). */
    fun usedFraction(total: Long): Double =
        if (!isEnabled) 0.0 else (total.coerceAtLeast(0L).toDouble() / maxTokens).coerceIn(0.0, 1.0)

    /**
     * Classify the CURRENT total. WARN fires at most once; EXHAUSTED keeps
     * firing until the caller stops (the caller checks at turn boundaries).
     */
    fun check(total: Long): Action {
        if (!isEnabled) return Action.NONE
        val used = total.coerceAtLeast(0L)
        if (used >= maxTokens) return Action.EXHAUSTED
        if (!warned && used * 100L >= maxTokens * 80L) {
            warned = true
            return Action.WARN
        }
        return Action.NONE
    }
}

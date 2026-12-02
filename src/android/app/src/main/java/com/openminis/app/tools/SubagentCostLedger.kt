package com.openminis.app.tools

/**
 * [feat/subagent-roster-routing] P1-3 — the CHAT-LEVEL ledger of what
 * delegation costs the user.
 *
 * The problem this closes: a parent agent could spawn five full-budget
 * sub-agents and have NO idea what it had spent. The parent's own
 * `AgentExecutionBudget` does not see it — the token dimension is disabled
 * today (`maxEstimatedTokens = null`), and that budget's rule 7 forbids
 * fabricating a token count when the provider cannot supply one. So the
 * parent's view of its own cost was simply incomplete, silently.
 *
 * The rule this class follows, and why: do NOT fake a token count. What we
 * CAN state honestly is a CONFIGURATION-BASED ESTIMATE — a delegated run's
 * display number is `min(maxTurns, 60) × the run model's effective max
 * output tokens` (see `SubagentSkill.worstCaseTokensForBudget`). That is a
 * real fact about the runtime's design, not a provider measurement, and it
 * is labelled as an ESTIMATE ("~N tok output est."): a run CAN exceed it —
 * the hard turn ceiling is 240, and the settled spend includes input
 * tokens — so the old "≤N tok" bound wording was false and was replaced.
 *
 * Two numbers are tracked:
 *  - [worstCaseTokens]: the display estimate — what the delegation is
 *    expected to cost, capped for believability.
 *  - [reportedTokens]: what the provider actually reported (0 when it
 *    reported nothing, which stays visibly distinct from "unknown" in the
 *    ledger's own [hasReportedUsage] flag).
 *
 * The distinction matters when the user asks "why did that cost so much?".
 * Without it, the app would have to present an estimate as if it were a
 * measurement.
 */
class SubagentCostLedger {

    /** One delegated run's contribution to the chat's delegation cost. */
    data class Entry(
        val runId: String,
        val skillName: String,
        /** The run's display estimate — min(maxTurns,60) × per-turn max output. */
        val worstCaseTokens: Long,
        /** What the provider reported for this run (0 = none reported). */
        val reportedTokens: Long,
        /** Whether the provider reported anything at all. */
        val hasReportedUsage: Boolean,
    )

    private val entries = LinkedHashMap<String, Entry>()

    /**
     * Register a run's display estimate. Called once, at spawn time, with
     * the number the run's own configuration implies.
     */
    @Synchronized
    fun reserve(runId: String, skillName: String, worstCaseTokens: Long) {
        entries[runId] = Entry(
            runId = runId,
            skillName = skillName,
            worstCaseTokens = worstCaseTokens.coerceAtLeast(0L),
            reportedTokens = 0L,
            hasReportedUsage = false,
        )
    }

    /**
     * Book a run's ACTUAL spend. A provider that reports nothing leaves
     * [hasReportedUsage] false — "unknown" must never read as "free".
     */
    @Synchronized
    fun settle(runId: String, reportedTokens: Long, hasReportedUsage: Boolean) {
        val existing = entries[runId] ?: return
        entries[runId] = existing.copy(
            reportedTokens = reportedTokens.coerceAtLeast(0L),
            hasReportedUsage = hasReportedUsage,
        )
    }

    /** Forget a run (cancelled before it started, or swept). */
    @Synchronized
    fun forget(runId: String) {
        entries.remove(runId)
    }

    @Synchronized
    fun all(): List<Entry> = entries.values.toList()

    /** The chat's total delegation display estimate. */
    @Synchronized
    fun totalWorstCaseTokens(): Long = entries.values.sumOf { it.worstCaseTokens }

    /** The chat's total REPORTED spend. */
    @Synchronized
    fun totalReportedTokens(): Long = entries.values.sumOf { it.reportedTokens }

    /**
     * Whether ANY run reported usage. False means the whole chat's
     * delegation cost is UNKNOWN — a state the UI must render as unknown,
     * not as zero.
     */
    @Synchronized
    fun hasAnyReportedUsage(): Boolean = entries.values.any { it.hasReportedUsage }

    /**
     * The chat's token spend as a display string, or null when nothing is
     * known at all.
     *
     * [batch2-cost-caliber] The known part is NOT the whole story when
     * some runs never reported usage: the old label silently summed the
     * reporting runs and hid the silent ones. Now:
     *  - every run reported → "X tok" (the measured total);
     *  - some runs silent   → "X tok reported (+K run(s) usage unknown)",
     *    where X is the sum over ALL entries (silent runs contribute 0,
     *    never fabricated) and K is the count of silent runs;
     *  - no run reported    → null (render the estimate instead).
     */
    @Synchronized
    fun summary(): String? {
        if (entries.isEmpty()) return null
        if (!hasAnyReportedUsage()) return null
        val unknownRuns = entries.values.count { !it.hasReportedUsage }
        if (unknownRuns == 0) return "${totalReportedTokens()} tok"
        return "${totalReportedTokens()} tok reported (+$unknownRuns run(s) usage unknown)"
    }

    /**
     * The chat's delegation ESTIMATE as a display string — always
     * available once a run was spawned, because it is a fact about the
     * configuration rather than a measurement.
     *
     * [batch2-cost-caliber] Wording is "~N tok output est.", NOT "≤N tok":
     * N covers only min(maxTurns,60) turns of OUTPUT tokens, while a run
     * may take up to 240 turns and the settled spend includes input
     * tokens — so "≤" was a false bound. "~…est." states the caliber
     * honestly.
     */
    @Synchronized
    fun worstCaseSummary(): String? {
        if (entries.isEmpty()) return null
        return "~${totalWorstCaseTokens()} tok output est."
    }
}

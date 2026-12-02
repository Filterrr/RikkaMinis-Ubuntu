package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-roster-routing] P1-3 / P2-11 — the chat-level ledger of
 * delegation spend.
 *
 * The contract this pins is mostly about HONESTY:
 *  - the display number is an ESTIMATE ("~N tok output est."), never a
 *    "≤N tok" bound — a run can exceed it (240-turn hard ceiling, input
 *    tokens included in the settled spend), and a false bound is worse
 *    than no bound ([batch2-cost-caliber]);
 *  - "the provider reported nothing" is NOT "zero tokens";
 *  - a reported total replaces the estimate, it does not add to it;
 *  - when only SOME runs reported usage, the label says what is known
 *    AND how much is unknown — a partial sum must not read as the total.
 */
class SubagentCostLedgerTest {

    @Test
    fun `an empty ledger has no label`() {
        val ledger = SubagentCostLedger()
        assertNull(ledger.summary())
        assertNull(ledger.worstCaseSummary())
    }

    @Test
    fun `a reserved run contributes its estimate`() {
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "general-agent", 1000)
        assertEquals(1000L, ledger.totalWorstCaseTokens())
        assertEquals("~1000 tok output est.", ledger.worstCaseSummary())
    }

    @Test
    fun `the estimate wording never claims a bound`() {
        // [batch2-cost-caliber] The old "≤N tok" was a false bound: N
        // covers only min(maxTurns,60) turns of OUTPUT tokens while a run
        // may take 240 turns and the settled spend includes input tokens.
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "general-agent", 1000)
        val label = ledger.worstCaseSummary()!!
        assertFalse("no '≤' bound claim", label.contains("≤"))
        assertTrue("labelled as an estimate", label.contains("est."))
        assertTrue("labelled as output-only", label.contains("output"))
    }

    @Test
    fun `a run with no reported usage stays unknown - never zero`() {
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "general-agent", 1000)
        ledger.settle("r1", reportedTokens = 0, hasReportedUsage = false)
        assertFalse("the provider reported nothing, so the total is unknown", ledger.hasAnyReportedUsage())
        assertNull("an unknown total must not render as a number", ledger.summary())
        // The estimate is still available — it is a fact about the config.
        assertEquals("~1000 tok output est.", ledger.worstCaseSummary())
    }

    @Test
    fun `a reported total replaces the estimate in the label`() {
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "general-agent", 1000)
        ledger.settle("r1", reportedTokens = 250, hasReportedUsage = true)
        assertTrue(ledger.hasAnyReportedUsage())
        assertEquals("250 tok", ledger.summary())
    }

    @Test
    fun `all runs reported - the label is the plain measured total`() {
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "a", 1000)
        ledger.reserve("r2", "b", 2000)
        ledger.settle("r1", reportedTokens = 250, hasReportedUsage = true)
        ledger.settle("r2", reportedTokens = 150, hasReportedUsage = true)
        assertEquals("400 tok", ledger.summary())
    }

    @Test
    fun `one reporting run flags the silent runs - never a bare total`() {
        // [batch2-cost-caliber] The old label returned the known partial
        // sum ("250 tok") while r2's usage was unknown — reading as the
        // chat's whole delegation cost. The label must now name the gap.
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "a", 1000)
        ledger.reserve("r2", "b", 2000)
        ledger.settle("r1", reportedTokens = 250, hasReportedUsage = true)
        ledger.settle("r2", reportedTokens = 0, hasReportedUsage = false)
        assertEquals(
            "250 tok reported (+1 run(s) usage unknown)",
            ledger.summary(),
        )
        assertEquals("~3000 tok output est.", ledger.worstCaseSummary())
    }

    @Test
    fun `multiple silent runs are counted in the flag`() {
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "a", 1000)
        ledger.reserve("r2", "b", 2000)
        ledger.reserve("r3", "c", 500)
        ledger.settle("r1", reportedTokens = 100, hasReportedUsage = true)
        ledger.settle("r2", reportedTokens = 0, hasReportedUsage = false)
        ledger.settle("r3", reportedTokens = 0, hasReportedUsage = false)
        assertEquals(
            "100 tok reported (+2 run(s) usage unknown)",
            ledger.summary(),
        )
    }

    @Test
    fun `a settled-but-silent run still counts as unknown`() {
        // settle(hasReportedUsage = false) with a nonzero number must not
        // leak into the known sum: the flag counts runs, the sum trusts
        // only what was reported.
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "a", 1000)
        ledger.reserve("r2", "b", 1000)
        ledger.settle("r1", reportedTokens = 300, hasReportedUsage = true)
        ledger.settle("r2", reportedTokens = 0, hasReportedUsage = false)
        assertEquals("300 tok reported (+1 run(s) usage unknown)", ledger.summary())
    }

    @Test
    fun `the estimate sums across runs`() {
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "a", 1000)
        ledger.reserve("r2", "b", 2000)
        ledger.reserve("r3", "c", 500)
        assertEquals(3500L, ledger.totalWorstCaseTokens())
    }

    @Test
    fun `a forgotten run leaves the ledger`() {
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "a", 1000)
        ledger.forget("r1")
        assertEquals(0L, ledger.totalWorstCaseTokens())
        assertNull(ledger.worstCaseSummary())
    }

    @Test
    fun `forgetting the last silent run clears the unknown flag`() {
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "a", 1000)
        ledger.reserve("r2", "b", 1000)
        ledger.settle("r1", reportedTokens = 250, hasReportedUsage = true)
        ledger.settle("r2", reportedTokens = 0, hasReportedUsage = false)
        assertEquals("250 tok reported (+1 run(s) usage unknown)", ledger.summary())
        ledger.forget("r2")
        assertEquals("250 tok", ledger.summary())
    }

    @Test
    fun `a negative estimate is clamped to zero`() {
        val ledger = SubagentCostLedger()
        ledger.reserve("r1", "a", -5)
        assertEquals(0L, ledger.totalWorstCaseTokens())
    }

    @Test
    fun `settling an unknown run is ignored`() {
        val ledger = SubagentCostLedger()
        ledger.settle("never-reserved", reportedTokens = 999, hasReportedUsage = true)
        assertEquals(0L, ledger.totalReportedTokens())
    }
}

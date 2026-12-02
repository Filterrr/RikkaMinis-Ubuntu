package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch2] Wiring guards for the seams plain-JVM tests cannot execute:
 *
 * 1. PERMANENT-ERROR-NO-RETRY — SubagentRunner.kt imports android.*, so
 *    its run-level retry branch cannot run here. The stream retry already
 *    judged transience (NetworkError / TransientError / 5xx / worker-died-
 *    zero-chunk), but the run-level retry branch that fires once the
 *    per-turn retries are exhausted used to ignore that verdict — so a
 *    permanent error (auth failure, invalid params, 4xx) was retried once
 *    anyway, burning budget on the identical failure, and the notice lied
 *    about the cause ("transient failure"). The run-level condition must
 *    carry the SAME isTransient gate.
 *
 * 2. COST-CALIBER — the ledger's display strings are pure JVM and covered
 *    by SubagentCostLedgerTest, but the wording is a USER-FACING contract;
 *    pin the source text too, so a regression to the false "≤N tok" bound
 *    fails even if someone bypasses the ledger class.
 *
 * Source-level pins, same technique as SubagentBatch1WiringTest.
 */
class SubagentBatch2WiringTest {

    private val runner: String by lazy { ProductionSources.read("tools/SubagentRunner.kt") }
    private val ledger: String by lazy { ProductionSources.read("tools/SubagentCostLedger.kt") }

    @Test
    fun `the stream retry judges transience by error kind, not text`() {
        // The premise of the run-level gate below: isTransient is derived
        // from structured error kinds in the same catch block.
        assertTrue(
            "isTransient must cover NetworkError",
            runner.contains("actual is com.openminis.app.data.model.LLMError.NetworkError"),
        )
        assertTrue(
            "isTransient must cover TransientError",
            runner.contains("actual is com.openminis.app.data.model.LLMError.TransientError"),
        )
        assertTrue(
            "isTransient must cover 5xx via structured status",
            runner.contains("is5xx"),
        )
        assertTrue(
            "isTransient must cover a worker death before the first chunk",
            runner.contains("workerDiedZeroChunk"),
        )
    }

    @Test
    fun `the run-level retry is gated on isTransient`() {
        assertTrue(
            "the run-level retry condition must start with the isTransient gate — " +
                "a permanent error (auth/invalid params) must go straight to the " +
                "failure path, not burn one more attempt",
            runner.contains(
                "if (isTransient &&\n" +
                    "                            runLevelRetries < MAX_RUN_LEVEL_RETRIES &&",
            ),
        )
        assertFalse(
            "the ungated run-level retry condition must be gone",
            runner.contains("if (runLevelRetries < MAX_RUN_LEVEL_RETRIES &&"),
        )
        // The "transient failure" notice lives INSIDE the gated branch; the
        // gate above is what keeps it truthful.
        assertTrue(
            "the run-level notice must still label itself transient",
            runner.contains("[transient failure — run-level retry "),
        )
    }

    @Test
    fun `the ledger estimate never claims a bound`() {
        assertTrue(
            "worstCaseSummary must use the estimate wording",
            ledger.contains("\"~\${totalWorstCaseTokens()} tok output est.\""),
        )
        assertFalse(
            "the false '≤N tok' bound wording must be gone from the ledger source",
            ledger.contains("≤\${totalWorstCaseTokens()}"),
        )
    }

    @Test
    fun `the ledger summary flags runs with unknown usage`() {
        assertTrue(
            "a partial report must name the silent runs",
            ledger.contains("tok reported (+\$unknownRuns run(s) usage unknown)"),
        )
        assertTrue(
            "an all-reported ledger stays a plain total",
            ledger.contains("if (unknownRuns == 0) return \"\${totalReportedTokens()} tok\""),
        )
    }
}

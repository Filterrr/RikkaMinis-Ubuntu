package com.openminis.app.tools

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [fix/subagent-verdict-consistency-v3] The scheduler's TWO-LEVEL acquire
 * (skill permit, then global permit) must share ONE wait budget — the old
 * code gave each level the FULL waitBudgetMs, so a spawn could wait 2x
 * what the caller was promised.
 *
 * ## Rewritten twice, and why
 *
 * v1 drove the interleaving with `launch(Dispatchers.Default)` + blind
 * sleeps. On a loaded CI runner the launches had not even STARTED when
 * the sleeps expired: the target acquired instantly ("must give up"
 * failed, run 46781507602), or M never started within the handshake
 * window (TimeoutCancellationException, run 46785545063).
 *
 * v2 (this) removes dispatcher timing from the SETUP entirely:
 * `CoroutineStart.UNDISPATCHED` runs each launch synchronously on the
 * test thread until its first real suspension, so by the time `launch`
 * returns, M provably holds both permits and W provably sits in the
 * global semaphore's FIFO queue. No sleeps, no handshakes, no starvation
 * window. The only wall-clock assertion left is the one under test:
 * the target's total wait must stay under the shared budget.
 *
 * The interleaving is unchanged:
 *   M holds global + skillM. W (own skill free) parks on global.
 *   Target wants skillM: waits ~700ms for M's skill release, then parks
 *   on global behind W. Global never frees again, so the target must
 *   give up at ~1000ms TOTAL — not 700ms + a fresh 1000ms.
 */
class SubagentSchedulerBudgetTotalTest {

    @Test
    fun `two level acquire does not exceed the total wait budget`() = runBlocking {
        val scheduler = SubagentScheduler(globalLimit = 1)
        val budgetMs = 2_000L
        val skillReleaseAtMs = 700L

        // UNDISPATCHED: runs synchronously until the block's first
        // suspension (the delay), so M holds global AND skillM permits
        // before this statement returns. No dispatcher race possible.
        val m = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.run("skillM", 1) {
                delay(skillReleaseAtMs)
            }
        }

        // Same trick: skillW is free, global is held by M, so W runs
        // synchronously into the global acquire and parks there.
        val w = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                scheduler.run("skillW", 1, maxQueueWaitMs = 60_000L) {
                    delay(60_000L)
                }
            } catch (_: SubagentScheduler.QueueTimeoutException) {
                // cancelled below
            }
        }

        val start = System.nanoTime()
        var gaveUp = false
        try {
            scheduler.run("skillM", 1, maxQueueWaitMs = budgetMs) {
                // must not be reached — global stays busy behind W
            }
        } catch (_: SubagentScheduler.QueueTimeoutException) {
            gaveUp = true
        }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L

        assertTrue("the target must give up, not hang", gaveUp)

        assertEquals(
            "a failed acquire must not leak the skill permit",
            1,
            scheduler.availableSkillPermits("skillM"),
        )

        // Shared budget: ~2000ms total. Split budgets: ~700 + 2000 =
        // 2700ms. Threshold between them, with CI-jitter headroom on
        // both sides (the lower bound proves it really waited for the
        // skill release instead of failing instantly).
        assertTrue(
            "two-level acquire must respect the TOTAL budget, took ${elapsedMs}ms " +
                "(budget=${budgetMs}ms)",
            elapsedMs < budgetMs + 500L,
        )
        assertTrue(
            "the target must have waited for the skill release first, took ${elapsedMs}ms",
            elapsedMs >= skillReleaseAtMs - 100L,
        )

        w.cancelAndJoin()
        m.cancelAndJoin()
    }
}

package com.openminis.app.tools

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SubagentSchedulerDynamicTest {
    private fun CoroutineScope.hold(s: SubagentScheduler, id: String, limit: Int) =
        launch(start = CoroutineStart.UNDISPATCHED) { s.run(id, limit) { awaitCancellation() } }

    @Test fun `cancel while waiting global refunds skill in both queue modes`() = runBlocking {
        withTimeout(5000) {
            for (bounded in listOf(false, true)) {
                val s = SubagentScheduler(1)
                val blocker = hold(s, "blocker", 1)
                val waiter = launch(start = CoroutineStart.UNDISPATCHED) {
                    s.run("target", 1, maxQueueWaitMs = if (bounded) 60000 else 0) { error("must not run") }
                }
                assertEquals(0, s.availableSkillPermits("target"))
                waiter.cancelAndJoin()
                assertEquals(1, s.availableSkillPermits("target"))
                blocker.cancelAndJoin()
                assertEquals("ok", s.run("target", 1, maxQueueWaitMs = 500) { "ok" })
                assertEquals(1, s.availableGlobalPermits())
            }
        }
    }

    @Test fun `lowering running limit does not strand capacity`() = runBlocking {
        withTimeout(5000) {
            val s = SubagentScheduler(3)
            val first = hold(s, "x", 3)
            val second = hold(s, "x", 3)
            val nextStarted = CompletableDeferred<Unit>()
            val next = launch(start = CoroutineStart.UNDISPATCHED) {
                s.run("x", 1) { nextStarted.complete(Unit); awaitCancellation() }
            }
            first.cancelAndJoin()
            assertFalse(nextStarted.isCompleted)
            second.cancelAndJoin()
            nextStarted.await()
            next.cancelAndJoin()
            assertEquals(1, s.availableSkillPermits("x"))
            assertEquals(3, s.availableGlobalPermits())
        }
    }

    @Test fun `raising limit preserves existing FIFO and repeated resizes lose nothing`() = runBlocking {
        withTimeout(5000) {
            val s = SubagentScheduler(3)
            val first = hold(s, "x", 1)
            val order = mutableListOf<Int>()
            val gates = List(2) { CompletableDeferred<Unit>() }
            val queue = (0..1).map { n -> launch(start = CoroutineStart.UNDISPATCHED) {
                s.run("x", 1) { order.add(n); gates[n].await() }
            } }
            val trigger = hold(s, "x", 2)
            while (order.isEmpty()) yield()
            assertEquals(listOf(0), order)
            first.cancelAndJoin()
            while (order.size < 2) yield()
            assertEquals(listOf(0, 1), order)
            gates.forEach { it.complete(Unit) }; queue.forEach { it.join() }; trigger.cancelAndJoin()
            for (limit in listOf(1, 3, 2, 1, 3)) {
                val h = hold(s, "x", limit); h.cancelAndJoin()
                assertEquals(limit, s.availableSkillPermits("x"))
            }
            assertEquals(3, s.availableGlobalPermits())
        }
    }
}

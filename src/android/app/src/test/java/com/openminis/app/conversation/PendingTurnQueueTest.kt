package com.openminis.app.conversation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingTurnQueueTest {
    private val queue = PendingTurnQueue<String> { it }

    private suspend fun drain() = queue.consume({ it }, { it.joinToString() }, { _, _ -> })

    // With JVM assertions enabled, coroutine stack-trace recovery can copy an
    // exception across withContext. The original must still be its cause.
    private fun assertPropagated(expected: Throwable, actual: Throwable?) {
        assertEquals(expected.javaClass, actual?.javaClass)
        assertEquals(expected.message, actual?.message)
        if (actual !== expected) assertSame(expected, actual?.cause)
    }

    @Test(timeout = 5000)
    fun emptyAndMissingAreNoOps() = runBlocking {
        assertNull(drain())
        assertFalse(queue.withdraw("missing"))
        queue.enqueue("a")
        queue.awaitIdle()
        assertEquals(listOf("a"), queue.pending.value)
        assertTrue(queue.withdraw("a"))
        assertFalse(queue.withdraw("a"))
    }

    @Test(timeout = 5000)
    fun withdrawalRepreparesOnlyOriginalSurvivorsInOrder() = runBlocking {
        listOf("a", "b", "c").forEach(queue::enqueue)
        val gate = CompletableDeferred<Unit>()
        val snapshots = mutableListOf<List<String>>()
        val result = async(start = UNDISPATCHED) {
            queue.consume(
                prepare = { snapshots.add(it); gate.await(); it },
                persist = { it.joinToString() },
                publish = { batch, saved ->
                    assertEquals(listOf("a", "c"), batch)
                    assertEquals("a, c", saved)
                    assertEquals(listOf("d", "b"), queue.pending.value)
                },
            )
        }
        queue.enqueue("d")
        assertTrue(queue.withdraw("b"))
        queue.enqueue("b")
        gate.complete(Unit)
        assertEquals("a, c", result.await())
        assertEquals(listOf(listOf("a", "b", "c"), listOf("a", "c")), snapshots)
        assertEquals("d, b", drain())
    }

    @Test(timeout = 5000)
    fun withdrawingLastEntryInvalidatesEvenIdenticalReplacement() = runBlocking {
        queue.enqueue("a")
        val gate = CompletableDeferred<Unit>()
        val result = async(start = UNDISPATCHED) {
            queue.consume<Unit, String>({ gate.await() }, { error("stale write") }, { _, _ -> })
        }
        assertTrue(queue.withdraw("a"))
        queue.enqueue("a")
        gate.complete(Unit)
        assertNull(result.await())
        assertEquals("a", drain())
    }

    @Test(timeout = 5000)
    fun secondConsumerWaitsAndOnlyGetsNewArrivals() = runBlocking {
        queue.enqueue("a")
        val preparation = CompletableDeferred<Unit>()
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        suspend fun consume() = queue.consume(
            prepare = { items ->
                val item = items.single()
                events.add("prepare $item")
                preparation.await()
                item
            },
            persist = { writing.complete(Unit); release.await(); it },
            publish = { _, saved -> events.add("publish $saved") },
        )
        val first = async(start = UNDISPATCHED) { consume() }
        queue.enqueue("b")
        val second = async(start = UNDISPATCHED) { consume() }
        assertEquals(listOf("prepare a"), events)
        preparation.complete(Unit)
        writing.await()
        assertFalse(queue.withdraw("a"))
        assertTrue(queue.withdraw("b"))
        queue.enqueue("c")
        assertEquals(listOf("a", "c"), queue.pending.value)
        release.complete(Unit)
        assertEquals("a", first.await())
        assertEquals("c", second.await())
        assertEquals(listOf("prepare a", "publish a", "prepare c", "publish c"), events)
        assertNull(drain())
    }

    @Test(timeout = 5000)
    fun preparationAndWriteFailuresReleaseQueueForRetry() = runBlocking {
        queue.enqueue("a")
        val failure = IllegalStateException("failed")
        for (failEarly in listOf(true, false)) {
            val result = runCatching {
                queue.consume<List<String>, String>(
                    prepare = { if (failEarly) throw failure else it },
                    persist = { throw failure },
                    publish = { _, _ -> error("unexpected publish") },
                )
            }
            assertPropagated(failure, result.exceptionOrNull())
            assertEquals(listOf("a"), queue.pending.value)
            queue.awaitIdle()
        }
        assertTrue(queue.withdraw("a"))
        queue.enqueue("b")
        assertEquals("b", drain())
    }

    @Test(timeout = 5000)
    fun cancellationBeforeCommitPreservesPendingEvenIfPrepareReturnsNormally() = runBlocking {
        queue.enqueue("a")
        val gate = CompletableDeferred<Unit>()
        val preparing = launch(start = UNDISPATCHED) {
            queue.consume({ gate.await() }, { error("unexpected write") }, { _, _ -> })
        }
        val waiting = launch(start = UNDISPATCHED) { drain() }
        waiting.cancelAndJoin()
        preparing.cancelAndJoin()
        val cancelled = launch(start = UNDISPATCHED) {
            queue.consume({ currentCoroutineContext().cancel() }, { error("unexpected write") }, { _, _ -> })
        }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertEquals("a", drain())
    }

    @Test(timeout = 5000)
    fun cancellationDuringWriteStillAcknowledgesAndPublishesOnce() = runBlocking {
        queue.enqueue("a")
        val gate = CompletableDeferred<Unit>()
        val published = mutableListOf<String>()
        val writer = launch(start = UNDISPATCHED) {
            queue.consume(
                prepare = { it.single() },
                persist = { gate.await(); currentCoroutineContext().ensureActive(); it },
                publish = { _, saved -> published.add(saved) },
            )
        }
        writer.cancel()
        assertFalse(queue.withdraw("a"))
        gate.complete(Unit)
        writer.join()
        assertTrue(writer.isCancelled)
        assertEquals(listOf("a"), published)
        assertNull(drain())
    }

    @Test(timeout = 5000)
    fun publishFailureDoesNotReplaySavedItems() = runBlocking {
        queue.enqueue("a")
        val failure = IllegalStateException("publish failed")
        val result = runCatching {
            queue.consume({ it }, { queue.enqueue("b"); it }, { _, _ -> throw failure })
        }
        assertPropagated(failure, result.exceptionOrNull())
        assertEquals("b", drain())
        assertNull(drain())
    }

    @Test(timeout = 5000)
    fun clearInvalidatesPreparationAndOldWaiters() = runBlocking {
        queue.enqueue("a")
        val gate = CompletableDeferred<Unit>()
        val active = async(start = UNDISPATCHED) {
            queue.consume<Unit, String>({ gate.await() }, { error("stale write") }, { _, _ -> })
        }
        val waiting = async(start = UNDISPATCHED) { drain() }
        queue.clear()
        assertTrue(queue.pending.value.isEmpty())
        queue.enqueue("new")
        gate.complete(Unit)
        assertNull(active.await())
        assertNull(waiting.await())
        assertEquals("new", drain())
    }

    @Test(timeout = 5000)
    fun clearDuringWriteSuppressesPublicationButIdleWaitsForCompletion() = runBlocking {
        queue.enqueue("a")
        val gate = CompletableDeferred<Unit>()
        var saved = false
        val active = async(start = UNDISPATCHED) {
            queue.consume(
                prepare = { it.single() },
                persist = { gate.await(); saved = true; it },
                publish = { _, _ -> error("stale publish") },
            )
        }
        queue.clear()
        assertTrue(queue.pending.value.isEmpty())
        queue.enqueue("a")
        assertTrue(queue.withdraw("a"))
        queue.enqueue("a")
        val idle = async(start = UNDISPATCHED) { queue.awaitIdle(); saved }
        assertFalse(idle.isCompleted)
        gate.complete(Unit)
        assertTrue(idle.await())
        assertNull(active.await())
        assertEquals("a", drain())
    }
}

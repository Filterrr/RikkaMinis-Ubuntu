package com.openminis.app.ui.chat

import java.util.ArrayDeque
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test

/** Real production effect queue; not ChatScreen/ViewModel or Android runtime coverage. */
class ComposerInputEffectsTest {
    private class Queue : CoroutineDispatcher() {
        private val work = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { work.add(block) }
        fun drain() {
            var count = 0
            while (work.isNotEmpty()) { check(++count < 1000); work.removeFirst().run() }
        }
    }
    private class Fixture {
        val queue = Queue()
        val scope = CoroutineScope(SupervisorJob() + queue)
        var owner = ""
        val applied = mutableListOf<Pair<String, Int>>()
        val quiet = mutableListOf<Continuation<Unit>>()
        val effects = ComposerInputEffects(scope, { owner }, { text, caret -> applied += text to caret },
            // Deliberately non-cancellable: exercise a cancelled callback that still resumes.
            awaitQuiet = { suspendCoroutine { quiet += it } })
        fun edit(text: String, caret: Int = text.length, debounce: Boolean = true) {
            owner = text
            effects.submit(text, caret, debounce)
            queue.drain()
        }
        fun resume(index: Int = quiet.lastIndex) { quiet[index].resume(Unit); queue.drain() }
        fun close() { scope.cancel(); quiet.forEach { /* callbacks need not be resumed twice */ } }
    }

    @Test fun burstNeverDelaysAuthoritativeTextAndOnlyEffectsWait() {
        val f = Fixture(); try {
            f.edit("long pasted sentence")
            assertEquals("long pasted sentence", f.owner)
            assertTrue(f.applied.isEmpty())
            f.resume(); assertEquals(listOf("long pasted sentence" to 20), f.applied)
        } finally { f.close() }
    }
    @Test fun ordinaryEditCancelsOldBurstEvenIfOldContinuationResumes() {
        val f = Fixture(); try {
            f.edit("this is the old delayed long burst")
            f.edit("new", debounce = false)
            f.resume(0)
            assertEquals("new", f.owner)
            assertEquals(listOf("new" to 3), f.applied)
        } finally { f.close() }
    }
    @Test fun externalClearCannotBeResurrectedByDelayedEffects() {
        val f = Fixture(); try {
            f.edit("pending long draft")
            f.effects.cancel(); f.owner = ""
            f.resume()
            assertEquals("", f.owner); assertTrue(f.applied.isEmpty())
        } finally { f.close() }
    }
    @Test fun externalRewriteCannotBeOverwrittenOrPersistTheOldBody() {
        val f = Fixture(); try {
            f.edit("pending long draft")
            f.effects.cancel(); f.owner = "replacement from slash or memory menu"
            f.resume()
            assertEquals("replacement from slash or memory menu", f.owner)
            assertTrue(f.applied.isEmpty())
        } finally { f.close() }
    }
    @Test fun abaSameBodyStillRejectsOldTaskByIdentity() {
        val f = Fixture(); try {
            f.edit("original body"); f.edit("different body"); f.edit("original body", caret = 4)
            f.resume(0); f.resume(1)
            assertTrue(f.applied.isEmpty())
            f.resume(2); assertEquals(listOf("original body" to 4), f.applied)
        } finally { f.close() }
    }
    @Test fun repeatedBurstsCollapseToLatestEffect() {
        val f = Fixture(); try {
            for (i in 1..30) f.edit("synthetic growing burst $i")
            for (i in 0..28) f.resume(i)
            assertTrue(f.applied.isEmpty()); f.resume(29)
            assertEquals(listOf("synthetic growing burst 30" to 26), f.applied)
        } finally { f.close() }
    }
    @Test fun flushRunsLatestOnceAndOldTimerCannotRepeatIt() {
        val f = Fixture(); try {
            f.edit("latest draft", caret = 2)
            f.effects.flush(); f.effects.flush(); f.resume()
            assertEquals(listOf("latest draft" to 2), f.applied)
        } finally { f.close() }
    }
    @Test fun caretChangeDoesNotResetDeadlineOrPersistEarly() {
        val f = Fixture(); try {
            f.edit("latest draft")
            assertTrue(f.effects.updateCaret(f.owner, 4))
            assertEquals(1, f.quiet.size); assertTrue(f.applied.isEmpty())
            f.resume(); assertEquals(listOf("latest draft" to 4), f.applied)
            assertFalse(f.effects.updateCaret(f.owner, 0))
        } finally { f.close() }
    }
    @Test fun caretIsClampedToItsExactText() {
        val f = Fixture(); try {
            f.edit("body", caret = 100); f.resume()
            f.edit("next", caret = -5); f.resume()
            assertEquals(listOf("body" to 4, "next" to 0), f.applied)
        } finally { f.close() }
    }
    @Test fun missingExternalCancelStillCannotPersistMismatchedOwner() {
        val f = Fixture(); try {
            f.edit("old body"); f.owner = "new owner"
            f.resume(); assertTrue(f.applied.isEmpty())
        } finally { f.close() }
    }
    @Test fun cancellationAndFlushWithoutPendingAreNoOps() {
        val f = Fixture(); try {
            f.effects.cancel(); f.effects.flush()
            assertFalse(f.effects.updateCaret("", 0)); assertTrue(f.applied.isEmpty())
        } finally { f.close() }
    }
}

package com.openminis.app.tools

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Two-level FIFO admission. Stable skill limiters keep real holders across resize. */
class SubagentScheduler(private val globalLimit: Int = SubagentSkill.MAX_PARALLEL_CAP) {
    init { require(globalLimit >= 1) }
    private val global = Semaphore(globalLimit)
    private val perSkill = ConcurrentHashMap<String, SkillLimiter>()
    private val activeGlobal = AtomicInteger(0)

    suspend fun <T> run(
        skillId: String,
        skillLimit: Int,
        deadlineNanos: Long = 0L,
        maxQueueWaitMs: Long = 0L,
        block: suspend () -> T,
    ): T {
        val remaining = if (deadlineNanos > 0L) {
            ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
        } else Long.MAX_VALUE
        if (deadlineNanos > 0L && remaining == 0L) {
            throw QueueTimeoutException("this spawn's timeout_seconds budget was already exhausted before a scheduler slot could start it")
        }
        val waitMs = if (maxQueueWaitMs > 0L) minOf(remaining, maxQueueWaitMs) else remaining
        val limiter = perSkill.getOrPut(skillId) { SkillLimiter(skillLimit.coerceIn(1, SubagentSkill.MAX_PARALLEL_CAP)) }
        limiter.resize(skillLimit.coerceIn(1, SubagentSkill.MAX_PARALLEL_CAP))
        var skillHeld = false
        var globalHeld = false
        try {
            // Flags live outside timeout: prompt cancellation can win after acquisition.
            suspend fun acquire(): Boolean {
                limiter.enter()
                skillHeld = true
                global.acquire()
                globalHeld = true
                return true
            }
            val acquired = if (waitMs == Long.MAX_VALUE) acquire()
                else withTimeoutOrNull(waitMs) { acquire() } ?: false
            if (!acquired) throw QueueTimeoutException(
                if (maxQueueWaitMs > 0L) "no scheduler slot became free within ${maxQueueWaitMs}ms of queue wait"
                else "no scheduler slot became available within this spawn's timeout_seconds budget (queue wait consumed it)",
            )
            activeGlobal.incrementAndGet()
            try { return block() } finally { activeGlobal.decrementAndGet() }
        } finally {
            if (globalHeld) global.release()
            if (skillHeld) limiter.giveBack()
        }
    }

    class QueueTimeoutException(override val message: String? = null) : Exception(
        message ?: "no scheduler slot within the spawn's timeout_seconds budget",
    )

    private class SkillLimiter(initialLimit: Int) {
        private class Waiter {
            val ready = CompletableDeferred<Unit>()
            var granted = false
        }
        private val lock = Any()
        private var limit = initialLimit
        private var active = 0
        private val waiters = ArrayDeque<Waiter>()

        fun resize(value: Int) {
            val ready = synchronized(lock) { limit = value; drainLocked() }
            signal(ready)
        }
        suspend fun enter() {
            val waiter = Waiter()
            var entered = false
            try {
                val ready = synchronized(lock) { waiters.addLast(waiter); drainLocked() }
                signal(ready)
                waiter.ready.await()
                entered = true
            } finally {
                if (!entered) {
                    val ready = synchronized(lock) {
                        if (waiter.granted) active-- else waiters.remove(waiter)
                        drainLocked()
                    }
                    signal(ready)
                }
            }
        }
        fun giveBack() {
            val ready = synchronized(lock) {
                check(active > 0) { "Skill slot released without a holder" }
                active--
                drainLocked()
            }
            signal(ready)
        }
        fun available(): Int = synchronized(lock) { (limit - active).coerceAtLeast(0) }
        private fun drainLocked(): List<Waiter> {
            val ready = mutableListOf<Waiter>()
            while (active < limit && waiters.isNotEmpty()) {
                val waiter = waiters.removeFirst()
                waiter.granted = true
                active++
                ready.add(waiter)
            }
            return ready
        }
        private fun signal(ready: List<Waiter>) { ready.forEach { it.ready.complete(Unit) } }
    }

    fun activeGlobalCount(): Int = activeGlobal.get()
    fun availableGlobalPermits(): Int = global.availablePermits
    fun availableSkillPermits(skillId: String): Int = perSkill[skillId]?.available() ?: -1
}

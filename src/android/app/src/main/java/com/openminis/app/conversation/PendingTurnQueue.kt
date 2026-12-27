package com.openminis.app.conversation

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class PendingTurnQueue<T>(private val id: (T) -> String) {
    // Identity distinguishes a withdrawn entry from a later enqueue of the same item.
    private class Entry<T>(val key: String, val item: T)

    private val consumer = Mutex()
    private val state = Any()
    private val entries = mutableListOf<Entry<T>>()
    private var generation = Any()
    private var committing = 0 // Length of the frozen prefix, guarded by state.
    private val mutablePending = MutableStateFlow<List<T>>(emptyList())
    val pending: StateFlow<List<T>> = mutablePending.asStateFlow()

    private fun refresh() {
        mutablePending.value = entries.map { it.item }
    }

    fun enqueue(item: T) {
        val entry = Entry(id(item), item)
        synchronized(state) {
            entries.add(entry)
            refresh()
        }
    }

    fun withdraw(id: String): Boolean = synchronized(state) {
        val index = entries.indexOfFirst { it.key == id }
        if (index < committing) return false // Also covers not found (-1).
        entries.removeAt(index)
        refresh()
        true
    }

    fun clear() = synchronized(state) {
        generation = Any()
        entries.clear()
        committing = 0
        refresh()
    }

    // A barrier for in-flight work, not a wait for an empty queue.
    suspend fun awaitIdle() = consumer.withLock { Unit }

    suspend fun <P, R : Any> consume(
        prepare: suspend (List<T>) -> P,
        persist: suspend (P) -> R,
        publish: (P, R) -> Unit,
    ): R? {
        val epoch = synchronized(state) { generation }
        consumer.withLock {
            val caller = currentCoroutineContext()
            var batch = synchronized(state) {
                if (epoch !== generation) return null
                entries.toList()
            }
            while (batch.isNotEmpty()) {
                caller.ensureActive()
                val prepared = prepare(batch.map { it.item })
                val valid = synchronized(state) {
                    caller.ensureActive()
                    if (epoch !== generation) return null
                    // Only withdrawals can change the original prefix. Never widen it on retry.
                    if (entries.size >= batch.size && entries.subList(0, batch.size) == batch) {
                        committing = batch.size
                        true
                    } else {
                        batch = batch.filter { it in entries }
                        false
                    }
                }
                if (!valid) continue

                return withContext(NonCancellable) {
                    try {
                        val saved = persist(prepared)
                        synchronized(state) {
                            if (epoch !== generation) return@withContext null
                            entries.subList(0, committing).clear()
                            committing = 0
                            refresh()
                            // A synchronous flow observer may itself have cleared the queue.
                            if (epoch !== generation) return@withContext null
                            // Serialize this short, synchronous callback with clear().
                            publish(prepared, saved)
                            saved
                        }
                    } finally {
                        synchronized(state) { committing = 0 }
                    }
                }
            }
            return null
        }
    }
}

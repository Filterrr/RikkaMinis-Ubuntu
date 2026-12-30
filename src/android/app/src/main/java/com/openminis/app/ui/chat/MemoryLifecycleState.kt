package com.openminis.app.ui.chat

import com.openminis.app.conversation.TurnScope
import com.openminis.app.data.repository.MemoryApproval
import com.openminis.app.data.repository.MemoryApprovalResult
import com.openminis.app.data.repository.MemoryRecordView

/** Local sheet data only; never serialized, sent to a provider, or exposed as a tool. */
internal data class MemoryLifecycleSnapshot(val scope: TurnScope, val records: List<MemoryRecordView>)

internal const val MEMORY_LIFECYCLE_APPROVAL_TTL_MILLIS = 300_000L

/** A request epoch also invalidates work which is still preparing off the UI thread. */
internal class MemoryLifecycleApprovalGate(private val now: () -> Long) {
    private var epoch = 0L
    private var closed = false
    private var pending: PendingMemoryLifecycle? = null
    private var applying: PendingMemoryLifecycle? = null

    @Synchronized
    fun begin(): Long? {
        if (closed) return null
        clear()
        return epoch
    }

    @Synchronized
    fun install(ticket: Long, candidate: PendingMemoryLifecycle): Boolean {
        if (closed || ticket != epoch || now() - candidate.preview.createdAt !in 0L..MEMORY_LIFECYCLE_APPROVAL_TTL_MILLIS) {
            candidate.cancel()
            return false
        }
        pending?.cancel?.invoke()
        pending = candidate
        epoch++ // The preparation ticket is also single use.
        return true
    }

    @Synchronized
    fun consume(preview: MemoryLifecyclePreview): PendingMemoryLifecycle? {
        val current = pending ?: return null
        if (current.preview !== preview) return null
        pending = null
        epoch++
        if (now() - preview.createdAt !in 0L..MEMORY_LIFECYCLE_APPROVAL_TTL_MILLIS) {
            current.cancel()
            return null
        }
        applying = current
        return current
    }

    /** Called inside the project lock. Clear/close before this point cancels the write. */
    @Synchronized
    fun execute(candidate: PendingMemoryLifecycle): MemoryApprovalResult {
        if (closed || applying !== candidate) return MemoryApprovalResult.Rejected("Approval no longer pending")
        applying = null
        return try {
            if (now() - candidate.preview.createdAt !in 0L..MEMORY_LIFECYCLE_APPROVAL_TTL_MILLIS)
                MemoryApprovalResult.Rejected("Approval expired")
            else candidate.apply()
        } finally { candidate.cancel() }
    }

    @Synchronized
    fun release(candidate: PendingMemoryLifecycle) {
        if (applying !== candidate) return
        applying = null
        candidate.cancel()
    }

    @Synchronized
    fun clear(preview: MemoryLifecyclePreview? = null) {
        if (preview != null && pending?.preview !== preview && applying?.preview !== preview) return
        epoch++
        val current = pending
        val running = applying
        pending = null
        applying = null
        current?.cancel?.invoke()
        running?.cancel?.invoke()
    }

    @Synchronized
    fun close() {
        closed = true
        clear()
    }
}

/** The VM retains the repository instance privately until this single-use preview is accepted or discarded. */
internal class MemoryLifecyclePreview internal constructor(
    val scope: TurnScope,
    val approval: MemoryApproval,
    val createdAt: Long,
)

internal class PendingMemoryLifecycle internal constructor(
    val preview: MemoryLifecyclePreview,
    val apply: () -> MemoryApprovalResult,
    val cancel: () -> Boolean,
)

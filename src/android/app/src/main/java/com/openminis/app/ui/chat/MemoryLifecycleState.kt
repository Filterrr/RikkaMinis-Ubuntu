package com.openminis.app.ui.chat

import com.openminis.app.conversation.TurnScope
import com.openminis.app.data.repository.MemoryApproval
import com.openminis.app.data.repository.MemoryApprovalResult
import com.openminis.app.data.repository.MemoryRecordView

/** Local sheet data only; never serialized, sent to a provider, or exposed as a tool. */
internal data class MemoryLifecycleSnapshot(val scope: TurnScope, val records: List<MemoryRecordView>)

/** The VM retains the repository instance privately until this single-use preview is accepted or discarded. */
internal class MemoryLifecyclePreview internal constructor(
    val scope: TurnScope,
    val approval: MemoryApproval,
)

internal class PendingMemoryLifecycle internal constructor(
    val preview: MemoryLifecyclePreview,
    val createdAt: Long,
    val apply: () -> MemoryApprovalResult,
    val cancel: () -> Boolean,
)

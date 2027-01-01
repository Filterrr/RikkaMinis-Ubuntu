package com.openminis.app.data.repository

import java.time.LocalDate

/** App-owned metadata, never parsed from the Markdown body or model-supplied status strings. */
data class MemoryRecord(
    val id: String,
    val scope: String,
    val file: String,
    val fingerprint: String,
    val source: MemorySource,
    val sourceReference: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val confidence: MemoryConfidence,
    val confirmation: MemoryConfirmation,
    val state: MemoryState,
    val replaces: String? = null,
    val replacedBy: String? = null,
    val validFrom: LocalDate? = null,
    val validUntil: LocalDate? = null,
    val invalidation: MemoryInvalidation = MemoryInvalidation.NONE,
    /** Disambiguates byte-identical entries in the same file, never a ranking signal. */
    val occurrence: Int = 0,
    /** stamped-body-v1; only an explicit human Revoke may create this scope-local tombstone. */
    val revokedBodyFingerprint: String? = null,
)

enum class MemorySource { ASSISTANT_NOTE, LEGACY_IMPORT }
enum class MemoryConfidence { UNVERIFIED, USER_ATTESTED }
enum class MemoryConfirmation { UNCONFIRMED, USER_CONFIRMED }
enum class MemoryState { ACTIVE, PENDING, REVOKED, SUPERSEDED }
/** Date boundaries are inclusive. No free-text conditions are executed. */
enum class MemoryInvalidation { NONE, OUTSIDE_VALIDITY_WINDOW, INACTIVE_IDENTICAL_SOURCE, REVOKED_IDENTICAL_BODY }

/** Model writes may supply provenance hints and narrow validity, never authority or relations. */
data class MemoryWriteOptions(
    val sourceReference: String? = null,
    val validFrom: LocalDate? = null,
    val validUntil: LocalDate? = null,
    val pending: Boolean = false,
)

/** Trusted management only: UI code calls these after a real human gesture, never model text. */
internal sealed interface MemoryChange {
    val id: String
    data class Confirm(override val id: String) : MemoryChange
    data class Revoke(override val id: String) : MemoryChange
    data class Activate(override val id: String) : MemoryChange
    data class Supersede(override val id: String, val oldId: String) : MemoryChange
}

/** Full original is deliberately included: the UI must not approve from a truncated summary. */
internal data class MemoryRecordView(
    val record: MemoryRecord,
    val original: String,
    val summary: String,
    val effective: Boolean,
    val statusLabel: String,
)

internal data class MemoryRecordDelta(val before: MemoryRecordView, val after: MemoryRecordView)

/** Opaque, single-use, scope/revision-bound preview; possession is not model/user attestation. */
internal class MemoryApproval internal constructor(
    internal val owner: Any,
    internal val scope: String,
    internal val revision: String,
    internal val change: MemoryChange,
    changes: List<MemoryRecordDelta>,
) {
    val changes: List<MemoryRecordDelta> = java.util.Collections.unmodifiableList(changes.toList())
    val blocksFutureIdenticalBody: Boolean get() = change is MemoryChange.Revoke
}

internal sealed interface MemoryApprovalResult {
    data object Applied : MemoryApprovalResult
    data class Rejected(val reason: String) : MemoryApprovalResult
}

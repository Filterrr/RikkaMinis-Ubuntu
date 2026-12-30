package com.openminis.app.conversation

import java.util.UUID

/** Local gestures are not chat rows. In particular /prefs must never invent a message ID. */
internal enum class PreferenceAction { SET, REMOVE, CLEAR, LEGACY_IMPORT }
internal enum class PreferenceProvenance { LOCAL_COMPOSER_APPROVAL, LEGACY_IMPORT }
internal data class PreferenceApproval(
    val confirmationId: String,
    val scope: TurnScope,
    val composerRevision: Long,
    val draft: Boolean,
)
internal data class PreferenceEvent(
    val projectId: String,
    val eventId: String,
    val revision: String,
    val key: ReplyKey?,
    val choice: ReplyChoice?,
    val action: PreferenceAction,
    val createdAt: Long,
    val provenance: PreferenceProvenance,
    val approval: PreferenceApproval? = null,
)
internal data class PreferenceBook(val projectId: String, val revision: String, val events: List<PreferenceEvent>) {
    fun profile(): ReplyProfile {
        val active = linkedMapOf<ReplyKey, PreferenceEvent>()
        val ids = hashSetOf<String>()
        val confirmations = hashSetOf<String>()
        val revisions = hashSetOf<String>()
        require(events.size <= MAX_EVENTS)
        events.forEachIndexed { index, event ->
            require(event.projectId == projectId && event.createdAt >= 0)
            require(UUID.fromString(event.eventId).toString() == event.eventId && ids.add(event.eventId))
            require(UUID.fromString(event.revision).toString() == event.revision && revisions.add(event.revision))
            val approval = event.approval
            if (event.action == PreferenceAction.LEGACY_IMPORT) {
                require(event.provenance == PreferenceProvenance.LEGACY_IMPORT && approval == null)
                require(events.take(index).all { it.action == PreferenceAction.LEGACY_IMPORT })
            } else {
                require(event.provenance == PreferenceProvenance.LOCAL_COMPOSER_APPROVAL && approval != null)
                require(UUID.fromString(approval.confirmationId).toString() == approval.confirmationId)
                require(confirmations.add(approval.confirmationId) && approval.scope.projectId == projectId)
                require(approval.scope.sessionId.isNotBlank() && approval.composerRevision >= 0)
            }
            when (event.action) {
                PreferenceAction.SET -> {
                    require(event.key != null && event.choice?.key == event.key)
                    active[event.key] = event
                }
                PreferenceAction.REMOVE -> { require(event.key != null && event.choice == null); active.remove(event.key) }
                PreferenceAction.CLEAR -> { require(event.key == null && event.choice == null); active.clear() }
                PreferenceAction.LEGACY_IMPORT -> {
                    require((event.key == null && event.choice == null) || (event.key != null && event.choice?.key == event.key))
                    if (event.key != null) active[event.key] = event
                }
            }
        }
        require(UUID.fromString(revision).toString() == revision)
        require(events.isEmpty() || events.last().revision == revision)
        return ReplyProfile(active.mapValues { it.value.choice!! }, revision, active.toMap())
    }

    fun change(key: ReplyKey?, choice: ReplyChoice?, approval: PreferenceApproval): PreferenceBook {
        require(events.size < MAX_EVENTS && approval.scope.projectId == projectId)
        val next = UUID.randomUUID().toString()
        val event = PreferenceEvent(projectId, UUID.randomUUID().toString(), next, key, choice,
            if (key == null) PreferenceAction.CLEAR else if (choice == null) PreferenceAction.REMOVE else PreferenceAction.SET,
            System.currentTimeMillis(), PreferenceProvenance.LOCAL_COMPOSER_APPROVAL, approval)
        return copy(revision = next, events = events + event).also { it.profile() }
    }

    companion object {
        const val MAX_EVENTS = 100000
        fun imported(projectId: String, legacy: ReplyProfile): PreferenceBook {
            val events = legacy.values.map { (key, choice) ->
                PreferenceEvent(projectId, UUID.randomUUID().toString(), UUID.randomUUID().toString(), key, choice,
                    PreferenceAction.LEGACY_IMPORT, System.currentTimeMillis(), PreferenceProvenance.LEGACY_IMPORT)
            }.ifEmpty {
                listOf(PreferenceEvent(projectId, UUID.randomUUID().toString(), UUID.randomUUID().toString(), null, null,
                    PreferenceAction.LEGACY_IMPORT, System.currentTimeMillis(), PreferenceProvenance.LEGACY_IMPORT))
            }
            return PreferenceBook(projectId, events.last().revision, events).also { it.profile() }
        }
    }
}

/** Return the pre-update snapshot; CAS and immutable audit append happen in one transaction.
 * A persisted empty head is an import marker too. Never fall back to legacy after any DB failure. */
internal interface ReplyStorage {
    fun snapshot(projectId: String, legacy: () -> PreferenceBook,
                 update: (PreferenceBook) -> PreferenceBook?): PreferenceBook
}

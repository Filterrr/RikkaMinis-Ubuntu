package com.openminis.app.conversation

import com.openminis.app.data.repository.MemoryRecordView
import com.openminis.app.data.repository.MemoryState

/** Immutable locator approved by the human. A label is never a record locator. */
internal data class RecordBinding(
    val projectId: String,
    val recordId: String,
    val scope: String,
    val fingerprint: String,
    val correction: String,
) {
    fun matches(view: MemoryRecordView): Boolean = view.record.let {
        it.id == recordId && it.scope == scope && it.fingerprint == fingerprint &&
            it.state == MemoryState.ACTIVE && it.replacedBy == null && view.effective
    }

    fun valid(project: String) = projectId == project &&
        Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(recordId) &&
        Regex("[0-9a-f]{64}").matches(scope) && Regex("[0-9a-f]{64}").matches(fingerprint) &&
        correction.length in 1..180 && '\n' !in correction && '\r' !in correction
}

internal sealed interface ProjectMemoryResolution {
    data object Unbound : ProjectMemoryResolution
    data class Bound(val binding: RecordBinding) : ProjectMemoryResolution
    data class Unavailable(val reason: String) : ProjectMemoryResolution
}

/** Typed identity resolution is separate from legacy string expansion. Never downgrade a binding. */
internal object ProjectRecordBindings {
    /** A directly identity-managed topic cannot be downgraded to an unusable label.
     * Upstream literal aliases and method feedback keep their existing semantics. */
    fun requiresRecord(book: LessonBook, item: Lesson): Boolean = CorrectionLink.needsRecord(item) ||
        item.kind == LessonKind.ALIAS && ProjectMeanings.key(item.topic) in book.bindingTopics

    fun resolve(book: LessonBook?, query: String): ProjectMemoryResolution {
        if (book == null) return ProjectMemoryResolution.Unavailable("Project binding storage unavailable")
        if (query.length > 256) return ProjectMemoryResolution.Unavailable("Query exceeds binding bounds")
        if (book.history.size > 96 || book.approvals.size != book.history.size || book.bindingTopics.size > 2048 ||
            book.withdrawn.size > 2048 || book.revokedIds.size > 2048 || book.revokedSources.size > 2048 ||
            book.bindingTopics.any { !ProjectMeanings.validBindingTopic(it) } ||
            book.history.any { it.topic.length > 32 || it.value.length > 80 } ||
            book.withdrawn.any { it.topic.length > 32 || it.value.length > 80 } || !ProjectLessons.validRevokedBindings(book))
            return ProjectMemoryResolution.Unavailable("Binding metadata exceeds bounds or is inconsistent")
        val topics = book.history.filter { it.kind == LessonKind.ALIAS }.map { ProjectMeanings.key(it.topic) }.toSet() +
            book.bindingTopics + book.withdrawn.filter { it.kind == LessonKind.ALIAS }.map { ProjectMeanings.key(it.topic) }
        // Exact stored names first. Only recognized wrappers and bounded keywords
        // may identify a topic; neither fuzzy labels nor substring record IDs do.
        val references = ProjectMeanings.references(query, topics)
        val identity = references.filter { identityPath(book, it) }
        if (identity.isEmpty()) return ProjectMemoryResolution.Unbound
        if (references.size != 1) return ProjectMemoryResolution.Unavailable("Multiple topic references")
        val path = ProjectMeanings.resolve(book, identity.single(), allowBindings = true)
            ?: return ProjectMemoryResolution.Unavailable("Binding withdrawn, ambiguous, or approval unavailable")
        val terminal = path.last()
        val index = book.history.indexOfLast { it == terminal }
        val binding = book.approvals.getOrNull(index)?.binding
            ?: return ProjectMemoryResolution.Unavailable("Bound topic has no current record identity")
        if (!binding.valid(book.projectId)) return ProjectMemoryResolution.Unavailable("Binding project or identity mismatch")
        return ProjectMemoryResolution.Bound(binding)
    }

    private fun identityPath(book: LessonBook, topic: String): Boolean {
        // Detect blocked/invalid identity paths BEFORE attempting legacy expansion. Permanent topic
        // markers survive withdrawal and Undo; a matching topic cannot silently become a label.
        val pending = ArrayDeque<String>().apply { add(topic) }
        val seen = mutableSetOf<String>()
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (!seen.add(node)) continue
            if (node in book.bindingTopics) return true
            val rows = book.history.indices.filter {
                book.history[it].kind == LessonKind.ALIAS && ProjectMeanings.key(book.history[it].topic) == node
            }
            if (rows.any { book.approvals.getOrNull(it)?.binding != null }) return true
            rows.forEach { pending.add(ProjectMeanings.key(book.history[it].value)) }
            // Revoked intermediate aliases remain identity paths, not permission to
            // fuzzy-search a same-name replacement. Ambiguous branches also fail closed.
            book.withdrawn.filter { it.kind == LessonKind.ALIAS && ProjectMeanings.key(it.topic) == node }
                .forEach { pending.add(ProjectMeanings.key(it.value)) }
        }
        return false
    }
}

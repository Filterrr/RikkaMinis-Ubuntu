package com.openminis.app.conversation

import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/** Literal user approvals only: no synonym inference, reverse edges, or substring rewriting. */
internal object ProjectMeanings {
    internal const val MAX_HOPS = 8
    private const val MAX_HISTORY = 96
    internal fun key(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    private fun groups(book: LessonBook) = book.history.indices.filter { book.history[it].kind == LessonKind.ALIAS }
        .groupBy { key(book.history[it].topic) }

    /** Same raw key preserves explicit last-value supersession. Distinct raw keys
     * that normalize together have no winner, even if their values agree. */
    private fun selected(book: LessonBook, rows: List<Int>): Int? =
        rows.lastOrNull().takeIf { rows.map { book.history[it].topic }.distinct().size == 1 }

    /** Reject a newly saved graph that would introduce ambiguity, a cycle, or excess depth. */
    fun bounded(book: LessonBook): Boolean {
        if (book.history.size > MAX_HISTORY) return false
        val groups = groups(book)
        for (start in groups.keys) {
            var node = start
            val seen = mutableSetOf<String>()
            var hops = 0
            while (true) {
                val rows = groups[node] ?: break
                val index = selected(book, rows) ?: return false
                if (!seen.add(node) || ++hops > MAX_HOPS) return false
                node = key(book.history[index].value)
            }
        }
        return true
    }

    fun resolve(book: LessonBook, text: String): List<Lesson>? {
        // Check resource bounds before normalization, grouping, or interpolation.
        if (book.history.size > MAX_HISTORY || book.approvals.size != book.history.size || text.length > 256 ||
            book.withdrawn.size > 2048 || book.revokedIds.size > 2048 || book.revokedSources.size > 2048 ||
            book.restoredTerminalTopics.size > 2048) return null
        if (book.history.any { it.topic.length > 32 || it.value.length > 80 } ||
            book.withdrawn.any { it.topic.length > 32 || it.value.length > 80 } ||
            book.restoredTerminalTopics.any { it.length !in 2..32 } ||
            book.approvals.any { it != null && (it.confirmationId.length != 36 ||
                (it.source != null && !ProjectLessons.validSource(it.source))) }) return null
        val query = text.trim().trimEnd('。', '！', '!', '？', '?', '.').trim()
        if (query.length !in 2..96 || '\n' in query || '\r' in query || ProjectLessons.command(query)) return null
        var node = key(query.removePrefix("请").removePrefix("帮我").trim())
        val groups = groups(book)
        val ids = book.approvals.mapNotNull { it?.confirmationId }.groupingBy { it }.eachCount()
        val sources = book.approvals.mapNotNull { it?.source }.groupingBy { it }.eachCount()
        val withdrawnTopics = book.withdrawn.filter { it.kind == LessonKind.ALIAS }.map { key(it.topic) }.toSet() -
            book.restoredTerminalTopics.map(::key).toSet()
        val path = mutableListOf<Lesson>()
        val seen = mutableSetOf<String>()
        var legacy = false
        while (true) {
            val rows = groups[node]
            if (rows == null) {
                // Removing an intermediate edge must not silently make its topic a terminal.
                if (node in withdrawnTopics) return null
                break
            }
            if (!seen.add(node) || path.size >= MAX_HOPS) return null
            val index = selected(book, rows) ?: return null
            val lesson = book.history[index]
            if (!ProjectLessons.valid(lesson) || lesson in book.withdrawn) return null
            val approval = book.approvals[index]
            if (approval == null) legacy = true
            else {
                val token = try { UUID.fromString(approval.confirmationId) } catch (_: IllegalArgumentException) { return null }
                if (token.toString() != approval.confirmationId || token.version() !in setOf(3, 4)) return null
                // Migration's deterministic v3 id identifies an old row, not fresh consent.
                if (token.version() == 3) legacy = true
                if (ids[approval.confirmationId] != 1 || approval.confirmationId in book.revokedIds) return null
                val source = approval.source
                if (source != null && (sources[source] != 1 || source in book.revokedSources ||
                    !ProjectLessons.validSource(source))) return null
                val trace = approval.trace
                if (trace != null && (trace.origin.projectId != book.projectId ||
                    trace.confirmationId != approval.confirmationId ||
                    (source != null && trace.draft != (source.sessionId != trace.origin.sessionId)))) return null
            }
            path += lesson
            // Legacy one-hop meaning remains readable, but cannot be inferred consent for composition.
            if (legacy && path.size > 1) return null
            node = key(lesson.value)
        }
        return path.takeIf { it.isNotEmpty() }
    }
}

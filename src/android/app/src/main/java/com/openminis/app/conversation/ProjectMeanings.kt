package com.openminis.app.conversation

import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/** Literal user approvals only: no synonym inference, reverse edges, or substring rewriting. */
internal object ProjectMeanings {
    internal const val MAX_HOPS = 8
    private const val MAX_HISTORY = 96
    internal fun key(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    // Bounds apply after normalization too: legal 2..32-unit literals may contract
    // to one unit or expand (compatibility ligatures). Readers and writers agree.
    internal fun validBindingTopic(text: String) = text.length in 1..1024 && text == key(text)

    /** Literal keys win over request syntax, including leading 请 and a trailing dot.
     * Only whole request wrappers are peeled; never remove characters inside names. */
    private fun requestForms(text: String, known: Set<String>): Set<String> {
        // Peel the user's original text, not its normalized key: some legal
        // letters expand to a leading space which remains part of the literal.
        val candidates = linkedSetOf(text.trim())
        fun terminal(c: Char) = key(c.toString()) in setOf("。", "!", "?", ".")
        // At most a courtesy prefix plus one recall verb. Stop at a stored literal.
        repeat(2) {
            for (form in candidates.toList()) {
                if (key(form) in known) continue
                candidates += form.trimEnd(::terminal).trim()
                for (prefix in listOf("请帮我", "帮我", "请", "回顾一下", "回顾", "回忆一下", "回忆", "查看一下", "查看")) {
                    if (!form.startsWith(prefix)) continue
                    val rest = form.removePrefix(prefix).trim()
                    candidates += rest
                    if (key(rest) !in known) candidates += rest.trimEnd(::terminal).trim()
                }
            }
        }
        return candidates.map(::key).toSet()
    }

    internal fun requestKey(text: String, known: Set<String>): String =
        requestForms(text, known).firstOrNull { it in known } ?: key(text.trim())

    /** Keyword references require separators on both sides. Chinese glued names are
     * not substrings of other names; natural wrappers are handled by requestKey. */
    internal fun references(text: String, topics: Set<String>): List<String> {
        val raw = key(text.trim())
        if (raw in topics) return listOf(raw)
        fun boundary(c: Char) = c.isWhitespace() || c in "，,。;；:：!?！？、\"'()（）[]【】"
        // Every form is still bounded; retain duplicate mentions to reject multi-reference
        // requests rather than silently selecting one target.
        return requestForms(text, topics).map { form ->
            val mentions = mutableListOf<String>()
            for (topic in topics) {
                if (topic.isEmpty()) continue
                var start = form.indexOf(topic)
                while (start >= 0) {
                    val end = start + topic.length
                    if ((start == 0 || boundary(form[start - 1])) && (end == form.length || boundary(form[end]))) mentions += topic
                    start = form.indexOf(topic, start + 1)
                }
            }
            mentions
        }.maxByOrNull { it.size }.orEmpty()
    }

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
                if (book.approvals.getOrNull(index)?.binding != null) break
                node = key(book.history[index].value)
            }
        }
        return true
    }

    fun resolve(book: LessonBook, text: String, allowBindings: Boolean = false): List<Lesson>? {
        // Check resource bounds before normalization, grouping, or interpolation.
        // External requests remain capped at 256. Identity resolution has already
        // checked that raw request before passing a normalized literal (up to 1024).
        val inputLimit = if (allowBindings) 1024 else 256
        if (book.history.size > MAX_HISTORY || book.approvals.size != book.history.size || text.length > inputLimit ||
            book.withdrawn.size > 2048 || book.revokedIds.size > 2048 || book.revokedSources.size > 2048 ||
            book.restoredTerminalTopics.size > 2048 || book.bindingTopics.size > 2048 ||
            book.bindingTopics.any { !validBindingTopic(it) } ||
            !ProjectLessons.validRevokedBindings(book)) return null
        if (book.history.any { it.topic.length > 32 || it.value.length > 80 } ||
            book.withdrawn.any { it.topic.length > 32 || it.value.length > 80 } ||
            book.restoredTerminalTopics.any { it.length !in 2..32 } ||
            book.approvals.any { it != null && (it.confirmationId.length != 36 ||
                (it.source != null && !ProjectLessons.validSource(it.source))) }) return null
        val query = if (allowBindings) text else text.trim()
        if (query.length !in 1..1024 || '\n' in query || '\r' in query || ProjectLessons.command(query)) return null
        val groups = groups(book)
        // Identity resolution supplies an exact normalized key, never user syntax.
        // Re-trimming/re-parsing it would destroy legal NFKC-produced edge spaces.
        var node = if (allowBindings) query.takeIf(::validBindingTopic) ?: return null
            else requestKey(query, groups.keys + book.bindingTopics + book.withdrawn.filter { it.kind == LessonKind.ALIAS }.map { key(it.topic) })
        val ids = book.approvals.mapNotNull { it?.confirmationId }.groupingBy { it }.eachCount()
        val sources = book.approvals.mapNotNull { it?.source }.groupingBy { it }.eachCount()
        val withdrawnTopics = book.withdrawn.filter { it.kind == LessonKind.ALIAS }.map { key(it.topic) }.toSet() -
            book.restoredTerminalTopics.map(::key).toSet()
        val path = mutableListOf<Lesson>()
        val seen = mutableSetOf<String>()
        var legacy = false
        while (true) {
            if (!allowBindings && node in book.bindingTopics) return null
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
            if (approval?.binding != null) {
                if (!allowBindings || legacy || !approval.binding.valid(book.projectId)) return null
                return path
            }
            if (node in book.bindingTopics) return null
            // Legacy one-hop meaning remains readable, but cannot be inferred consent for composition.
            if (legacy && path.size > 1) return null
            node = key(lesson.value)
        }
        return path.takeIf { it.isNotEmpty() }
    }
}

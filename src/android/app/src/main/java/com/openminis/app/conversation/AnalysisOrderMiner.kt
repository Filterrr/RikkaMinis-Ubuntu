package com.openminis.app.conversation

import org.json.JSONArray

/** A local preview, not consent. Counts are session counts for corrections and labels for legacy votes. */
internal data class AnalysisSuggestion(
    val choice: ReplyValue, val version: String, val approvals: Int, val tasks: Int,
    val fromCorrections: Boolean = false,
    // Only the in-memory preview carries these opaque approval ids. Replacing one live
    // chat by another must expire it even when choice, counts and book version all match.
    private val liveIds: Set<String> = emptySet(),
) {
    companion object {
        private val task = Regex("分析项目 +(t[1-9][0-9]{0,2})", RegexOption.IGNORE_CASE)

        fun extract(book: LessonBook, projectId: String, lookup: OrderLookup? = null): AnalysisSuggestion? {
            val version = book.version ?: return null
            if (book.projectId != projectId || version.isBlank() || book.approvals.size != book.history.size) return null
            val confirmed = ProjectRanking.confirmedIndices(book).toSet()
            // Old /learn ok confirmations can veto a new result, never supply missing links.
            val votes = mutableListOf<ReplyValue>()
            val labels = mutableSetOf<String>()
            for ((index, item) in book.history.withIndex()) {
                if (index !in confirmed || item.kind.correction || item.kind == LessonKind.ALIAS) continue
                val topic = ProjectExperience.topicKey(item.topic)
                if (topic != "分析项目" && !topic.startsWith("分析项目 ")) continue
                if (item.kind != LessonKind.OK) return null
                labels += task.matchEntire(topic)?.groupValues?.get(1) ?: return null
                val value = ProjectAnalysis.parse("分析项目时，${item.value}") ?: return null
                votes += value
            }
            val rows = book.liveCorrections(projectId, LessonKind.ORDER, lookup) ?: return null
            val live = rows.mapTo(mutableSetOf()) { it.confirmationId }
            val fragments = rows.map { it.source.sessionId to (ProjectAnalysis.fragment(it.item.value) ?: return null) }
            val order = AnalysisOrderMiner.unique(fragments)
            if (order != null) {
                if (votes.any { !order.containsInOrder(ProjectAnalysis.steps(it) ?: return null) }) return null
                val sessions = fragments.map { it.first }.distinct().size
                return AnalysisSuggestion(AnalysisOrder.of(order) ?: return null, version, live.size, sessions, true, live)
            }
            // Preserve the original independent quorum only for a single legacy plan.
            // Corrections may veto it, never bridge missing votes, introduce steps or break a tie.
            if (votes.size < 3 || labels.size < 2) return null
            val choice = votes.distinct().singleOrNull() as? ReplyChoice ?: return null
            val prior = ProjectAnalysis.steps(choice) ?: return null
            if (fragments.any { !prior.containsInOrder(it.second) }) return null
            return AnalysisSuggestion(choice, version, votes.size, labels.size, liveIds = live)
        }

        private fun List<AnalysisStep>.containsInOrder(steps: List<AnalysisStep>) = filter { it in steps } == steps
    }
}

internal data class LiveCorrection(val source: LessonSource, val item: Lesson, val confirmationId: String)

/** Inspect only fully approved links of the requested kind. A SQL projection may
 * omit removed, edited or disabled rows, but never substitute an unexpected one. */
internal fun LessonBook.liveCorrections(project: String, kind: LessonKind, lookup: OrderLookup?,
                                       select: (Lesson) -> Boolean = { true }): List<LiveCorrection>? {
    if (!kind.correction || projectId != project || history.size > 96 || history.size != approvals.size) return null
    val active = ProjectRanking.confirmedIndices(this).toSet()
    val expected = linkedMapOf<LessonSource, LiveCorrection>()
    for ((index, item) in history.withIndex()) {
        if (item.kind != kind) continue
        val approval = approvals[index] ?: return null
        if (index !in active || item in withdrawn || !ProjectLessons.valid(item) ||
            !ProjectLessons.validCorrectionApproval(project, approval)) return null
        if (!select(item)) continue
        val source = approval.source ?: continue // not sent or not yet linked
        if (expected.put(source, LiveCorrection(source, item, approval.confirmationId)) != null) return null
    }
    if (expected.isEmpty()) return emptyList()
    val ids = expected.keys.map { it.messageId }
    val keys = ids.toSet()
    if (keys.size != ids.size || approvals.count { it?.source?.messageId in keys } != ids.size ||
        revokedSources.any { it.messageId in keys }) return null
    val rows = lookup?.invoke(project, ids) ?: return null
    if (rows.size > ids.size) return null
    val live = mutableListOf<LiveCorrection>()
    for (row in rows) {
        val entry = expected.remove(LessonSource(row.sessionId, row.messageId)) ?: return null
        if (row.matches(project, entry.item)) live += entry
    }
    return live
}

// Synchronous, read on IO only, never suspend while holding the project lock.
internal typealias OrderLookup = (String, List<String>) -> List<OrderSourceRow>

/** Same-session ownership and project membership are checked again at preview AND save. */
data class OrderSourceRow(val sessionId: String, val messageId: String, val partsJson: String, val epoch: String?) {
    internal fun matches(project: String, expected: Lesson): Boolean {
        if (partsJson.length !in 1..8192) return false
        val intent = StoredTurnIntent.fromRow("user", partsJson) ?: return false
        if (intent.projectId != project || intent.binding != (epoch ?: StoredTurnIntent.INITIAL) ||
            epoch == StoredTurnIntent.INITIAL) return false
        val parts = runCatching { JSONArray(partsJson) }.getOrNull() ?: return false
        val first = parts.optJSONObject(0) ?: return false
        if (parts.length() != 2 || first.opt("type") != "text" || first.length() != 2) return false
        val text = first.opt("value") as? String ?: return false
        return ProjectLessons.parse(text) == LessonProposal(expected, sendCorrection = true)
    }

    companion object {
        // The caller supplies at most MAX_HISTORY ids. Never read other projects, edits,
        // child runs, synthetic tool rows or disabled sessions into the evidence set.
        const val QUERY = "SELECT m.session_id AS sessionId, m.id AS messageId, m.parts_json AS partsJson, " +
            "s.binding_epoch AS epoch FROM messages m JOIN sessions s ON m.session_id = s.id " +
            "WHERE s.project_id = :project AND s.parent_session_id IS NULL AND s.memory_enabled = 1 " +
            "AND m.role = 'user' AND m.updated_at IS NULL AND length(m.parts_json) BETWEEN 1 AND 8192 AND m.id IN (:ids)"
    }
}

internal object AnalysisOrderMiner {
    /** Unique topological order only. Never break a tie by enum order, recency or majority.
     * Each necessary edge must be directly observed in at least two different chats. */
    fun unique(fragments: List<Pair<String, List<AnalysisStep>>>): List<AnalysisStep>? {
        if (fragments.size !in 3..96) return null
        val support = mutableMapOf<Pair<AnalysisStep, AnalysisStep>, MutableSet<String>>()
        val left = mutableSetOf<AnalysisStep>()
        for ((session, steps) in fragments) {
            if (session.isBlank() || steps.size !in 2..4 || steps.distinct().size != steps.size) return null
            left += steps
            for (edge in steps.zipWithNext()) support.getOrPut(edge) { mutableSetOf() }.add(session)
        }
        val order = mutableListOf<AnalysisStep>()
        while (left.isNotEmpty()) {
            val next = left.singleOrNull { candidate ->
                support.keys.none { (before, after) -> after == candidate && before in left }
            } ?: return null
            val previous = order.lastOrNull()
            if (previous != null && support[previous to next].orEmpty().size < 2) return null
            order += next
            left.remove(next)
        }
        return order
    }
}

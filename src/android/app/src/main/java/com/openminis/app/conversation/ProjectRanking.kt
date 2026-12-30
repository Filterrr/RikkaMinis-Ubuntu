package com.openminis.app.conversation

import java.text.Normalizer
import java.util.Locale

internal enum class RankingPolicy { BASELINE, SHADOW, FEEDBACK }

/** Feedback can reorder eligible data only. It cannot add a candidate or grant a capability. */
internal object ProjectRanking {
    private const val MIN_SAMPLES = 3
    data class Result<T>(val visible: List<T>, val compared: Boolean, val changed: Boolean)

    private fun key(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    private fun cue(query: String): String? = query.trim().trimEnd('。', '！', '!', '？', '?', '.').trim()
        .let { if (it.length !in 2..96 || it.any { c -> c == '\n' || c == '\r' } || ProjectLessons.command(it)) null
            else key(it.removePrefix("请").removePrefix("帮我").trim()) }

    // Generalize only fully specified local APK build failures. Unknown words, another
    // target, mixed architectures, remote builds and negation must never be discarded.
    private val localFailure = Regex("(arm64(?:-v8a)?|aarch64|x86_64|amd64)(?:本机|本地)(?:(?:构建|编译|打包)apk|apk(?:构建|编译|打包))(?:失败|报错)")
    private fun family(topic: String): String? {
        ProjectExperience.conditions(topic)?.let { return "typed:$it" }
        val arch = localFailure.matchEntire(topic.replace(" ", ""))?.groupValues?.get(1) ?: return null
        return if (arch == "x86_64" || arch == "amd64") "x86_64" else "arm64"
    }

    /** A stored row is not a new independent user confirmation. Ambiguous duplicate
     * ids and withdrawn sources cannot cast votes, even for an exact topic. */
    internal fun confirmed(book: LessonBook): List<Lesson> {
        val counts = book.approvals.mapNotNull { it?.confirmationId }.groupingBy { it }.eachCount()
        return book.history.filterIndexed { i, _ ->
            val approval = book.approvals.getOrNull(i) ?: return@filterIndexed false
            approval.confirmationId.isNotBlank() && counts[approval.confirmationId] == 1 &&
                approval.confirmationId !in book.revokedIds &&
                (approval.source == null || approval.source !in book.revokedSources)
        }
    }

    /** One vote per confirmed action. Do not overwrite even weak exact evidence. */
    internal fun analogous(book: LessonBook, task: String): Map<String, Int> {
        if (book.ranking == RankingPolicy.BASELINE) return emptyMap()
        val topic = cue(task) ?: return emptyMap()
        if (book.history.any { key(it.topic) == topic }) return emptyMap()
        val arch = family(topic) ?: return emptyMap()
        val samples = confirmed(book).filter { lesson ->
            lesson.kind != LessonKind.ALIAS && family(key(lesson.topic)) == arch
        }
        return samples.groupBy { key(it.value) }.mapNotNull { (label, group) ->
            if (group.size < MIN_SAMPLES || group.any { it.kind != group.first().kind }) null
            else label to if (group.first().kind == LessonKind.OK) group.size else -group.size
        }.toMap()
    }

    /** The prompt and candidate ranking use exactly the same independent approvals.
     * Management UI counters deliberately remain a view of all saved history. */
    internal fun exactFeedback(book: LessonBook, task: String): Map<String, RecordScore> {
        val topic = cue(task) ?: return emptyMap()
        val active = confirmed(book)
        val alias = active.asReversed().firstOrNull { it.kind == LessonKind.ALIAS && key(it.topic) == topic }
            ?.let { key(it.value) }
        return active.filter { it.kind != LessonKind.ALIAS && key(it.topic) in listOf(topic, alias) }
            .groupBy { key(it.value) }.mapNotNull { (label, samples) ->
                val ok = samples.count { it.kind == LessonKind.OK }
                val score = RecordScore(ok, samples.size - ok)
                (label to score).takeIf { samples.size >= MIN_SAMPLES && score.ok != score.fail }
            }.toMap()
    }

    internal fun scores(book: LessonBook, task: String): Map<String, Int> {
        if (book.ranking == RankingPolicy.BASELINE) return emptyMap()
        val topic = cue(task) ?: return emptyMap()
        val active = confirmed(book)
        val alias = active.asReversed().firstOrNull { it.kind == LessonKind.ALIAS && key(it.topic) == topic }
        if (alias == null && book.history.none { key(it.topic) == topic }) return analogous(book, task)
        return exactFeedback(book, task).mapValues { (_, score) -> score.ok - score.fail }
    }

    internal fun memoryScore(text: String, scores: Map<String, Int>): Int {
        if (scores.isEmpty()) return 0
        val body = key(text)
        return scores.entries.filter { (label, _) ->
            Regex("(?<![a-z0-9_])${Regex.escape(label)}(?![a-z0-9_])").containsMatchIn(body)
        }.sumOf { it.value }
    }

    fun <T> reorder(candidates: List<T>, book: LessonBook, task: String, label: (T) -> String,
                    fixed: (T) -> Boolean = { false }): Result<T> {
        val scores = scores(book, task)
        if (scores.isEmpty() || candidates.size < 2) return Result(candidates, false, false)
        val slots = candidates.indices.filterNot { fixed(candidates[it]) }
        if (slots.size < 2) return Result(candidates, false, false)
        val eligible = slots.map(candidates::get)
        val ranked = eligible.sortedByDescending { scores[key(label(it))] ?: 0 }
        val changed = ranked != eligible
        if (!changed || book.ranking != RankingPolicy.FEEDBACK) return Result(candidates, true, changed)
        val visible = candidates.toMutableList()
        slots.forEachIndexed { index, slot -> visible[slot] = ranked[index] }
        return Result(visible, true, true)
    }
}

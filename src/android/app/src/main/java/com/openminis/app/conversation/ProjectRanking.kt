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

    internal fun scores(book: LessonBook, task: String): Map<String, Int> {
        if (book.ranking == RankingPolicy.BASELINE) return emptyMap()
        val topic = cue(task) ?: return emptyMap()
        val alias = book.active().firstOrNull { it.kind == LessonKind.ALIAS && key(it.topic) == topic }?.let { key(it.value) }
        return book.history.asSequence().filter { it.kind != LessonKind.ALIAS && key(it.topic) in listOf(topic, alias) }
            .groupBy { key(it.value) }.mapNotNull { (label, samples) ->
                val balance = samples.count { it.kind == LessonKind.OK } * 2 - samples.size
                (label to balance).takeIf { samples.size >= MIN_SAMPLES && balance != 0 }
            }.toMap()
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

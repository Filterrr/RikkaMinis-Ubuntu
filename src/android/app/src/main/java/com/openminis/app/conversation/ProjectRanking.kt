package com.openminis.app.conversation

import java.text.Normalizer
import java.util.Locale

internal enum class RankingPolicy { BASELINE, SHADOW, FEEDBACK }

/** Feedback can reorder eligible data only. It cannot add a candidate or grant a capability. */
internal object ProjectRanking {
    private const val MIN_SAMPLES = 3
    data class Result<T>(val visible: List<T>, val compared: Boolean, val changed: Boolean)

    private fun key(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    // Only fold spacing in a fully recognized task vocabulary. Arbitrary names
    // and method labels must not gain new equivalences.
    private fun topicKey(text: String): String = if (ProjectExperience.observation(text) != null)
        ProjectExperience.topicKey(text) else key(text)
    private fun cue(query: String): String? = query.trim().trimEnd('。', '！', '!', '？', '?', '.').trim()
        .let { if (it.length !in 2..96 || it.any { c -> c == '\n' || c == '\r' } || ProjectLessons.command(it)) null
            else topicKey(it.removePrefix("请").removePrefix("帮我").trim()) }

    // Generalize only fully specified local APK build failures. Unknown words, another
    // target, mixed architectures, remote builds and negation must never be discarded.
    private val localFailure = Regex("(arm64(?:-v8a)?|aarch64|x86_64|amd64)(?:本机|本地)(?:(?:构建|编译|打包)apk|apk(?:构建|编译|打包))(?:失败|报错)")
    private fun legacyHost(topic: String): String? {
        val arch = localFailure.matchEntire(topic.replace(" ", ""))?.groupValues?.get(1) ?: return null
        return if (arch == "x86_64" || arch == "amd64") "x86_64" else "arm64"
    }

    /** A stored row is not a new independent user confirmation. Ambiguous duplicate
     * ids and withdrawn sources cannot cast votes, even for an exact topic. */
    internal fun confirmed(book: LessonBook): List<Lesson> =
        confirmedIndices(book).map { book.history[it] }.filter { !it.kind.correction }

    internal fun confirmedIndices(book: LessonBook): List<Int> {
        val counts = book.approvals.mapNotNull { it?.confirmationId }.groupingBy { it }.eachCount()
        val sources = book.approvals.mapNotNull { it?.source }.groupingBy { it }.eachCount()
        return book.history.indices.filter { i ->
            val approval = book.approvals.getOrNull(i) ?: return@filter false
            // v3 identifies a migrated row, not an independently approved vote.
            val token = try { java.util.UUID.fromString(approval.confirmationId) }
                catch (_: IllegalArgumentException) { return@filter false }
            token.version() == 4 && token.toString() == approval.confirmationId && counts[approval.confirmationId] == 1 &&
                approval.confirmationId !in book.revokedIds &&
                (approval.source == null || sources[approval.source] == 1 && approval.source !in book.revokedSources)
        }
    }

    private data class FeedbackTask(val direct: String, val terminal: String?, val declaredMeaning: Boolean)

    /** A label is not a record identity. Resolve the complete ORIGINAL graph before
     * filtering votes: dropping an invalid newest edge would revive its predecessor. */
    private fun feedbackTask(book: LessonBook, task: String): FeedbackTask? {
        val fallback = cue(task) ?: return null
        if (ProjectRecordBindings.resolve(book, task) != ProjectMemoryResolution.Unbound) return null
        val aliases = (book.history + book.withdrawn).filter { it.kind == LessonKind.ALIAS }
            .mapTo(mutableSetOf()) { key(it.topic) }
        val known = aliases + book.history.filter { !it.kind.correction }.map { key(it.topic) }
        val named = ProjectMeanings.requestKey(task, known)
        val declared = named in aliases
        val path = if (declared) ProjectMeanings.resolve(book, task) else null
        // Legacy one-hop names remain readable, but are not fresh consent to
        // propagate adaptive method votes. Every inherited hop needs a v4 approval.
        val confirmed = if (path == null) emptySet() else confirmedIndices(book).toSet()
        val terminal = path?.takeIf { rows -> rows.all { row ->
            book.history.indexOfLast { it == row } in confirmed
        } }?.last()?.value?.let(::topicKey)
        return FeedbackTask(if (named in known) topicKey(named) else fallback, terminal, declared)
    }

    /** A blocked/weak explicit meaning must not be replaced by a strong analogy. */
    internal fun permitsGeneralization(book: LessonBook, task: String): Boolean =
        feedbackTask(book, task)?.declaredMeaning == false

    internal data class Evidence(val balance: Int, val conditions: String, val taskCount: Int)

    /** Rebuild from this project snapshot; no learned state survives undo or rollback.
     * Untagged votes may veto a cluster but may not inflate its support. Conversely,
     * a tag never upgrades the old single-topic compatibility path. */
    internal fun evidence(book: LessonBook, task: String): Map<String, Evidence> {
        if (book.ranking == RankingPolicy.BASELINE) return emptyMap()
        val context = feedbackTask(book, task)?.takeUnless { it.declaredMeaning } ?: return emptyMap()
        val topic = context.direct
        if (book.history.any { !it.kind.correction && topicKey(it.topic) == topic }) return emptyMap()
        val target = ProjectExperience.observation(topic)
        val host = if (target == null) legacyHost(topic) ?: return emptyMap() else null
        val description = target?.conditions?.describe() ?: "local APK build failures on the same architecture"
        val groups = mutableMapOf<String, MutableList<Pair<LessonKind, String?>>>()
        val vetoes = mutableMapOf<String, MutableSet<LessonKind>>()
        for (lesson in confirmed(book)) {
            val observed = ProjectExperience.observation(lesson.topic)
            // Whitespace or terminal punctuation cannot get around weak exact feedback.
            if (target?.taskId != null && observed == target) return emptyMap()
            if (lesson.kind == LessonKind.ALIAS) continue
            val label = key(lesson.value)
            val matches = if (target != null) observed?.conditions == target.conditions
                else legacyHost(key(lesson.topic)) == host
            if (matches) {
                groups.getOrPut(label) { mutableListOf() }.add(lesson.kind to observed?.taskId)
            } else {
                // A generic same-host failure cannot rule out a known failing
                // subtype. A subtype may veto that route, never add support.
                val specificHost = when (observed?.conditions?.environment) {
                    ProjectExperience.Environment.ARM64_LOCAL -> "arm64"
                    ProjectExperience.Environment.X86_64_LOCAL -> "x86_64"
                    else -> null
                }
                val overlaps = (host != null && specificHost == host) ||
                    (target != null && observed == null && ProjectExperience.couldOverlap(lesson.topic, target.conditions))
                if (overlaps) vetoes.getOrPut(label) { mutableSetOf() }.add(lesson.kind)
            }
        }
        return groups.mapNotNull { (label, rows) ->
            val kind = rows.first().first
            if (rows.any { it.first != kind } || vetoes[label].orEmpty().any { it != kind }) return@mapNotNull null
            val tags = rows.mapNotNull { it.second }
            val distinct = tags.distinct().size
            val crossTask = tags.size >= MIN_SAMPLES && distinct >= 2
            val count = when {
                crossTask -> tags.size
                target?.taskId != null -> return@mapNotNull null
                else -> rows.size - tags.size
            }
            if (count < MIN_SAMPLES) return@mapNotNull null
            label to Evidence(if (kind == LessonKind.OK) count else -count, description, if (crossTask) distinct else 0)
        }.toMap()
    }

    internal fun analogous(book: LessonBook, task: String): Map<String, Int> =
        evidence(book, task).mapValues { it.value.balance }

    /** The prompt and candidate ranking use exactly the same independent approvals.
     * Management UI counters deliberately remain a view of all saved history. */
    internal fun exactFeedback(book: LessonBook, task: String): Map<String, RecordScore> {
        val context = feedbackTask(book, task) ?: return emptyMap()
        val topics = setOfNotNull(context.direct, context.terminal)
        val active = confirmed(book)
        return active.filter { it.kind in setOf(LessonKind.OK, LessonKind.FAIL) && topicKey(it.topic) in topics }
            .groupBy { key(it.value) }.mapNotNull { (label, samples) ->
                val ok = samples.count { it.kind == LessonKind.OK }
                val score = RecordScore(ok, samples.size - ok)
                (label to score).takeIf { samples.size >= MIN_SAMPLES && score.ok != score.fail }
            }.toMap()
    }

    internal fun scores(book: LessonBook, task: String): Map<String, Int> {
        if (book.ranking == RankingPolicy.BASELINE) return emptyMap()
        val context = feedbackTask(book, task) ?: return emptyMap()
        if (!context.declaredMeaning && book.history.none { !it.kind.correction && topicKey(it.topic) == context.direct })
            return analogous(book, task)
        return exactFeedback(book, task).mapValues { (_, score) -> score.ok - score.fail }
    }

    /** All modes still use meanings, bindings and withdrawal filters. Revalidate
     * the entire snapshot after suspension; no stale prepared request may survive.
     * An unchanged virgin book legitimately has no version. Equality also covers
     * version ABA, tombstones and unversioned samples, not just the ranking flag. */
    internal suspend fun stillCurrent(book: LessonBook?, projectId: String?, reload: suspend () -> LessonBook?): Boolean {
        if (book == null) return projectId == null
        if (projectId == null || book.projectId != projectId) return false
        return book == reload()
    }

    // One hit may include several lines. An ambiguous note contributes NO tie-break
    // in either direction: a warning about a failed method must not be demoted either.
    // Do not strip the warning, reverse the score or change candidate eligibility.
    private val uncertainNote = Regex(
        "[?`'\"“”‘’「」『』<>]|~~~|不|未|勿|无法|无效|无用|无需|无须|无权|别用|别再|别使|别选|别采|禁|莫用|非推荐|拒绝|避免|停用|暂停|废弃|弃用|放弃|" +
            "撤销|撤回|忽略|排除|过期|已删|删除|失效|失败|出错|错误|报错|故障|异常|不可用|" +
            "警告|风险|慎用|慎重|谨慎|取消|反对|告警|有误|有问题|待定|淘汰|备选|疑问|过时|换掉|放下|改成|切至|阻止|改用|改为|替换|取代|回退|回滚|舍弃|切换|转为|换成|" +
            "假如|假设|如果|要是|若|是否|能否|待验证|待确认|计划|可能|尝试|原话|引用|示例|仅供|例如|" +
            "(?<![a-z0-9_])(?:no|not|never|none|dont|cannot|without|avoid|against|instead|skip|stop|" +
            "unverified|obsolete|outdated|discarded|withdrawn|revoked|removed|disabled|unsupported|" +
            "disable|remove|revert(?:ed)?|replace(?:d)?|switch(?:ed)?|rollback|ban(?:ned)?|forbidden|blocked|" +
            "fail(?:s|ed|ure|ing)?|broken|error|wrong|warning|unsafe|pending|if|unless|maybe|might|could|reject(?:ed)?|invalid|bad|cancel(?:led|ed)?|deprecated|disallowed|" +
            "example|quoted?|suppose|consider|try|either|versus|vs)(?![a-z0-9_])"
    )
    // Normalize whitespace only between Han characters when checking split
    // warnings. Do not join unrelated English tokens or change label matching.
    private val splitHan = Regex("(?<=[一-鿿])[\\s\\p{Z}]+(?=[一-鿿])")
    private val beforeMethod = listOf("使用", "采用", "选用", "调用", "通过", "执行", "运行", "启用")
    private val afterMethod = listOf("成功", "验证通过", "通过", "检查", "完成", "可用", "生效")
    private const val separators = ",;:!()[]{}、。"

    // The method grammar permits +, . and - inside identifiers, so a word boundary
    // would count git twice in 'git-lfs'. Compact Chinese only joins known verbs.
    private fun mentions(body: String, label: String): Boolean {
        if (label.isBlank()) return false
        var start = body.indexOf(label)
        while (start >= 0) {
            val end = start + label.length
            val left = start == 0 || body[start - 1].isWhitespace() || body[start - 1] in separators ||
                beforeMethod.any { body.startsWith(it, start - it.length) }
            val right = end == body.length || body[end].isWhitespace() || body[end] in separators ||
                body[end] == '.' && (end + 1 == body.length || body[end + 1].isWhitespace()) ||
                afterMethod.any { body.startsWith(it, end) }
            if (left && right) return true
            start = body.indexOf(label, start + 1)
        }
        return false
    }

    internal fun memoryScore(text: String, scores: Map<String, Int>): Int {
        if (scores.isEmpty() || text.length > 4096) return 0
        val body = key(text)
        if (body.length > 4096) return 0
        val total = scores.entries.sumOf { (label, weight) -> if (mentions(body, label)) weight else 0 }
        if (total == 0 || body.any { it.category == CharCategory.FORMAT || it.isISOControl() && !it.isWhitespace() }) return 0
        return if (uncertainNote.containsMatchIn(splitHan.replace(body, ""))) 0 else total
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

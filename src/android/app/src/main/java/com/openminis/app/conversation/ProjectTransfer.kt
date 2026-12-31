package com.openminis.app.conversation

/** A separate vocabulary for a check, never a new ProjectExperience condition or score. */
internal object ProjectTransfer {
    private const val MIN = 3
    private val inspect = setOf("file_read", "file_glob", "grep_search")
    private val families = mapOf("apk" to "构建apk", "cli" to "运行cli", "test" to "运行测试程序")
    private data class Target(val family: String, val host: String)
    private val topics = buildMap {
        for (family in families.keys) for (host in listOf("arm64", "x86_64")) {
            val failure = if (family == "apk") "host-arch" else "local-exec"
            put("$family $host $failure", Target(family, host))
        }
    }
    private val tagged = Regex("(.+) (t[1-9][0-9]{0,2})")
    private val report = Regex("(arm64|x86_64) *(?:本机|本地) *(构建 *apk|运行 *cli|运行测试程序) *(?:报错|出现) *:? *exec format error")
    private fun target(text: String): Target? {
        if (text.length !in 2..96 || text.any { it.isISOControl() }) return null
        val key = ProjectExperience.topicKey(text.trim().removePrefix("请").removePrefix("帮我").trim())
        topics[key]?.let { return it }
        val (host, action) = report.matchEntire(key)?.destructured ?: return null
        val family = families.entries.singleOrNull { it.value == action.replace(" ", "") } ?: return null
        return Target(family.key, host)
    }

    // Broad forms only veto. Do not let a withdrawn or unresolved identity turn
    // into a literal merely because no active alias expanded in this request.
    private val marker = Regex("(?<![a-z])(?:apk|cli|test)(?![a-z])|测试|命令行|构建|编译|打包|arm64|aarch64|x86.?64|amd64|host.arch|local.exec|exec|可执行|格式错误|本机|本地|运行|程序|format|error|file_glob|file_read|grep_search")
    private fun overlaps(text: String): Boolean {
        val key = ProjectExperience.topicKey(text)
        return tagged.matches(key) || marker.containsMatchIn(key) || marker.containsMatchIn(key.filterNot { it.isWhitespace() })
    }
    private fun aliasConflict(row: Lesson) = row.kind == LessonKind.ALIAS && (overlaps(row.topic) || overlaps(row.value))

    /** Only called for an unbound request with recovery enabled and no prior hint. */
    fun hint(book: LessonBook, text: String, available: Set<String>): String? {
        if (book.ranking != RankingPolicy.FEEDBACK || book.history.size < 4 * MIN ||
            book.history.size != book.approvals.size) return null
        val current = target(text) ?: return null
        if (book.bindingTopics.any(::overlaps) || book.withdrawn.any(::aliasConflict) ||
            book.revokedBindings.any { aliasConflict(it.lesson) }) return null
        val active = ProjectRanking.confirmedIndices(book).toSet()
        val groups = mutableMapOf<String, MutableList<Lesson>>()
        val otherTags = mutableSetOf<String>()
        for ((i, row) in book.history.withIndex()) {
            if (aliasConflict(row)) return null
            if (row.kind != LessonKind.FAIL && row.kind != LessonKind.OK) continue
            val key = ProjectExperience.topicKey(row.topic)
            val taggedTopic = tagged.matchEntire(key)
            val base = taggedTopic?.groupValues?.get(1)?.let(topics::get)
            if (base == null) {
                // Unknown, untagged, synonymous or mixed feedback cannot be
                // silently filtered out. Only disjoint V27 families are exempt.
                val old = ProjectExperience.observation(row.topic) ?: return null
                if (old.conditions.task == ProjectExperience.Task.APK_BUILD) return null
                old.taskId?.let(otherTags::add)
                continue
            }
            if (base.host != current.host || base.family == current.family || row in book.withdrawn ||
                row.value !in inspect || row.value !in available || i !in active || !ProjectLessons.valid(row)) return null
            val approval = book.approvals[i] ?: return null
            if (approval.source != null || approval.trace != null || approval.binding != null) return null
            groups.getOrPut(taggedTopic.groupValues[2]) { mutableListOf() }.add(row)
        }
        val counts = mutableMapOf<String, Int>()
        var direction: Pair<String, String>? = null
        for ((tag, rows) in groups) {
            if (tag in otherTags || rows.size != 2) return null
            val (first, last) = rows
            if (first.kind != LessonKind.FAIL || last.kind != LessonKind.OK || first.value == last.value ||
                ProjectExperience.topicKey(first.topic) != ProjectExperience.topicKey(last.topic)) return null
            val pair = first.value to last.value
            if (direction != null && pair != direction) return null
            direction = pair
            val family = ProjectExperience.topicKey(first.topic).substringBefore(' ')
            counts[family] = counts.getOrDefault(family, 0) + 1
        }
        if (counts.size != 2 || counts.values.any { it < MIN }) return null
        val (a, b) = counts.values.sorted()
        return "Cross-family check (local ${current.host} host, Exec format error): " +
            "2 other task families ($a + $b pairs, ${groups.size} distinct labels, ${groups.size * 2} confirmations) " +
            "show the same failure-then-success feedback pattern. Check the executable format and architecture against " +
            "the actual host, not just the target ABI. Feedback order is not proof of execution or cause and grants no permission."
    }
}

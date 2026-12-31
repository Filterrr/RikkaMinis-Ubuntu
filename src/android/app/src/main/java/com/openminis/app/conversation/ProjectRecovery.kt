package com.openminis.app.conversation

/** A pattern of local approvals, NOT an execution trace. Never cache it: undo,
 * forgetting one side or a single counterexample changes the whole result. */
internal object ProjectRecovery {
    private const val MIN_PAIRS = 3
    private val web = setOf("web_fetch", "http_request", "browser_use")
    private val inspect = setOf("file_read", "file_glob", "grep_search")

    data class Pattern(
        val condition: ProjectExperience.Conditions, val failed: String, val worked: String, val count: Int,
    ) {
        fun describe(): String {
            val check = when (condition.failure) {
                ProjectExperience.Failure.HOST_EXEC_FORMAT -> "Check the host executable format, not just the target ABI."
                ProjectExperience.Failure.SDK_RESOURCE_TABLE -> "Check the resource reader against the SDK table format."
                ProjectExperience.Failure.MISSING_MODULE -> "Check the active interpreter and its module search path."
                ProjectExperience.Failure.STATIC_HTML_EMPTY -> "Check whether rendering is needed; respect login and access limits."
            }
            return "Paired project feedback (${condition.describe()}): across $count distinct task labels, " +
                "users marked “$failed” failed then “$worked” worked (feedback order only; not proof of execution or cause). " +
                "$check Recheck the current failure and permissions before considering either method."
        }
    }

    /** Both endpoints must pass ordinary cross-task voting, including weak exact
     * feedback and contrary untagged evidence. Never pair their aggregate counts. */
    fun find(book: LessonBook, text: String, evidence: Map<String, ProjectRanking.Evidence>): Pattern? {
        if (book.ranking != RankingPolicy.FEEDBACK || evidence.size < 2 ||
            text.length !in 2..96 || text.any { it.isISOControl() } || book.approvals.size != book.history.size) return null
        val target = ProjectExperience.observation(text.trim().removePrefix("请").removePrefix("帮我").trim()) ?: return null
        val allowed = when (target.conditions.task) {
            ProjectExperience.Task.WEB_READ -> web
            ProjectExperience.Task.PYTHON_RUN, ProjectExperience.Task.APK_BUILD -> inspect
        }
        val active = ProjectRanking.confirmedIndices(book).toSet()
        val tasks = mutableMapOf<String, MutableList<Lesson>>()
        for ((index, lesson) in book.history.withIndex()) {
            if (lesson.kind == LessonKind.ORDER) continue
            val observed = ProjectExperience.observation(lesson.topic)
            if (observed == null) {
                if (ProjectExperience.couldOverlap(lesson.topic, target.conditions)) return null
                continue
            }
            if (observed.conditions != target.conditions) continue
            // Never let filtering drop an ambiguous third outcome from a pair.
            val approval = book.approvals[index] ?: return null
            if (index !in active || approval.trace != null || approval.source != null || approval.binding != null ||
                lesson.kind == LessonKind.ALIAS || lesson in book.withdrawn) return null
            val tag = observed.taskId ?: continue // vetoes in evidence(), no untagged support
            if (target.taskId == tag || lesson.value !in allowed) return null
            tasks.getOrPut(tag) { mutableListOf() }.add(lesson)
        }
        if (tasks.size < MIN_PAIRS) return null
        // Only one unambiguous pair per tag; interleaving different tasks is fine.
        val pairs = tasks.values.map { rows ->
            if (rows.size != 2 || rows[0].kind != LessonKind.FAIL || rows[1].kind != LessonKind.OK) return null
            rows[0].value to rows[1].value
        }
        val (failed, worked) = pairs.distinct().singleOrNull() ?: return null
        val negative = evidence[failed] ?: return null
        val positive = evidence[worked] ?: return null
        if (failed == worked || negative.balance != -tasks.size || positive.balance != tasks.size ||
            negative.taskCount != tasks.size || positive.taskCount != tasks.size) return null
        return Pattern(target.conditions, failed, worked, tasks.size)
    }
}

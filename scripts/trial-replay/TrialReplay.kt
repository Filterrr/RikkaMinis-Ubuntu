package com.openminis.app.conversation

import com.openminis.app.conversation.ProjectTrial.Outcome
import com.openminis.app.conversation.RankingPolicy.*
import com.openminis.app.data.repository.MemoryRepository
import java.io.File
import java.nio.file.Files

private const val HEADER = "pair,arm,ambiguous,asked,answered,corrected,has_target,hit,first_text_ms"
private data class Task(val pair: Int, val ambiguous: Boolean, val query: String, val fixture: String,
                        val target: String, val baseline: String, val feedback: String)

private fun tasks(): List<Task> {
    val lines = File("tasks.tsv").readLines()
    check(lines.first() == "pair\tambiguous\tquery\tfixture\ttarget\tbaseline\tfeedback")
    check(lines.size == 41)
    return lines.drop(1).mapIndexed { index, line ->
        val c = line.split('\t')
        check(c.size == 7 && c[0].toInt() == index + 1 && c[1] == if (index < 30) "0" else "1")
        check(c[3] in setOf("boost", "penalty", "weak", "offtopic"))
        Task(index + 1, c[1] == "1", c[2], c[3], c[4].takeUnless { it == "-" }.orEmpty(), c[5], c[6])
    }
}

// Snapshot values only. No authorization, persistence, or lesson commands.
private class Corpus(val root: File, val task: Task) {
    val id = "sample${task.pair}"
    private val other = "control${task.pair}"
    private val negative = task.fixture == "penalty"
    val active = negative || task.fixture == "boost"
    private val sample = Lesson(if (negative) LessonKind.FAIL else LessonKind.OK,
        if (task.fixture == "offtopic") "拍照" else task.query, "marked")
    private val count = if (task.fixture == "weak") 2 else 3
    private val snapshot = LessonBook(id, history = List(count) { sample }, approvals = List(count) { i ->
        LessonApproval("00000000-0000-4000-8000-${(task.pair * 10 + i).toString().padStart(12, '0')}")
    })

    init {
        fun seed(project: String, log: String) = ProjectMemorySpace.access(root, project) { dir ->
            File(dir, "2026-01-01.md").writeText(log)
        }
        seed(id, (1..13).joinToString("") { i ->
            val label = if ((i == 1) != negative) "marked" else "neutral"
            "<!-- 2026-01-01 ${i.toString().padStart(2, '0')}:00:00 -->\n${task.query} $label ITEM${100 + i}\n"
        })
        seed(other, "${task.query} OTHER_ONLY\n")
    }

    private fun read(book: LessonBook, query: String = task.query, compare: ((Boolean) -> Unit)? = null): String? {
        val scores = ProjectRanking.scores(book, query)
        val policy = ProjectRecallPolicy(book)
        return ProjectMemorySpace.access(root, book.projectId) { dir ->
            MemoryRepository(root).inProject(dir).loadTaskDailyMemoryFragment(query,
                tieScore = if (scores.isEmpty()) null else { text -> ProjectRanking.memoryScore(text, scores) },
                applyFeedback = book.ranking == FEEDBACK, onComparison = compare,
                excludeDaily = policy::excludes, canonical = policy.canonical(query))
        }
    }

    fun recall(arm: RankingPolicy): String {
        var changed = false
        val text = checkNotNull(read(snapshot.copy(ranking = arm)) { changed = it })
        check("OTHER_ONLY" !in text && "ITEM113" in text)
        check(changed == (active && arm != BASELINE)) { "comparison ${task.pair}/$arm" }
        return text
    }

    fun verify(base: String, feedback: String) {
        check(("ITEM101" in feedback) == active && "ITEM101" !in base)
        check((base != feedback) == active)
        check(recall(SHADOW) == base && recall(BASELINE) == base)
        val expired = snapshot.copy(ranking = FEEDBACK, revokedIds = setOf(snapshot.approvals.first()!!.confirmationId))
        check(ProjectRanking.scores(expired, task.query).isEmpty() && read(expired) == base)
        val control = checkNotNull(read(LessonBook(other, ranking = FEEDBACK)))
        check("OTHER_ONLY" in control && "ITEM" !in control)
        check(read(snapshot.copy(ranking = FEEDBACK), "旅行相册") == null)
    }
}

private class Replay {
    private var now = 0L
    private val trial = ProjectTrial { now }

    fun rejected() {
        val scope = TurnScope("session", "negative", 1L)
        val other = scope.copy(projectId = "elsewhere")
        for (reason in listOf("project", "queue", "expiry")) {
            check(trial.arm(scope, 999, BASELINE, false, ""))
            val ticket = checkNotNull(trial.submit(scope, now, 1L))
            trial.bind(ticket, scope, scope, false, "message")
            trial.request(ticket, scope, "message", 1L, BASELINE, null)
            if (reason == "expiry") now += 1_800_001L
            trial.request(ticket, if (reason == "project") other else scope, "message",
                if (reason == "queue") 2L else 1L, BASELINE, null)
            trial.acceptedBody(ticket, now)
            trial.finish(ticket, scope, 1L, true)
            for (result in Outcome.values()) check(trial.csv(ticket, scope, result) == null)
            // No clear here: the next arm must succeed without assistance.
        }
    }

    fun run(corpus: Corpus, arm: RankingPolicy): Pair<String, String> {
        val task = corpus.task
        val scope = TurnScope("session", corpus.id, 1L)
        check(trial.arm(scope, task.pair, arm, task.ambiguous, task.target))
        val ticket = checkNotNull(trial.submit(scope, now, 1L))
        trial.bind(ticket, scope, scope, false, "message")
        val fragment = corpus.recall(arm)
        val script = if (arm == BASELINE) task.baseline else task.feedback
        check(Regex("(R[0-9]+\\+)*[ACQTF][0-9]+").matches(script))
        var outcome = Outcome.UNANSWERED
        for (event in script.split('+')) {
            trial.request(ticket, scope, "message", 1L, arm, fragment)
            now += event.drop(1).toLong()
            when (event.first()) {
                'R' -> continue // discarded provider attempt: never call acceptedBody
                'Q' -> { trial.question(ticket); outcome = Outcome.QUESTION }
                'A', 'C' -> {
                    trial.acceptedBody(ticket, now)
                    outcome = if (event.first() == 'A') Outcome.ANSWER else Outcome.CORRECTION
                }
                'F' -> trial.acceptedBody(ticket, now) // partial body, then failure
                'T' -> Unit // tool result only; no body
            }
        }
        val clean = outcome == Outcome.ANSWER || outcome == Outcome.CORRECTION
        trial.finish(ticket, scope, 1L, clean)
        if (!clean) check(trial.csv(ticket, scope, Outcome.ANSWER) == null)
        val row = checkNotNull(trial.csv(ticket, scope, outcome))
        trial.clear()
        check(trial.csv(ticket, scope, outcome) == null)
        return fragment to row
    }
}

fun main() {
    val root = Files.createTempDirectory("synthetic-").toFile()
    val rows = mutableListOf<String>()
    try {
        val replay = Replay()
        replay.rejected()
        for (task in tasks()) {
            val corpus = Corpus(root, task)
            val order = if (task.pair % 2 == 1) listOf(BASELINE, FEEDBACK) else listOf(FEEDBACK, BASELINE)
            val fragments = order.associateWith { arm ->
                val (text, row) = replay.run(corpus, arm)
                rows.add(row)
                text
            }
            corpus.verify(fragments.getValue(BASELINE), fragments.getValue(FEEDBACK))
        }
    } finally {
        check(root.deleteRecursively())
    }
    println(HEADER)
    rows.forEach(::println)
}

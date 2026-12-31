package com.openminis.app.conversation

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Uses the real /learn management route and project-private file, not a mocked switch. */
class ProjectRankingRollbackTest {
    private val root = Files.createTempDirectory("project-ranking-rollback").toFile()
    private var input = ProjectInput(TurnScope("chat", "A", 1), 1, "/learn", false, true, false, false)
    private val actions = ProjectActions({ root }, { input }, { it.scope.projectId })
    private fun read(project: String = "A") = ProjectLessons.read(root, project)
    private suspend fun show(): ProjectDialog.Lessons =
        (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun shadowOptInAndRollbackKeepSameCandidateSetAndLearnedHistory() = runBlocking {
        val candidates = listOf("本机打包", "固定技能", "分支构建")
        val lesson = Lesson(LessonKind.OK, "构建", "分支构建")
        repeat(4) { assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(lesson))) }
        val history = read().history
        assertFalse(history.isEmpty())
        fun ranking(project: String = "A") = ProjectRanking.reorder(candidates, read(project), "构建",
            label = { it }, fixed = { it == "固定技能" })
        assertEquals(RankingPolicy.BASELINE, read().ranking)
        assertEquals(candidates, ranking().visible)
        val shadow = show()
        assertEquals(RankingPolicy.BASELINE, read().ranking) // opening the prompt doesn't enable anything
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(shadow, ProjectLessons.Change.Rank(RankingPolicy.SHADOW)))
        assertEquals(candidates, ranking().visible)
        assertTrue(ranking().compared)
        assertTrue(ranking().changed)
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(show(), ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK)))
        val trial = ranking().visible
        assertEquals("分支构建", trial.first())
        assertEquals("固定技能", trial[1])
        assertEquals(candidates.toSet(), trial.toSet())
        assertEquals(candidates, ranking("B").visible)
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(show(), ProjectLessons.Change.Rank(RankingPolicy.BASELINE)))
        assertEquals(candidates, ranking().visible)
        assertEquals(history, read().history)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(shadow, ProjectLessons.Change.Rank(RankingPolicy.SHADOW)))
    }

    @Test fun analogousFeedbackIsScopedReversibleAndShadowDoesNotChangeThePrompt() {
        val problem = "ARM64 本地构建 APK 失败"
        val query = "aarch64 本机编译 APK 报错"
        val lesson = Lesson(LessonKind.OK, problem, "分支构建")
        repeat(3) { assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(lesson))) }
        val shadow = read().copy(ranking = RankingPolicy.SHADOW)
        val trial = shadow.copy(ranking = RankingPolicy.FEEDBACK)
        val candidates = listOf("本机打包", "分支构建")
        fun rank(book: LessonBook, text: String = query) = ProjectRanking.reorder(candidates, book, text, { it })
        assertFalse(rank(read()).compared)
        assertTrue(rank(shadow).changed)
        assertEquals(candidates, rank(shadow).visible)
        assertNull(shadow.hint(query, emptySet()))
        assertTrue(trial.hint(query, emptySet())!!.contains("3 confirmations"))
        assertEquals(candidates.reversed(), rank(trial).visible)
        assertFalse(rank(read("B").copy(ranking = RankingPolicy.FEEDBACK)).compared)
        for (other in listOf("x86_64 本地构建 APK 失败", "ARM64 本地安装 APK 失败", "ARM64 本机打包 APK", "ARM64 远程构建 APK 失败", "ARM64 本机编译 APK 没有失败", "不要 ARM64 本机编译 APK 报错")) {
            assertFalse(other, rank(trial, other).compared)
            assertNull(other, trial.hint(other, emptySet()))
        }
        assertFalse(rank(trial.copy(approvals = List(3) { trial.approvals[0] })).compared)
        assertFalse(rank(trial.withdraw { it == 0 }).compared)
        val conflict = lesson.copy(kind = LessonKind.FAIL)
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(conflict)))
        assertFalse(rank(read().copy(ranking = RankingPolicy.FEEDBACK)).compared)
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Undo))
        assertTrue(rank(read().copy(ranking = RankingPolicy.FEEDBACK)).changed)
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(conflict.copy(topic = query))))
        assertFalse(rank(read().copy(ranking = RankingPolicy.FEEDBACK)).compared)
    }

    @Test fun negativeAnalogyDoesNotPromoteFailedMethodOrInventAlternatives() {
        val avoid = Lesson(LessonKind.FAIL, "x86_64 本机打包 APK 失败", "本地重试")
        repeat(3) { assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(avoid))) }
        val book = read().copy(ranking = RankingPolicy.FEEDBACK)
        val query = "amd64 本地编译 APK 报错"
        assertEquals(mapOf("本地重试" to -3), ProjectRanking.scores(book, query))
        assertTrue(book.hint(query, emptySet())!!.contains("failed"))
        assertEquals(listOf("原有方案", "本地重试"), ProjectRanking.reorder(listOf("本地重试", "原有方案"), book, query, { it }).visible)
    }

    @Test fun exactTopicNeedsIndependentActiveApprovalsToo() {
        val lesson = Lesson(LessonKind.OK, "构建", "分支构建")
        repeat(3) { assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(lesson))) }
        val book = read().copy(ranking = RankingPolicy.FEEDBACK)
        assertEquals(mapOf("分支构建" to 3), ProjectRanking.scores(book, "构建"))
        assertTrue(ProjectRanking.scores(book.copy(approvals = List(3) { null }), "构建").isEmpty())
        assertTrue(ProjectRanking.scores(book.copy(approvals = List(3) { book.approvals[0] }), "构建").isEmpty())
        assertTrue(ProjectRanking.scores(book.copy(revokedIds = setOf(book.approvals[0]!!.confirmationId)), "构建").isEmpty())
        val source = LessonSource("origin", "row")
        val sourced = book.copy(approvals = book.approvals.map { it!!.copy(source = source) }, revokedSources = setOf(source))
        assertTrue(ProjectRanking.scores(sourced, "构建").isEmpty())
    }

    @Test fun duplicateApprovalCannotVoteForOneOfItsConflictingRows() {
        val ok = Lesson(LessonKind.OK, "构建", "分支构建")
        repeat(4) { assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(ok))) }
        val book = read().copy(ranking = RankingPolicy.FEEDBACK)
        val approvals = book.approvals.toMutableList().apply { this[3] = this[0] }
        // Neither row of the ambiguous repeated id counts; only two independent
        // confirmations remain, below the activation threshold.
        assertTrue(ProjectRanking.scores(book.copy(approvals = approvals), "构建").isEmpty())
    }

    @Test fun rejectsOldProjectOrMemoryToggleDuringTrialConsent() = runBlocking {
        val dialog = show()
        input = input.copy(scope = input.scope.copy(projectId = "B", bindingRevision = 2))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(dialog, ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK)))
        assertEquals(RankingPolicy.BASELINE, read().ranking)
        assertEquals(RankingPolicy.BASELINE, read("B").ranking)
        input = dialog.input.copy(memoryOn = false)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(dialog, ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK)))
    }

    @Test fun methodMentionIsNotEvidenceOfUse() {
        val method = "github-ops"
        val unsafe = listOf("禁止使用 $method", "不要再使用$method", "不用 $method", "从 $method 改为其他方案",
            "未验证 $method", "$method 暂停使用", "$method 已失效", "是否使用 $method", "假设采用 $method",
            "原话是「使用 $method」", "建议：不要用 $method", "$method\n已弃用", "avoid $method", "do NOT use $method",
            "never use $method", "$method was disabled", "if we use $method", "$method failed", "replace $method",
            "instead of $method", "`$method`", "> use $method", "use $method?", "use $method\u200b", "do\u200bn't use $method",
            "不  使 用 $method", "NO\t$method", "use $method\nnot recommended", "使用 $method，后来撤销", "应避免 $method", "别 使用 $method", "停 用 $method",
            "应 替 换 $method", "构建 $method 已 撤 回", "use $method\u0000", "ＩＦ use $method", "x".repeat(4096) + " $method")
        for (weight in listOf(-3, 3)) for (text in unsafe) {
            assertEquals(text, 0, ProjectRanking.memoryScore(text, mapOf(method to weight)))
        }
    }

    @Test fun methodIdentifiersAreWholeAndNotPathsOrPrefixes() {
        for ((label, larger) in listOf("git" to "git-lfs", "git" to "x.git", "git" to "git++", "git" to "git/child",
            "git" to "/bin/git", "git" to "git_v2", "git" to "git2", "git" to "gitα", "git" to "git\u0301",
            "git" to "git－fast", "c++" to "c+++", "go" to "go.dev", "分支构建" to "多分支构建",
            "分支构建" to "分支构建器", "打包" to "自动打包", "file_read" to "file_read-v2")) {
            assertEquals(larger, 0, ProjectRanking.memoryScore("使用 $larger", mapOf(label to 3)))
        }
    }

    @Test fun normalMethodNotesStillContributeAtMostOncePerLabel() {
        val scores = mapOf("git" to -3, "git-lfs" to 4, "分支构建" to 3, "c++" to 5, "file_read" to 6)
        for ((body, expected) in listOf("use git-lfs" to 4, "使用分支构建" to 3, "分支构建成功" to 3,
            "构建 分支构建" to 3, "use GIT" to -3, "use ＧＩＴ－ＬＦＳ" to 4, "use c++" to 5,
            "use file_read, file_read" to 6, "使用file_read检查" to 6, "use git-lfs and c++" to 9,
            "发布 git-lfs 验证通过" to 4, "识别 git-lfs 成功" to 4, "无损使用 git-lfs" to 4, "构建失败后使用 git-lfs 成功" to 0)) {
            assertEquals(body, expected, ProjectRanking.memoryScore(body, scores))
        }
    }

    @Test fun persistedVotesDoNotPromoteBansOrSuppressWarningsAndUndoRestoresOrder() {
        val method = "github-ops"
        val repo = ProjectMemorySpace.access(root, "A") { dir ->
            java.io.File(dir, "2026-01-01.md").writeText((1..13).joinToString("") { i ->
                val label = when (i) { 1 -> "禁止使用 $method"; 2 -> "采用 $method"; 3 -> "$method 已失败"; else -> "其他" }
                "<!-- 2026-01-01 ${i.toString().padStart(2,'0')}:00:00 -->\n构建 $label ITEM${100+i}\n"
            })
            com.openminis.app.data.repository.MemoryRepository(root).inProject(dir)
        }
        fun change(action: ProjectLessons.Change) = assertTrue(ProjectLessons.change(root, "A", read(), action))
        fun recall(): String {
            val book = read()
            val scores = ProjectRanking.scores(book, "构建")
            return checkNotNull(repo.loadTaskDailyMemoryFragment("构建",
                tieScore = if (scores.isEmpty()) null else { text -> ProjectRanking.memoryScore(text, scores) },
                applyFeedback = book.ranking == RankingPolicy.FEEDBACK))
        }
        val base = recall()
        assertTrue("ITEM101" !in base && "ITEM102" in base && "ITEM103" in base)
        for (kind in listOf(LessonKind.OK, LessonKind.FAIL)) {
            val item = Lesson(kind, "构建", method)
            repeat(3) { change(ProjectLessons.Change.Add(item)) }
            change(ProjectLessons.Change.Rank(RankingPolicy.SHADOW))
            assertEquals(base, recall())
            change(ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK))
            val trial = recall()
            assertTrue("ITEM113" in trial && "ITEM103" in trial)
            if (kind == LessonKind.OK) {
                assertTrue("ITEM101" !in trial && trial.indexOf("ITEM102") < trial.indexOf("ITEM113"))
            } else assertTrue("ITEM102" !in trial && "ITEM101" in trial)
            change(ProjectLessons.Change.Undo)
            assertEquals(base, recall())
            change(ProjectLessons.Change.Forget(item))
            assertEquals(base, recall())
        }
    }
}

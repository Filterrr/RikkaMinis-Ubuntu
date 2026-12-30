package com.openminis.app.conversation

import com.openminis.app.data.model.LLMMessage
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProjectFeedbackIsolationTest {
    private val root = Files.createTempDirectory("feedback-isolation-dev").toFile()
    private fun read() = ProjectLessons.read(root, "A")
    private fun add(item: Lesson) = assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(item)))
    private val good = Lesson(LessonKind.OK, "打包", "远端构建")
    private val scope = TurnScope("chat", "A", 1)
    @After fun cleanup() { root.deleteRecursively() }

    private fun request(book: LessonBook, text: String = "打包", services: Set<String> = emptySet()): String {
        val row = LLMMessage(role = LLMMessage.Role.USER, content = text, dbMessageId = "row")
        return CommittedTurn("row", StoredTurnIntent(false, projectId = "A"), scope)
            .forRequest(listOf(row), scope, lessons = book, available = services).single().content
    }

    @Test fun baselineAndShadowKeepExactFeedbackOutOfFullRequest() {
        repeat(3) { add(good) }
        val base = read()
        assertEquals("打包", request(base))
        assertEquals("打包", request(base.copy(ranking = RankingPolicy.SHADOW)))
        val feedback = base.copy(ranking = RankingPolicy.FEEDBACK)
        val hint = request(feedback)
        assertTrue(hint, "Prior feedback on" in hint && "3 worked, 0 failed" in hint)
        assertTrue(hint, "independent active user approvals" in hint)
    }

    @Test fun exactHintsAndRankingRequireIdenticalIndependentThreshold() {
        for (n in 0..3) {
            val book = read().copy(ranking = RankingPolicy.FEEDBACK)
            assertEquals(n >= 3, ProjectRanking.scores(book, "打包").isNotEmpty())
            assertEquals(n >= 3, "Prior feedback on" in request(book))
            if (n < 3) add(good)
        }
        val book = read().copy(ranking = RankingPolicy.FEEDBACK)
        val source = LessonSource("source", "message")
        val bad = listOf(book.copy(approvals = List(3) { null }),
            book.copy(approvals = List(3) { book.approvals[0] }),
            book.copy(revokedIds = setOf(book.approvals[0]!!.confirmationId)),
            book.copy(approvals = book.approvals.map { it!!.copy(source = source) }, revokedSources = setOf(source)))
        for (candidate in bad) {
            assertTrue(ProjectRanking.scores(candidate, "打包").isEmpty())
            assertFalse(request(candidate).contains("Prior feedback on"))
        }
    }

    @Test fun aliasPersistsAcrossAllModesButEffectRecommendationDoesNot() {
        add(Lesson(LessonKind.ALIAS, "出包", "打包")); repeat(3) { add(good) }
        for (mode in RankingPolicy.entries) {
            val out = request(read().copy(ranking = mode), "出包")
            assertTrue(out, "Project meaning" in out && "打包" in out)
            assertEquals(out, mode == RankingPolicy.FEEDBACK, "Prior feedback on" in out)
        }
    }

    @Test fun tiesCannotBecomeMethodAdviceButMixedIndependentEvidenceMay() {
        repeat(3) { add(good) }; repeat(3) { add(good.copy(kind = LessonKind.FAIL)) }
        var book = read().copy(ranking = RankingPolicy.FEEDBACK)
        assertTrue(ProjectRanking.scores(book, "打包").isEmpty())
        assertFalse(request(book).contains("Prior feedback on"))
        add(good.copy(kind = LessonKind.FAIL)); book = read().copy(ranking = RankingPolicy.FEEDBACK)
        assertEquals(mapOf("远端构建" to -1), ProjectRanking.scores(book, "打包"))
        assertTrue(request(book).contains("3 worked, 4 failed"))
    }

    @Test fun realManagementRollbackStopsAllAdaptiveHintsWithoutErasingHistory() = runBlocking {
        val item = Lesson(LessonKind.ALIAS, "查站点", "读取网页")
        add(item)
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Stats(true)))
        val stamp = read().consent!!
        repeat(3) { for (tool in ProjectLessons.services) assertTrue(ProjectLessons.observe(root, "A", stamp, tool, tool == "web_fetch")) }
        val saved = read()
        var input = ProjectInput(scope, 1, "/learn", false, true, false, false)
        val actions = ProjectActions({ root }, { input }, { "A" })
        suspend fun switch(policy: RankingPolicy) {
            val dialog = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
            assertEquals(ProjectResult.Notice.LEARNED, actions.learn(dialog, ProjectLessons.Change.Rank(policy)))
            input = input.copy(revision = input.revision + 1)
        }
        val services = ProjectLessons.services.toSet()
        for (mode in listOf(RankingPolicy.SHADOW, RankingPolicy.FEEDBACK, RankingPolicy.BASELINE, RankingPolicy.FEEDBACK)) {
            switch(mode)
            val book = read()
            assertEquals(saved.history, book.history); assertEquals(saved.samples, book.samples); assertEquals(stamp, book.consent)
            val out = request(book, "读取网页", services)
            assertEquals(out, mode == RankingPolicy.FEEDBACK, "better historical success score" in out)
        }
    }

    @Test fun noFeedbackWritesOrModeChangesComeFromRequestConstruction() {
        repeat(3) { add(good) }
        val book = read()
        repeat(3) { request(book.copy(ranking = RankingPolicy.FEEDBACK)) }
        assertEquals(book, read())
        val another = book.copy(projectId = "B", ranking = RankingPolicy.FEEDBACK)
        assertEquals("打包", request(another))
    }
}

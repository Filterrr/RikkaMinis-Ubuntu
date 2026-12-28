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

    @Test fun rejectsOldProjectOrMemoryToggleDuringTrialConsent() = runBlocking {
        val dialog = show()
        input = input.copy(scope = input.scope.copy(projectId = "B", bindingRevision = 2))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(dialog, ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK)))
        assertEquals(RankingPolicy.BASELINE, read().ranking)
        assertEquals(RankingPolicy.BASELINE, read("B").ranking)
        input = dialog.input.copy(memoryOn = false)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(dialog, ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK)))
    }
}

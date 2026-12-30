package com.openminis.app.data.repository

import com.openminis.app.conversation.*
import com.openminis.app.tools.MemoryTools
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Real composer confirmation -> local lesson store -> real tools and automatic daily recall. */
class ProjectMeaningRecallTest {
    private val root = Files.createTempDirectory("meaning-recall").toFile()
    private val global = MemoryRepository(root.resolve("legacy"))
    private var input = ProjectInput(TurnScope("chat", "A", 1), 1, "/learn", false, true, false, false)
    private val actions = ProjectActions({ root }, { input }, { it.scope.projectId })
    private val query = "晨间复盘"
    private val middle = "行情看板"
    private val terminal = "原始账本"
    private val oldEvidence = "$terminal 的归档编号是 ZX41。"
    private val newEvidence = "风险报告 的归档编号是 QV72。"
    private val decoy = "原始账册 的归档编号是 WRONG55。"
    private fun read() = ProjectLessons.read(root, "A")
    private suspend fun proposal(topic: String, value: String): ProjectDialog.Lessons {
        input = input.copy(revision = input.revision + 1, text = "/learn alias $topic = $value")
        return (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
    }
    private suspend fun confirm(topic: String, value: String) {
        val d = proposal(topic, value)
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson)))
    }
    private fun put(project: String) = ProjectMemorySpace.access(root, project) { dir ->
        global.inProject(dir).saveFile("2026-12-30.md", entry("09", oldEvidence) + entry("10", decoy) + entry("11", newEvidence))
    }
    private fun entry(hour: String, body: String) = "<!-- 2026-12-30 $hour:00:00 -->\n$body\n\n"
    private fun recalled(project: String = "A", manual: Boolean, request: String = query): String? =
        ProjectMemorySpace.access(root, project) { dir ->
            val repo = global.inProject(dir)
            val policy = ProjectLessons.recallPolicy(dir, project)
            if (manual) {
                val result = MemoryTools.executeMemoryGet(JSONObject().put("keywords", request).put("scope", "daily").toString(),
                    repo, policy::excludes, policy::canonical)
                assertTrue(result.output, result.success)
                result.output
            } else repo.loadTaskDailyMemoryFragment(request, excludeDaily = policy::excludes, canonical = policy.canonical(request))
        }
    private fun assertOriginal(wanted: String, unwanted: String) {
        for (manual in listOf(false, true)) {
            val out = recalled(manual = manual)!!
            assertTrue(out, wanted in out)
            assertFalse(out, unwanted in out || decoy in out)
            assertFalse(out, "Project meaning" in out || "User-confirmed project meaning" in out)
        }
    }
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun onlyExplicitTwoAndThreeHopConfirmationsReachOriginalTerminalEvidence() = runBlocking {
        put("A"); put("B")
        input = input.copy(revision = input.revision + 1, text = "我说的${query}是指$middle")
        val d = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
        assertNull(recalled(manual = false))
        assertFalse(recalled(manual = true).orEmpty().contains(oldEvidence))
        assertEquals(ProjectResult.Send(), actions.once(d))
        assertNull(recalled(manual = false))
        confirm(query, middle)
        val second = proposal(middle, terminal)
        assertFalse(recalled(manual = true).orEmpty().contains(oldEvidence))
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(second, ProjectLessons.Change.Add(second.proposal!!.lesson)))
        assertOriginal(oldEvidence, newEvidence)
        assertNull(recalled("B", manual = false))
        assertFalse(recalled("B", manual = true).orEmpty().contains(oldEvidence))
        // A third separately approved link changes both read paths, not the original evidence.
        confirm(terminal, "风险报告")
        assertOriginal(newEvidence, oldEvidence)
        assertTrue(read().hint(query, emptySet())!!.contains("“风险报告”"))
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Undo))
        assertOriginal(oldEvidence, newEvidence)
    }

    @Test fun terminalSupersessionWithdrawalAndUndoAreConsistentAcrossBothRecallPaths() = runBlocking {
        put("A")
        confirm(query, middle); confirm(middle, terminal)
        assertOriginal(oldEvidence, newEvidence)
        confirm(middle, "风险报告")
        assertOriginal(newEvidence, oldEvidence)
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Undo))
        assertOriginal(oldEvidence, newEvidence)
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Forget(Lesson(LessonKind.ALIAS, middle, terminal))))
        assertNull(read().hint(query, emptySet()))
        assertNull(recalled(manual = false))
        val manual = recalled(manual = true).orEmpty()
        assertFalse(manual, oldEvidence in manual || newEvidence in manual || decoy in manual)
    }

    @Test fun baselineShadowAndNewSessionKeepManualLiteralMeaningsButNoMethodAdvice() = runBlocking {
        put("A")
        confirm(query, middle); confirm(middle, terminal)
        repeat(3) {
            assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(Lesson(LessonKind.OK, query, "Branch build"))))
        }
        input = input.copy(scope = TurnScope("another-session", "A", 2))
        for (rank in listOf(RankingPolicy.BASELINE, RankingPolicy.SHADOW)) {
            assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Rank(rank)))
            assertOriginal(oldEvidence, newEvidence)
            val hint = read().hint(query, emptySet())!!
            assertTrue(hint, terminal in hint)
            assertFalse(hint, "Branch build" in hint || "Prior feedback" in hint)
        }
    }
}

package com.openminis.app.data.repository

import com.openminis.app.conversation.ProjectActions
import com.openminis.app.conversation.ProjectDialog
import com.openminis.app.conversation.ProjectInput
import com.openminis.app.conversation.ProjectLessons
import com.openminis.app.conversation.ProjectMemorySpace
import com.openminis.app.conversation.ProjectResult
import com.openminis.app.conversation.TurnScope
import com.openminis.app.tools.MemoryTools
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class TaskMemoryV5Test {
    private val root = Files.createTempDirectory("task-memory-v5").toFile()
    private val global = MemoryRepository(root)
    private val dir = root.resolve("A")
    private val repo = global.inProject(dir)
    private fun log(time: String, text: String) = "<!-- 2026-12-28 $time:00:00 -->\n$text\n\n"
    private fun put(text: String) = dir.resolve("2026-12-28.md").writeText(text)
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun sameProjectOnlyAndGenericFollowUpDoesNotInject() {
        put(log("09", "构建历史：ARM64 模块") + log("10", "旅行相册照片"))
        root.resolve("2026-12-28.md").writeText("构建 unbound")
        global.inProject(root.resolve("B")).writeMemory("构建 interloper")
        dir.resolve("MEMORY-ROLLUP.md").writeText("构建 derived")
        val result = repo.loadTaskDailyMemoryFragment("请帮我查一下构建")!!
        assertTrue(result.contains("ARM64"))
        for (word in listOf("旅行", "unbound", "interloper", "derived")) assertFalse(result.contains(word))
        for (generic in listOf("接着上次会话，开干", "继续开干", "continue", "/learn", "go on"))
            assertNull(generic, repo.loadTaskDailyMemoryFragment(generic))
    }

    @Test fun withdrawalUsesEntireEntryBeforeRankingOrClipping() {
        put(log("09", "构建 retired\n" + "旁注\n".repeat(20) + "withdrawn") + log("10", "构建 survives"))
        global.saveGlobalMd("构建 withdrawn global-canonical")
        val excluded: (String) -> Boolean = { "withdrawn" in it }
        assertFalse(repo.loadTaskDailyMemoryFragment("构建", excludeDaily = excluded)!!.contains("retired"))
        for (query in listOf("构建", "")) {
            val output = repo.getMemory(query, "all", excluded)
            assertFalse(output.contains("retired"))
            assertTrue(output.contains("survives"))
            assertTrue(output.contains("global-canonical"))
        }
        assertTrue(repo.readFile("2026-12-28.md").contains("retired"))
    }

    @Test fun shadowKeepsOrderAndTrialOnlyBreaksEqualRelevanceTies() {
        put(log("09", "构建 分支构建") + log("10", "构建 本机打包"))
        val baseline = repo.loadTaskDailyMemoryFragment("构建")!!
        assertTrue(baseline.indexOf("本机打包") < baseline.indexOf("分支构建"))
        val score: (String) -> Int = { if ("分支构建" in it) 5 else 0 }
        var compared: Boolean? = null
        assertEquals(baseline, repo.loadTaskDailyMemoryFragment("构建", tieScore = score, onComparison = { compared = it }))
        assertEquals(true, compared)
        val trial = repo.loadTaskDailyMemoryFragment("构建", tieScore = score, applyFeedback = true)!!
        assertTrue(trial.indexOf("分支构建") < trial.indexOf("本机打包"))
        val boostSynonym: (String) -> Int = { if ("远程方案" in it) 5 else 0 }
        put(log("09", "编译 远程方案") + log("10", "构建 本机推荐"))
        assertFalse(repo.loadTaskDailyMemoryFragment("构建", tieScore = boostSynonym, applyFeedback = true)!!.contains("远程方案"))
    }

    @Test fun staleFeedbackCannotHideTheBestSurvivingWindowOrFalselyReportAChange() {
        put(log("13", "构建 withdrawn") + log("12", "构建 current\nkeep this line") +
            log("11", "构建 previous\nold detail"))
        val file = listOf("day.md" to dir.resolve("2026-12-28.md"))
        val exclude: (String) -> Boolean = { "withdrawn" in it }
        val baseline = MemoryRecall.search(file, "构建", 3, 200, exclude)
        assertTrue(baseline.contains("keep this line"))
        for (enabled in listOf(false, true)) {
            val comparisons = mutableListOf<Boolean>()
            val output = MemoryRecall.search(file, "构建", 3, 200, exclude,
                tieScore = { assertFalse("withdrawn" in it); if ("current" in it) -3 else 0 },
                applyFeedback = enabled, onComparison = { comparisons.add(it) })
            assertEquals(baseline, output)
            assertEquals(listOf(false), comparisons)
        }
    }

    @Test fun exactUtf8BudgetIncludesSeparatorsLabelsAndTruncationReserve() {
        val newest = "构建 最新𠀀"
        val older = "编写构建 旧"
        put(log("10", older) + log("11", newest))
        val file = listOf("日志.md" to dir.resolve("2026-12-28.md"))
        val promoted = "[日志.md]\n$older\n\n[日志.md]\n$newest"
        val boundary = (promoted + "\n[Truncated search output.]").toByteArray().size
        val boost: (String) -> Int = { if ("旧" in it) 3 else 0 }
        for (bytes in 0 until boundary) {
            val baseline = MemoryRecall.search(file, "构建", 12, bytes)
            val trial = MemoryRecall.search(file, "构建", 12, bytes, tieScore = boost, applyFeedback = true)
            assertEquals("byte budget $bytes", baseline, trial)
            assertTrue(trial.toByteArray().size <= bytes)
            assertFalse(trial.contains('\uFFFD'))
        }
        assertEquals(promoted, MemoryRecall.search(file, "构建", 12, boundary, tieScore = boost, applyFeedback = true))
    }

    @Test fun pinnedLeaderStillAllowsUsefulFeedbackInRemainingSpace() {
        put(log("09", "构建 bestOld") + log("10", "构建 otherOld") + log("11", "构建 current"))
        val file = listOf("day.md" to dir.resolve("2026-12-28.md"))
        val boost: (String) -> Int = { when {
            "bestOld" in it -> 4
            "otherOld" in it -> 3
            else -> 0
        } }
        val baseline = MemoryRecall.search(file, "构建", 2, 400)
        var changed: Boolean? = null
        val shadow = MemoryRecall.search(file, "构建", 2, 400, tieScore = boost, onComparison = { changed = it })
        assertEquals(baseline, shadow)
        assertEquals(true, changed)
        val trial = MemoryRecall.search(file, "构建", 2, 400, tieScore = boost, applyFeedback = true)
        assertTrue(trial.contains("current"))
        assertTrue(trial.contains("bestOld"))
        assertFalse(trial.contains("otherOld"))
        assertTrue(trial.indexOf("current") < trial.indexOf("bestOld"))
    }

    @Test fun shadowIgnoresInvisibleReordersBelowCutoff() {
        put(log("09", "构建 tail") + log("10", "构建 middle") + log("11", "构建 current"))
        val file = listOf("day.md" to dir.resolve("2026-12-28.md"))
        var changed: Boolean? = null
        val shadow = MemoryRecall.search(file, "构建", 1, 300, tieScore = { if ("middle" in it) -1 else 0 },
            onComparison = { changed = it })
        assertEquals(false, changed)
        assertEquals(MemoryRecall.search(file, "构建", 1, 300), shadow)
    }

    @Test fun confirmedAliasDrivesBothReadPathsAndWithdrawalBlocksDerivedData() = runBlocking {
        val topic = "设计思路"
        val canonical = "架构蓝图"
        val target = "AX91"
        var input = ProjectInput(TurnScope("session1", "A", 1), 1,
            "我说的设计思路是指架构蓝图", false, true, true, false)
        val actions = ProjectActions({ root }, { input }, { it.scope.projectId })
        suspend fun dialog() = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
        fun recall(project: String, request: String, explicit: Boolean = false): String? =
            ProjectMemorySpace.access(root, project) { dir ->
                val repo = global.inProject(dir)
                val policy = ProjectLessons.recallPolicy(dir, project)
                if (explicit) MemoryTools.executeMemoryGet(
                    JSONObject().put("keywords", request).toString(), repo, policy::excludes, policy::canonical).output
                else repo.loadTaskDailyMemoryFragment(request, excludeDaily = policy::excludes, canonical = policy.canonical(request))
            }
        for (id in listOf("A", "B")) ProjectMemorySpace.access(root, id) { dir ->
            dir.resolve("2026-12-28.md").writeText(log("09", "$canonical $target") +
                log("10", "架构旧图 ZY55"))
        }
        global.saveGlobalMd("$canonical global-only")
        val once = dialog()
        val lesson = once.proposal!!.lesson
        assertEquals(ProjectResult.Send(), actions.once(once))
        assertNull(recall("A", topic))
        assertFalse(recall("A", topic, true)!!.contains(target))
        val beforeConfirm = dialog()
        assertNull(recall("A", topic))
        assertTrue((actions.learn(beforeConfirm, ProjectLessons.Change.Add(lesson)) as ProjectResult.Send).learned)
        // New session, same project, loaded fresh from disk. No model guess or transcript search.
        input = input.copy(scope = TurnScope("session2", "A", 2))
        for (explicit in listOf(false, true)) {
            val result = recall("A", "请帮我$topic。", explicit)!!
            assertTrue(result.contains(target))
            assertFalse(result.contains("ZY55"))
            assertFalse(result.contains("global-only"))
            assertFalse(recall("B", topic, explicit).orEmpty().contains(target))
            assertFalse(recall("A", "不要$topic", explicit).orEmpty().contains(target))
        }
        assertNull(global.loadTaskDailyMemoryFragment(topic))
        ProjectMemorySpace.access(root, "A") { dir ->
            dir.resolve("2026-12-28.md").appendText(log("11", "$topic note\n$canonical RETIRED"))
            dir.resolve("MEMORY-ROLLUP.md").writeText("$topic $canonical RETIRED-ROLLUP")
        }
        input = input.copy(text = "/learn", revision = 2L)
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(dialog(), ProjectLessons.Change.Forget(lesson)))
        assertNull(recall("A", topic))
        assertFalse(recall("A", topic, true)!!.contains("RETIRED"))
        assertFalse(recall("A", canonical)!!.contains("RETIRED"))
        assertFalse(recall("A", "", true)!!.contains("RETIRED"))
        ProjectMemorySpace.access(root, "A") { dir ->
            assertTrue(dir.resolve("2026-12-28.md").readText().contains("RETIRED"))
            assertTrue(dir.resolve("MEMORY-ROLLUP.md").readText().contains("RETIRED-ROLLUP"))
        }
    }

    @Test fun oversizedEntryCannotLeakItsClippedPrefix() {
        put(log("09", "构建 PREFIX" + "中".repeat(110_000) + "withdrawn") + log("10", "构建 stillvisible " + "𠀀".repeat(4_000)))
        val out = repo.loadTaskDailyMemoryFragment("构建")!!
        assertTrue(out.contains("stillvisible"))
        assertFalse(out.contains("PREFIX"))
        assertTrue(out.toByteArray().size <= 4096)
        assertFalse(out.contains('\uFFFD'))
    }
}

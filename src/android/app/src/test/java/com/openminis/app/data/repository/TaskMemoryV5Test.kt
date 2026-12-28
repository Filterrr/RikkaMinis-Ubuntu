package com.openminis.app.data.repository

import java.nio.file.Files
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

    @Test fun oversizedEntryCannotLeakItsClippedPrefix() {
        put(log("09", "构建 PREFIX" + "中".repeat(110_000) + "withdrawn") + log("10", "构建 stillvisible " + "𠀀".repeat(4_000)))
        val out = repo.loadTaskDailyMemoryFragment("构建")!!
        assertTrue(out.contains("stillvisible"))
        assertFalse(out.contains("PREFIX"))
        assertTrue(out.toByteArray().size <= 4096)
        assertFalse(out.contains('\uFFFD'))
    }
}

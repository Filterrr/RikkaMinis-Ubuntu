package com.openminis.app.data.repository

import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class MemoryRecallTest {
    private val root = Files.createTempDirectory("memory-recall").toFile()
    private fun file(name: String, text: String) = name to root.resolve(name).also { it.writeText(text) }
    private fun search(query: String, vararg files: Pair<String, java.io.File>, lines: Int = 60, bytes: Int = 30 * 1024) =
        MemoryRecall.search(files.toList(), query, lines, bytes)
    private fun stamp(hour: String) = "<!-- 2026-12-27 $hour:00:00 -->\n"
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun exactBeatsNewerSynonym() {
        val f = file("27.md", stamp("09") + "构建失败\n" + stamp("10") + "编译报错\n")
        val result = search("构建 失败", f)
        assertTrue(result.contains("构建失败"))
        assertFalse(result.contains("编译报错"))
    }
    @Test fun synonymOnlyIsLabeled() {
        val result = search("构建 失败", file("27.md", "打包报错"))
        assertTrue(result.contains("synonym match")); assertTrue(result.contains("打包报错"))
    }
    @Test fun chineseBigramsArePartial() {
        val result = search("项目构建失败", file("27.md", "项目构建已失败"))
        assertTrue(result.contains("partial match"))
    }
    @Test fun missingKeywordCanYieldLabeledPartial() {
        val result = search("编译 队列 失败", file("27.md", "打包队列开始"))
        assertTrue(result.contains("partial match"))
    }
    @Test fun oneShortGramIsNotEnough() {
        assertTrue(search("上海浦东行情", file("27.md", "上海昨天" )).startsWith("No matching"))
    }
    @Test fun neverCrossesTimestamp() {
        val f = file("27.md", stamp("09") + "only alpha\n" + stamp("10") + "only beta\n")
        val result = search("alpha beta", f)
        assertTrue(result.contains("partial match")); assertFalse(result.contains("only alpha\nonly beta"))
        assertFalse(search("alpha", f).contains("only beta"))
    }
    @Test fun newerResultsFirstWithinBudget() {
        val f = file("27.md", stamp("09") + "## old\nneedle\n" + stamp("10") + "## new\nneedle\n")
        val result = search("needle", f, lines = 2)
        assertTrue(result.contains("## new")); assertFalse(result.contains("## old")); assertTrue(result.contains("Truncated"))
    }
    @Test fun duplicateAcrossFilesOnlyOnce() {
        val result = search("needle", file("26.md", "needle"), file("27.md", "needle"))
        assertEquals(1, Regex("needle").findAll(result).count()); assertTrue(result.contains("27.md"))
    }
    @Test fun malformedQueryDoesNotDump() {
        val f = file("27.md", "private info")
        for (query in listOf(" ", "？！-", "x".repeat(257), (1..25).joinToString(" ") { "t$it" })) {
            assertFalse(search(query, f).contains("private"))
        }
    }
    @Test fun hugeLineHasSafeUtf8Cap() {
        val f = file("27.md", "needle " + "𠀀房".repeat(900_000))
        val result = search("needle", f, bytes = 700)
        assertTrue(result.contains("needle")); assertTrue(result.contains("Truncated")); assertTrue(result.toByteArray().size <= 700)
        assertFalse(result.contains('\uFFFD'))
    }
    @Test fun matchesFullwidthAndNormalizesCase() {
        assertTrue(search("ＢＵＩＬＤ", file("27.md", "build ran")).contains("build ran"))
    }
}

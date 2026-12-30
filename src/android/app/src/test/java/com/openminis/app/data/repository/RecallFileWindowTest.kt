package com.openminis.app.data.repository

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Development regressions for independent questions, including the actual daily-log adapter. */
class RecallFileWindowTest {
    private val root = Files.createTempDirectory("recall-window-").toFile()
    private val dir = root.resolve("project")
    private val global = MemoryRepository(root)
    private val repo = global.inProject(dir)
    private val owners = listOf("松岚铜片", "墨泉纸板", "浅洲布料", "银杉木条")
    private fun question(n: Int) = owners.take(n).joinToString("；") { "${it}的厚度是多少？" }
    private fun fact(side: Int, mm: Int) = "${owners[side]}的厚度是${mm}毫米。"
    private val facts = owners.indices.flatMap { listOf(fact(it, 13 + it), fact(it, 23 + it)) }
    private val outside = fact(0, 99)
    private val filler = "登记箱编号随原始记录保留。"
    @After fun clean() { root.deleteRecursively() }

    // Pass in newest-first order, but create on disk in reverse order.
    private fun logs(rows: List<String>): List<Pair<String, File>> = rows.indices.reversed().map { i ->
        val date = "2024-08-${30 - i}"
        val f = dir.resolve("$date.md")
        f.writeText("<!-- $date 08:00:00 -->\n${rows[i]}\n\n", Charsets.UTF_8)
        f.name to f
    }.reversed()

    private fun checkAll(rendered: String?) {
        val out = requireNotNull(rendered)
        assertTrue(out, out.toByteArray(Charsets.UTF_8).size <= 4096)
        assertFalse(out, '\uFFFD' in out || "缺少完整记录" in out || outside in out)
        var last = -1
        for ((i, pair) in facts.chunked(2).withIndex()) {
            for (row in pair) {
                assertTrue("Missing or misplaced $row\n$out", out.indexOf(row) > last)
                assertEquals(out.indexOf(row), out.lastIndexOf(row))
            }
            last = pair.maxOf { out.indexOf(it) }
            assertTrue(out, "第${"一二三四"[i]}项：记录的值可能冲突" in out)
        }
    }

    @Test fun coreKeepsEachOfEightPossibleLastWitnessesAndRejectsNinth() {
        for (shift in facts.indices) {
            val files = logs(facts.drop(shift) + facts.take(shift) + outside)
            checkAll(MemoryRecall.task(files, question(4)))
        }
    }

    @Test fun repositorySortsDailyLogsBeforeTakingTheWindowAndDoesNotMixScopes() {
        logs(facts.reversed() + outside)
        dir.resolve("MEMORY-ROLLUP.md").writeText(outside)
        dir.resolve("unrelated.md").writeText(outside)
        root.resolve("2024-08-31.md").writeText(outside)
        global.inProject(root.resolve("other")).memoryDirectory().resolve("2024-08-31.md").writeText(outside)
        checkAll(repo.loadTaskDailyMemoryFragment(question(4)))
    }

    @Test fun twoAndThreeQuestionsAlsoKeepTheEighthFileButNotTheNinth() {
        for (n in 2..3) {
            val target = fact(n - 1, 45)
            val rows = List(7) { if (it < n - 1) fact(it, 11 + it) else filler } + target + outside
            val files = logs(rows)
            for (out in listOf(MemoryRecall.task(files, question(n)), repo.loadTaskDailyMemoryFragment(question(n)))) {
                assertNotNull(out)
                assertTrue(out, target in out!! && outside !in out && "缺少完整记录" !in out)
            }
        }
    }

    @Test fun singleQuestionAndCanonicalLookupStillStopAtSeven() {
        val files = logs(List(6) { filler } + facts.first() + outside + "高架检修记录")
        val q = question(1)
        for (out in listOf(MemoryRecall.task(files, q), repo.loadTaskDailyMemoryFragment(q))) {
            assertTrue(out, facts.first() in out!! && outside !in out && "记录的值可能冲突" !in out)
        }
        val onlyOld = logs(List(7) { filler } + "高架检修记录" + outside)
        assertNull(MemoryRecall.task(onlyOld, q, canonical = "高架检修记录"))
        assertNull(repo.loadTaskDailyMemoryFragment(q, canonical = "高架检修记录"))
    }

    @Test fun onlyCompleteIndependentQuestionsExpandTheScan() {
        val files = logs(facts + outside)
        for ((q, size) in listOf(question(1) to 7, "翠湖画室的画册正文和插页各用什么纸？" to 7,
            question(2) to 8, question(3) to 8, question(4) to 8,
            (question(4) + "；河畔灯管的电流是多少？") to 0, "继续开干" to 0)) {
            val seen = mutableListOf<String>()
            val record: (String) -> Boolean = { section -> seen.add(section); false }
            MemoryRecall.task(files, q, excludeDaily = record)
            assertEquals(q, size, seen.size)
            assertTrue(seen.none { outside in it })
            seen.clear()
            repo.loadTaskDailyMemoryFragment(q, excludeDaily = record)
            assertEquals(q, size, seen.size)
            assertTrue(seen.none { outside in it })
        }
    }

    @Test fun eighthFileStillObeysUserExclusionWithoutBackfillingFromNinth() {
        val files = logs(facts + outside)
        val excluded: (String) -> Boolean = { facts.last() in it }
        for (out in listOf(MemoryRecall.task(files, question(4), excludeDaily = excluded),
            repo.loadTaskDailyMemoryFragment(question(4), excludeDaily = excluded))) {
            assertTrue(out, facts.dropLast(1).all { it in out!! })
            assertFalse(out, facts.last() in out!! || outside in out || "第四项：记录的值可能冲突" in out)
        }
    }

    @Test fun realLifecycleRevokeInEighthFileSurvivesReopen() {
        logs(facts + outside)
        val target = repo.listMemoryRecords().single { facts.last() in it.original }
        val preview = repo.prepareMemoryChange(MemoryChange.Revoke(target.record.id))
        checkAll(repo.loadTaskDailyMemoryFragment(question(4)))
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(preview))
        val reopened = global.inProject(dir)
        val after = reopened.loadTaskDailyMemoryFragment(question(4))!!
        assertTrue(after, facts.dropLast(1).all { it in after })
        assertFalse(after, facts.last() in after || outside in after || "第四项：记录的值可能冲突" in after)
    }

    @Test fun untrustedOrClippedEighthRowNeverBecomesProof() {
        val last = facts.last()
        for (row in listOf("状态：已撤回。\n$last", "日期：2024-02-30\n$last", "原文引用：\n$last",
            last + "非".repeat(2050), "$last\n有效至：2001-02-03")) {
            val files = logs(facts.dropLast(1) + row + outside)
            for (out in listOf(MemoryRecall.task(files, question(4)), repo.loadTaskDailyMemoryFragment(question(4)))) {
                assertTrue(out, facts.dropLast(1).all { it in out!! })
                assertFalse(out, last in out!! || outside in out || "第四项：记录的值可能冲突" in out)
            }
        }
    }
}

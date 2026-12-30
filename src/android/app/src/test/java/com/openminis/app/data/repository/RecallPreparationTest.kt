package com.openminis.app.data.repository

import java.nio.file.Files
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Observable invariants of section preparation. No clocks, timing bounds or shared fixtures. */
class RecallPreparationTest {
    private val root = Files.createTempDirectory("recall-prepare-").toFile()
    private val day = LocalDate.of(2026, 12, 30)
    private val a = "云桥瓷片的厚度是12毫米。"
    private val b = "北峡木板的厚度是23毫米。"
    private val qa = "云桥瓷片的厚度是多少？"
    private val qb = "北峡木板的厚度是多少？"
    private val pair = "$qa；$qb"
    private val note = "云桥瓷片的电压尚未记录。"
    private val alternate = "云桥瓷片的厚度是19毫米。"
    @After fun close() { root.deleteRecursively() }

    private fun section(i: Int, body: String) = "<!-- 2026-12-24 10:00:0$i -->\n$body\n\n"
    private fun logs(vararg records: String) = root.resolve("2026-12-24.md").let { file ->
        file.writeText(records.mapIndexed(::section).joinToString(""))
        listOf(file.name to file)
    }
    private fun ask(q: String, vararg records: String) = MemoryRecall.task(logs(*records), q, today = { day })

    @Test fun wholeRecordOwnerVetoIsLocalToOneSideInEitherOrder() {
        for (q in listOf(pair, "$qb；$qa")) for (body in listOf("$a\n$b\n$note", "$note\n$b\n$a")) {
            val out = requireNotNull(ask(q, body))
            val which = if (q == pair) "第一项" else "第二项"
            assertTrue(out, b in out && "${which}缺少完整记录" in out)
            assertFalse(out, a in out || note in out)
        }
    }

    @Test fun eligibilityDoesNotLeakAcrossRecordsOrSuppressAnotherConflict() {
        val other = "北峡木板的厚度是31毫米。"
        val denied = "$a\n$alternate\n$b\n$note"
        for (rows in listOf(listOf(denied, other, alternate), listOf(alternate, other, denied))) {
            val out = requireNotNull(ask(pair, *rows.toTypedArray()))
            assertTrue(out, listOf(other, b, alternate, "第二项：记录的值可能冲突").all { it in out })
            assertFalse(out, a in out || note in out || "第一项：记录的值可能冲突" in out)
        }
    }

    @Test fun lateControlsApplyToEverySideButQuotedControlsApplyToNone() {
        for (q in listOf(qa, pair)) for (tail in listOf("日期：2026-02-29", "有效至：2026-12-29", "状态：已撤回。")) {
            assertNull(tail, ask(q, "$a\n$b\n$tail"))
            val out = requireNotNull(ask(q, "$a\n$b\n````text\n```\n$tail\n````"))
            assertTrue(out, a in out && (q == qa || b in out) && tail !in out)
        }
    }

    @Test fun exclusionGetsEachUntouchedSourceAndRunsBeforeValidity() {
        val first = "$a\n示例：已撤回。\n> $alternate"
        val second = "$alternate\n日期：2027-01-01"
        for (q in listOf(qa, pair)) {
            val seen = mutableListOf<String>()
            val files = logs(first, second, b)
            val out = MemoryRecall.task(files, q, excludeDaily = { seen.add(it); "\n> " in it }, today = { day })
            assertEquals(listOf(first, second, b).mapIndexed(::section), seen)
            if (q == qa) assertNull(out) else assertTrue(out, out != null && b in out && a !in out && alternate !in out)
        }
    }

    @Test fun editsExclusionsAndAsOfAreNotReusedAcrossRequests() {
        val files = logs("$a\n$b\n有效至：2026-12-30")
        for (q in listOf(pair, qa)) {
            assertNotNull(MemoryRecall.task(files, q, today = { day }))
            assertNull(MemoryRecall.task(files, q, today = { day.plusDays(1) }))
            assertNull(MemoryRecall.task(files, q, excludeDaily = { true }, today = { day }))
        }
        logs(alternate)
        val after = requireNotNull(MemoryRecall.task(files, pair, today = { day }))
        assertTrue(after, alternate in after && b !in after && a !in after)
    }

    @Test fun literalAndManualSearchRetainOriginalPresentationOnlyText() {
        val quoted = "引用：岩台备忘正文"
        val files = logs(quoted)
        assertTrue(quoted in MemoryRecall.search(files, "岩台备忘", 12, 4096, excludeDaily = { false }))
        assertTrue(quoted in requireNotNull(MemoryRecall.task(files, qa, canonical = "岩台备忘", today = { day })))
        assertNull(MemoryRecall.task(files, qa, canonical = "岩台备忘", excludeDaily = { true }, today = { day }))
    }

    @Test fun onlyCurrentSourceReachesComparisonAndFeedback() {
        val seen = mutableListOf<String>()
        val invalid = "北峡木板的厚度是99毫米。"
        val out = MemoryRecall.task(logs(a, b, "$invalid\n$note\n状态：已撤回。", "$alternate\n$note"), pair,
            tieScore = { seen.add(it); 1 }, applyFeedback = true, today = { day })
        assertEquals(listOf(a, b), seen)
        assertTrue(out, out != null && a in out && b in out && invalid !in out && alternate !in out)
    }

    @Test fun reverseQuantitiesAndAliasesAreCheckedAlongsideStrictPrices() {
        val qa2 = "流沙文具的价格是多少？"
        val rev = "厚度为12毫米的云桥瓷片。"
        val price = "流沙文具的价格是25元。"
        val wrong = "流沙文具的价格是26元/件。"
        val out = requireNotNull(ask("$qa；$qa2", rev, price, wrong, "云桥瓷片的厚度是8升。"))
        assertTrue(out, rev in out && price in out && wrong !in out && "8升" !in out)
    }
}

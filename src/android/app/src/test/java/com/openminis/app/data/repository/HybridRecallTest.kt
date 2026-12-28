package com.openminis.app.data.repository

import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class HybridRecallTest {
    private val dir = Files.createTempDirectory("lens-").toFile()
    private val log = dir.resolve("2026-02-14.md")
    private val files = listOf(log.name to log)
    private val perfect = RecallSimilarity { _, records -> FloatArray(records.size) { .99f } }
    private val question = "山石公寓三号楼搬家用货梯，得提前几天预约？"
    private val a = "山石公寓三号楼搬家用货梯需提前两天预约。"
    private val b = "山石公寓三号楼搬家用货梯至少提前四天预订。"
    private val wrong = "山石公寓十三号楼搬家用货梯需提前八天预约。"
    private fun write(vararg facts: String) {
        log.writeText(facts.mapIndexed { i, fact -> "<!-- 2026-02-14 10:00:${i.toString().padStart(2,'0')} -->\n$fact\n" }.joinToString(""))
    }
    @After fun close() { dir.deleteRecursively() }

    @Test fun boundariesApplyToLexicalAndDenseEvenWhenOnlyWrongRecordExists() {
        write(wrong)
        assertNull(MemoryRecall.task(files, question))
        assertNull(MemoryRecall.task(files, question, similarity = perfect))
        assertFalse(RecallLens.matchesOrdinal("三号楼", "十三号楼"))
        assertTrue(RecallLens.matchesOrdinal("三号楼", "三号楼及十三号楼"))
    }

    @Test fun ordinalPairNeverCreditsOneSideTwice() {
        val q = "晨光园区的三号楼和四号楼的租金分别是多少？"
        write("晨光园区十三号楼的租金为七百元", "晨光园区四号楼的租金为六百元")
        val s = MemoryRecall.task(files, q, similarity = perfect)!!
        assertTrue(s, "第一项缺少" in s && "七百" !in s && "六百" in s)
    }

    @Test fun propertyAndIdentifierMismatchAreHardVetoes() {
        val cases = listOf(
            "湖心工坊轮胎的手工费要多少钱？" to "湖心工坊轮胎的材料费是十五元。",
            "海云训练营报名截止时间是什么时候？" to "海云训练营报名开始时间为九月五日。",
            "清湖乐团《秋树》首场几点开演？" to "清湖乐团《秋水》首场七点开演。",
            "河田厂 RX7 机器保养要多久？" to "河田厂 RX7B 机器保养要三小时。",
            "松雨车间安全培训周五几点开始？" to "松雨车间安全培训周六八点开始。",
            "墨鹿冲印店照片加急多少钱？" to "墨鹭冲印店照片加急十二元。",
        )
        for ((q, fact) in cases) {
            write(fact)
            assertNull(q, MemoryRecall.task(files, q, similarity = perfect))
        }
    }

    @Test fun compoundModelsAreAtomicAndRespectTheCommonCode() {
        val q = "松山记录仪 R3 Lite 和 R3 Max 的功率分别是多少？"
        write("松山记录仪 R3 Lite 功率四瓦", "松山记录仪 R3 Max 功率六瓦", "松山记录仪 R4 Max 功率九瓦",
            "松山记录仪 R3 档位 Max 功率八瓦", "松山记录仪 R3 LiteX 功率三瓦")
        val s = MemoryRecall.task(files, q)!!
        assertTrue(s, "四瓦" in s && "六瓦" in s && "九瓦" !in s && "八瓦" !in s && "三瓦" !in s)
    }

    @Test fun filteredSupplementIsBoundedAndNeverReplacesTheLeader() {
        val private = "山石公寓三号楼搬家用货梯提前五天预约，已撤销。"
        write(a, b, wrong, private)
        var calls = 0
        val got = MemoryRepository(dir).loadTaskDailyMemoryFragment(question,
            excludeDaily = { "已撤销" in it }, applyFeedback = true, tieScore = { if (it == b) 99 else -1 },
            similarity = RecallSimilarity { q, batch ->
                calls++
                assertEquals(question, q)
                assertEquals(setOf(a, b), batch.toSet())
                FloatArray(batch.size) { .9f }
            })!!
        assertEquals(1, calls)
        assertTrue(got, a in got && b in got && got.indexOf(a) < got.indexOf(b) && wrong !in got && private !in got)
        assertTrue(got.toByteArray().size <= 4096)
    }

    @Test fun badVectorsAndNativeFailureReturnUnmodifiedLexicalResult() {
        write(a, b)
        val base = MemoryRecall.task(files, question)!!
        assertTrue(base, a in base && b !in base)
        val bad = listOf(RecallSimilarity { _, _ -> error("load failure") }, RecallSimilarity { _, _ -> throw UnsatisfiedLinkError() },
            RecallSimilarity { _, _ -> floatArrayOf(.9f) }, RecallSimilarity { _, _ -> floatArrayOf(.9f, Float.NaN) },
            RecallSimilarity { _, _ -> floatArrayOf(.9f, 1.01f) }, RecallSimilarity { _, _ -> floatArrayOf(.1f, .1f) })
        for (scorer in bad) assertEquals(base, MemoryRecall.task(files, question, similarity = scorer))
    }

    @Test(expected = CancellationException::class) fun cancellationIsNotAModelFailure() {
        write(a, b)
        MemoryRecall.task(files, question, similarity = RecallSimilarity { _, _ -> throw CancellationException() })
    }

    @Test fun canonicalAndGenericQueriesNeverCallTheModel() {
        write(a, b, "确认的别名：北站配置")
        val denied = RecallSimilarity { _, _ -> throw AssertionError("unexpected model call") }
        val result = MemoryRecall.task(files, question, canonical = "北站配置", similarity = denied)!!
        assertTrue("北站配置" in result && a !in result)
        for (q in listOf("接着上次会话，开干", "/learn", "继续", "ok")) assertNull(MemoryRecall.task(files, q, similarity = denied))
    }

    @Test fun duplicateAndWithdrawnRecordsCannotReappearAcrossCalls() {
        write(a, b, a)
        val repo = MemoryRepository(dir)
        val both = repo.loadTaskDailyMemoryFragment(question, similarity = perfect)!!
        assertEquals(1, both.split(a).size - 1)
        assertTrue(b in both)
        val other = dir.resolve("other").apply { mkdir() }
        assertNull(repo.inProject(other).loadTaskDailyMemoryFragment(question, similarity = perfect))
        assertNull(repo.loadTaskDailyMemoryFragment(question, excludeDaily = { true }, similarity = perfect))
        assertTrue(log.delete())
        assertNull(repo.loadTaskDailyMemoryFragment(question, similarity = perfect))
    }

    @Test fun boundedBatchAndNoRecoveryFromLowCosine() {
        val q = "桥西公寓三号楼，搬家要提前几天预约？"
        write(*(1..30).map { "桥西公寓三号楼搬家提前${it}天预约，第${it}条" }.toTypedArray())
        val lens = RecallLens.forQuery(q)!!
        val noCall = RecallSimilarity { _, _ -> throw AssertionError("over budget") }
        assertTrue(lens.select(q, List(RecallLens.LIMIT + 1) { a }, null, noCall).isEmpty())
        assertTrue(lens.select(q, listOf(a), null, RecallSimilarity { _, _ -> floatArrayOf(.2f) }).isEmpty())
    }
}

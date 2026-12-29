package com.openminis.app.data.repository

import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class RecallClaimTest {
    private val root = Files.createTempDirectory("recall-claim").toFile()
    private val log = root.resolve("2026-07-03.md")
    private val files = listOf(log.name to log)
    private val high = RecallSimilarity { _, docs -> FloatArray(docs.size) { .99f } }
    private val q = "丁香社的展品提交截止日期是哪天？"
    private val first = "丁香社现行展品提交截止日期定为九月十日。"
    private val next = "目前丁香社规定展品最晚九月十二日提交。"
    private val old = "丁香社原先的展品提交截止日期为九月一日。"
    private val other = "丁香社现行展品领取截止日期定为九月四日。"

    @After fun close() { root.deleteRecursively() }
    private fun store(vararg lines: String) {
        log.writeText(lines.mapIndexed { i, v -> "<!-- 2026-07-03 08:00:${(i+10).toString().padStart(2,'0')} -->\n$v\n" }.joinToString(""))
    }
    private fun body(result: String?) = result.orEmpty().substringAfter("permission):\n", "")
        .lines().filter { it.isNotBlank() && !it.startsWith('[') }
    private fun checkSet(question: String, vararg expected: String) {
        for (scorer in listOf(null, high)) {
            val raw = MemoryRecall.task(files, question, similarity = scorer)
            if (expected.isEmpty()) assertNull(log.readText(), raw)
            assertEquals(raw, expected.toSet(), body(raw).toSet())
            assertEquals(raw, expected.size, body(raw).size)
        }
    }
    @Test fun paraphrasedCurrentRecordsAreKeptInEitherOrder() {
        val records = listOf(first, other, next, old)
        for (order in listOf(records,records.reversed())) {
            store(*order.toTypedArray())
            checkSet(q, first, next)
            assertTrue(MemoryRecall.task(files, q)!!.contains("记录的值可能冲突"))
        }
    }
    @Test fun moreThanTwoWitnessesAndDuplicatesDoNotTurnIntoVotes() {
        val third = "丁香社展品提交截止日期目前是九月十五日。"
        store(next, next, first, old, third, first)
        checkSet(q, next, first, third)
    }
    @Test fun twoWholeLinesUnderOneTimestampCanDisagree() {
        store("$first\n$next")
        checkSet(q, first, next)
        assertNull(MemoryRecall.task(files, q, excludeDaily = { first in it }))
    }
    @Test fun staleCurrentAndTentativeAreNotPeers() {
        for (v in listOf(old, "丁香社拟将展品提交截止日期定为九月一日。", other)) {
            store(v); checkSet(q)
            store(v, next); checkSet(q, next)
        }
    }
    @Test fun originalTextAndKeywordSearchAreUntouched() {
        store(old, first)
        val before = log.readBytes()
        checkSet(q, first)
        assertTrue(old in MemoryRecall.search(files, "原先", 12, 3780))
        assertArrayEquals(before, log.readBytes())
    }
    @Test fun aSingleNonAnswerMustNotRequireADistractorToRejectIt() {
        val question = "竹林影院放映机的分辨率是多少？"
        store("竹林影院放映机的亮度为六千流明。")
        checkSet(question)
        val valid = "竹林影院放映机分辨率为3840×2160。"
        store(valid); checkSet(question, valid)
    }
    @Test fun nearVariantInsideTheProductIsNotEvidence() {
        val question = "薄雾纸坊的月影棉纸每平方米多重？"
        store("薄雾纸坊的花影棉纸每平方米重五十克。")
        checkSet(question)
        val valid = "薄雾纸坊的月影棉纸每平方米重四十克。"
        store(valid); checkSet(question, valid)
    }
    @Test fun clerkAndDelayAreDifferentAnswerTypes() {
        val question = "影松会员中心入会预约找谁？"
        store("影松会员中心入会预约需提前三天。")
        checkSet(question)
        val valid = "影松会员中心入会预约由陆老师负责。"
        store(valid); checkSet(question, valid)
    }
    @Test fun oneWitnessCannotSupplyAnotherWitnessesObject() {
        store("丁香社展品提交采用电子表格。\n报名截止日期定为九月十日。")
        checkSet(q)
    }
    @Test fun includeAnExplicitlyRequestedPreviousValue() {
        store(old, first)
        checkSet("丁香社原先的展品提交截止日期是哪天？", old)
    }
    @Test fun doNotPromoteACompoundModelByTokenSet() {
        val question = "晴峰工坊 Y3 Plus 的电池容量是多少？"
        store("晴峰工坊 Y3 型附送 Plus 电池容量为六千毫安时。")
        checkSet(question)
        val valid = "晴峰工坊 Y3 Plus 的电池容量为两千毫安时。"
        store(valid); checkSet(question, valid)
    }
    @Test fun scopedDeadlinesDoNotImplyAConflict() {
        val east = "丁香社东区展品提交截止日期为九月一日。"
        val west = "丁香社西区展品提交截止日期为九月二日。"
        store(east, west)
        checkSet(q, east, west)
        assertTrue("记录可能对应不同范围" in MemoryRecall.task(files, q)!!)
        checkSet("丁香社东区展品提交截止日期是哪天？", east)
    }
    @Test fun dateEquivalenceDoesNotCollapseDifferentDaysOrConditions() {
        val wording = "丁香社展品最迟九月十日递交。"
        store(first, wording)
        checkSet(q, first, wording)
        assertFalse("记录的值可能冲突" in MemoryRecall.task(files, q)!!)
    }
    @Test fun currentClaimIsNotADefaultOrDraft() {
        val valid = "图册编辑器目前的自动保存间隔设为十二秒。"
        store(valid, "图册编辑器自动保存的出厂间隔为五秒。", "图册编辑器计划把自动保存间隔缩短到三秒。")
        checkSet("图册编辑器的自动保存间隔现在是多少？", valid)
    }
}

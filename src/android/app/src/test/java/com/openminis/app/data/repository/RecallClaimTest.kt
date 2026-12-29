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
    @Test fun translationReviewMustBelongToTheRequestedEdition() {
        val question = "苍苔出版社的《南巷》日语版由谁终审？"
        val wrongEdition = "苍苔出版社的《南巷》英语版由简安终审。"
        val wrongRole = "苍苔出版社的《南巷》日语版初审由孟琴负责。"
        val valid = "苍苔出版社的《南巷》日语版终审是常宁。"
        for (bad in listOf(wrongEdition, wrongRole)) {
            store(bad); checkSet(question)
        }
        store(wrongEdition, valid, wrongRole)
        checkSet(question, valid)
        assertTrue(wrongEdition in MemoryRecall.search(files, "英语版", 12, 3780))
    }

    @Test fun quotedNamesStayAtomicWithNoQuestionMark() {
        val question = "秋灯设计组的“山岚”标志是谁设计的"
        store("秋灯设计组的“山岚谷”标志由石岑设计。")
        checkSet(question)
        val valid = "秋灯设计组的“山岚”标志由纪兰设计。"
        store(valid); checkSet(question, valid)
    }

    @Test fun sameActionForDifferentSpecialtiesIsNotInterchangeable() {
        val question = "野原剧院，谁负责音效设计？"
        val wrong = "野原剧院舞台设计由郁江负责。"
        store(wrong); checkSet(question)
        val valid = "野原剧院安排闻静负责音效设计。"
        store(valid, wrong); checkSet(question, valid)
    }

    @Test fun differentObjectsAndOperationsCannotSupplyEachOthersEvidence() {
        val question = "窑山资料室的访谈录音是谁转成文字的？"
        val wrong = "窑山资料室的访谈录音由舟平负责剪辑。"
        val unrelated = "窑山资料室的讲座录音由张君转成文字。"
        val valid = "窑山资料室的访谈录音由叶亭转写。"
        store(wrong); checkSet(question)
        store(wrong, unrelated); checkSet(question)
        store(wrong, unrelated, valid); checkSet(question, valid)
    }

    @Test fun subordinateRecordIsNotAStorageLocationForItsSubject() {
        val question = "柏舟博物馆的石碑存放在哪儿？"
        val report = "柏舟博物馆的石碑检测报告存放在西厅。"
        val valid = "柏舟博物馆的石碑存放在东厅。"
        store(report); checkSet(question)
        checkSet("柏舟博物馆的石碑检测报告存放在哪儿？", report)
        store(report, valid); checkSet(question, valid)
    }

    @Test fun sameTimeOfDayIsRequiredEvenForAHighScoringRecord() {
        val question = "翠浪餐厅晚上几点停止接单？"
        val valid = "翠浪餐厅晚市在20:30停止接单。"
        val other = "翠浪餐厅午市在13:30停止接单。"
        val opening = "翠浪餐厅晚市17:00开始接单。"
        store(other, opening); checkSet(question)
        store(valid, other, opening); checkSet(question, valid)
    }

    @Test fun supportMustBeEstablishedBeforeAnyVectorCall() {
        val question = "兰谷画报的封面照片是谁拍的？"
        store("兰谷画报的封面照片由刘山修图。", "兰谷画报的封底照片由刘航拍摄。")
        val never = RecallSimilarity { _, _ -> throw AssertionError("rejected records reached the model") }
        assertNull(MemoryRecall.task(files, question, similarity = never))
    }

    @Test fun measuredAnswerCanExpressTheFieldViaItsUnit() {
        val question = "月霜录音室的音乐采样率是多少？"
        val a = "月霜录音室的音乐录制使用48千赫。"
        val b = "月霜录音室的音乐采样率为96千赫。"
        for (order in listOf(listOf(a,b), listOf(b,a))) {
            store(*order.toTypedArray()); checkSet(question, a, b)
            assertTrue(a in MemoryRecall.task(files, question, excludeDaily = { b in it }).orEmpty())
        }
    }

    @Test fun bothConditionsOfAnEnumeratedQuestionMustStillBePresent() {
        val question = "芒草营地的帐篷，双人款和四人款收起来各有多重？"
        val a = "芒草营地双人帐篷打包重3公斤。"
        val b = "芒草营地四人帐篷收纳重5公斤。"
        val other = "芒草营地四人帐篷的外帐重2公斤。"
        store(a, other); checkSet(question, a)
        assertTrue("第二项缺少" in MemoryRecall.task(files, question)!!)
        store(other, b, a); checkSet(question, a, b)
    }

    @Test fun boundedAndUnboundedValuesDoNotBecomePeersViaUnitAlone() {
        val question = "烟山录音笔的默认采样率是多少？"
        val valid = "烟山录音笔默认采样率为48千赫。"
        store("烟山录音笔采样率上限是192千赫。", valid)
        checkSet(question, valid)
    }

    @Test fun environmentIsNotInferredFromAProjectName() {
        val question = "银榆服务生产环境的任务超时时间是多少？"
        val test = "银榆服务测试环境的任务超时时间是三十秒。"
        val unspecified = "银榆服务的任务超时时间是四十秒。"
        val valid = "银榆服务正式环境的任务超时时间是六十秒。"
        store(test, unspecified); checkSet(question)
        store(test, unspecified, valid); checkSet(question, valid)
    }

    @Test fun releaseStageIsNotAnInterchangeableDetail() {
        val question = "木禾组件合并前跑哪套回归测试？"
        val wrong = "木禾组件合并后跑长程回归测试。"
        val valid = "木禾组件合并前跑基础回归测试。"
        store(wrong); checkSet(question)
        store(valid, wrong); checkSet(question, valid)
    }

    @Test fun currentClaimIsNotADefaultOrDraft() {
        val valid = "图册编辑器目前的自动保存间隔设为十二秒。"
        store(valid, "图册编辑器自动保存的出厂间隔为五秒。", "图册编辑器计划把自动保存间隔缩短到三秒。")
        checkSet("图册编辑器的自动保存间隔现在是多少？", valid)
    }
}

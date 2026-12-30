package com.openminis.app.data.repository

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.time.LocalDate

/** New development cases only: synthetic facts, no external evaluation corpus. */
class RecallMultiClauseTest {
    private val qs = listOf("白枫书屋的借书期限是多久", "鹤汀影院的放映机分辨率是多少",
        "澜石实验室的主机电池容量是多少", "月浦画廊的海报由谁审批")
    private val facts = listOf("白枫书屋借书期限为十七天。", "鹤汀影院放映机分辨率为3840×2160。",
        "澜石实验室主机电池容量为七千毫安时。", "月浦画廊海报由周老师审批。")
    private val nums = listOf("一", "二", "三", "四")
    private fun query(n: Int) = qs.take(n).joinToString("；") + "？"
    private fun recall(q: String, rows: List<String>, exclude: ((String) -> Boolean)? = null,
        feedback: Boolean = false, canonical: String? = null): String {
        val dir = Files.createTempDirectory("multiclaim-dev").toFile()
        return try {
            val file = dir.resolve("daily.md")
            file.writeText(rows.mapIndexed { i, row ->
                "<!-- 2026-12-20 10:${(i / 60).toString().padStart(2, '0')}:${(i % 60).toString().padStart(2, '0')} -->\n$row\n"
            }.joinToString(""))
            MemoryRecall.task(listOf("daily.md" to file), q, excludeDaily = exclude,
                similarity = RecallSimilarity { _, _ -> error("compound must not call a vector model") },
                tieScore = if (feedback) ({ text -> if ("附注" in text) 999 else -999 }) else null,
                applyFeedback = feedback, canonical = canonical,
                today = { LocalDate.of(2026, 12, 30) }).orEmpty()
        } finally { dir.deleteRecursively() }
    }
    private fun coverage(n: Int, present: Set<Int>, rows: List<String> = present.map { facts[it] },
        exclude: ((String) -> Boolean)? = null, feedback: Boolean = false): String {
        val out = recall(query(n), rows, exclude, feedback)
        if (present.isEmpty()) { assertEquals("", out); return out }
        assertTrue(out, out.toByteArray().size <= 4096)
        assertFalse(out, '\uFFFD' in out)
        for (i in 0 until n) {
            if (i in present) assertTrue(out, facts[i] in out)
            else assertTrue(out, "第${nums[i]}项缺少完整记录" in out)
        }
        if (present.size == n) assertFalse(out, "缺少完整记录" in out)
        return out
    }

    @Test fun plainNameContainingHeCannotBecomeAnotherSubject() {
        val q = "和平书屋的借书期限是多久；" + qs[1] + "？"
        val out = recall(q, listOf("平书屋借书期限为九十九天。", facts[1]))
        assertFalse(out, "九十九天" in out)
        assertTrue(out, "第一项缺少完整记录" in out && facts[1] in out)
    }
    @Test fun plainNameStartingHeRetainsTrueIdentity() {
        val out = recall("和平书屋的借书期限是多久；"+qs[1]+"？", listOf("和平书屋借书期限为十三天。",facts[1]))
        assertTrue(out, "十三天" in out && facts[1] in out && "缺少" !in out)
    }
    @Test fun plainNameInternalHeIsNotAConjunction() {
        val out = recall("安和书屋的借书期限是多久；"+qs[1]+"？", listOf("安和书屋借书期限为十三天。",facts[1]))
        assertTrue(out, "十三天" in out && facts[1] in out && "缺少" !in out)
    }
    @Test fun completeQuestionsJoinedByHeStillSplit() {
        val out=recall(qs.take(3).joinToString("和")+"？",facts.take(3))
        assertTrue(out, facts.take(3).all { it in out } && "缺少" !in out)
    }
    @Test fun namedNonInstitutionalItemDoesNotRequirePossessive() {
        val out=recall("青石背包重量是多少；"+qs[1]+"？",listOf("青石背包重量为七千克。",facts[1]))
        assertTrue(out,"七千克" in out && facts[1] in out && "缺少" !in out)
    }
    @Test fun bareCompoundAttributeStillCannotInventSubject() {
        assertEquals("",recall(qs.take(2).joinToString("；")+"；电池容量是多少？",facts))
    }
    @Test fun twoFullyClippedQuestionsReturnNoContext() {
        assertEquals("",recall(query(2),facts.take(2).map { it+"x".repeat(2200) }))
    }
    @Test fun threeFullyClippedQuestionsReturnNoContext() {
        assertEquals("",recall(query(3),facts.take(3).map { it+"x".repeat(2200) }))
    }
    @Test fun partialClippingPreservesRemainingWholeEvidence() {
        val out=recall(query(3), listOf(facts[0]+"x".repeat(2200),facts[1],facts[2]))
        assertTrue(out,"第一项缺少完整记录" in out && facts[1] in out && facts[2] in out)
        assertFalse(out,"x".repeat(20) in out)
    }
    @Test fun twoCompleteQuestions() { coverage(2, setOf(0,1)) }
    @Test fun threeCompleteQuestions() { coverage(3, setOf(0,1,2)) }
    @Test fun fourCompleteQuestions() { coverage(4, setOf(0,1,2,3)) }
    @Test fun threeMissingFirst() { coverage(3, setOf(1,2)) }
    @Test fun threeMissingMiddle() { coverage(3, setOf(0,2)) }
    @Test fun threeMissingLast() { coverage(3, setOf(0,1)) }
    @Test fun fourMissingFirst() { coverage(4, setOf(1,2,3)) }
    @Test fun fourMissingSecond() { coverage(4, setOf(0,2,3)) }
    @Test fun fourMissingThird() { coverage(4, setOf(0,1,3)) }
    @Test fun fourMissingFourth() { coverage(4, setOf(0,1,2)) }
    @Test fun threeOnlyFirst() { coverage(3, setOf(0)) }
    @Test fun threeOnlySecond() { coverage(3, setOf(1)) }
    @Test fun threeOnlyThird() { coverage(3, setOf(2)) }
    @Test fun fourOnlyFirst() { coverage(4, setOf(0)) }
    @Test fun fourOnlySecond() { coverage(4, setOf(1)) }
    @Test fun fourOnlyThird() { coverage(4, setOf(2)) }
    @Test fun fourOnlyFourth() { coverage(4, setOf(3)) }
    @Test fun threeNoEvidence() { coverage(3, emptySet(), listOf("天气晴朗。")) }
    @Test fun fourNoEvidence() { coverage(4, emptySet(), listOf("天气晴朗。")) }
    @Test fun unrelatedSubjectsCannotBorrowProperties() {
        coverage(3, setOf(0), listOf(facts[0], "鹤汀影院放映机采用激光光源；青原影院放映机分辨率为3840×2160。",
            "澜石实验室主机电池采用铝壳；青原实验室主机电池容量为七千毫安时。"))
    }
    @Test fun valuesWithWrongUnitsNeverProveCapacityOrResolution() {
        val out = coverage(3, setOf(0), listOf(facts[0], "鹤汀影院放映机亮度为三千流明。", "澜石实验室主机电池重量为七千克。"))
        assertFalse(out, "流明" in out || "千克" in out)
    }
    @Test fun separateRecordsCannotLendSubjects() {
        coverage(3, setOf(0), listOf(facts[0], "鹤汀影院放映机", "分辨率为3840×2160。", "澜石实验室主机电池", "容量为七千毫安时。"))
    }
    @Test fun revokedRecordRejectedPerQuestion() { coverage(3, setOf(0,2), listOf(facts[0], facts[1]+"\n状态：已撤销", facts[2])) }
    @Test fun expiryRejectedPerQuestion() { coverage(4, setOf(0,1,3), listOf(facts[0], facts[1], facts[2]+"\n有效至2026-12-29", facts[3])) }
    @Test fun futureEffectiveRejectedPerQuestion() { coverage(3, setOf(0,1), listOf(facts[0], facts[1], facts[2]+"\n生效日期：2026-12-31")) }
    @Test fun withdrawalPredicateSeesWholeRecord() {
        coverage(4, setOf(0,2,3), listOf(facts[0], facts[1]+"\n"+"备注\n".repeat(10)+"撤回标签", facts[2], facts[3]), exclude = { "撤回标签" in it })
    }
    @Test fun reverseCandidatesPreserveQuestionOrder() {
        val out = coverage(4, setOf(0,1,2,3), facts.reversed())
        assertTrue(out, facts.zipWithNext().all { (a,b) -> out.indexOf(a) < out.indexOf(b) })
    }
    @Test fun rotationCandidatesPreserveQuestionOrder() { coverage(4, setOf(0,1,2,3), facts.drop(2)+facts.take(2)) }
    @Test fun feedbackCannotReplaceLeadersOrProof() {
        val baseline = recall(query(4), facts + (0..35).map { facts[0]+"附注 $it。" })
        val out = coverage(4, setOf(0,1,2,3), facts + (0..35).map { facts[0]+"附注 $it。" }, feedback = true)
        assertEquals(baseline, out)
        assertTrue(out, facts.zipWithNext().all { (a,b) -> out.indexOf(a) < out.indexOf(b) })
    }
    @Test fun canonicalLabelCannotBypassCompoundProof() {
        val out = recall(query(3), listOf(facts[0], "已确认名称：开发看板"), canonical = "开发看板")
        assertTrue(out, facts[0] in out && "第二项缺少完整记录" in out && "第三项缺少完整记录" in out)
        assertFalse(out, "开发看板" in out)
    }
    @Test fun fiveCompleteQuestionsRejectWholeRequest() {
        val q = query(4).dropLast(1)+"；青原书屋的借书期限是多久？"
        assertNull(RecallCoverage.plan(q)); assertEquals("", recall(q, facts))
    }
    @Test fun missingSubjectThirdClauseRejectsWholeRequest() {
        val q = qs.take(2).joinToString("；")+"；电池容量是多少？"
        assertNull(RecallCoverage.plan(q)); assertEquals("", recall(q, facts))
    }
    @Test fun pronounThirdClauseRejectsWholeRequest() {
        val q = qs.take(2).joinToString("；")+"；它的电池容量是多少？"
        assertNull(RecallCoverage.plan(q)); assertEquals("", recall(q, facts))
    }
    @Test fun nonQuestionThirdClauseRejectsWholeRequest() {
        assertEquals("", recall(qs.take(2).joinToString("；")+"；澜石实验室主机电池", facts))
    }
    @Test fun quotedNamesAndParenthesizedCodesStayAtomic() {
        val q = "“白枫书屋”的借书期限是多久；鹤汀影院的放映机分辨率是多少；澜石实验室（R7）的主机电池容量是多少？"
        val out = recall(q, listOf(facts[0],facts[1], "澜石实验室（R7）主机电池容量为七千毫安时。"))
        assertTrue(out, "十七天" in out && "3840" in out && "七千" in out && "缺少" !in out)
    }
    @Test fun conjunctionInsideQuotedNameDoesNotAddQuestion() {
        val q = "“白枫和青原书屋”的借书期限是多久；"+qs[1]+"；"+qs[2]+"？"
        val plan = RecallCoverage.plan(q)!!
        assertEquals(3, plan.questions.size)
        assertEquals("“白枫和青原书屋”的借书期限是多久", plan.questions[0])
    }
    @Test fun punctuationInsideParenthesesDoesNotAddQuestion() {
        val q = "澜石实验室（R7，2）的主机电池容量是多少；"+qs[0]+"；"+qs[1]+"？"
        assertEquals(3, RecallCoverage.plan(q)!!.questions.size)
    }
    @Test fun sameLineFourFactsEachNeedsOwnProof() { coverage(4, setOf(0,1,2,3), listOf(facts.joinToString("；"))) }
    @Test fun sameLineUnknownFactDoesNotRideAlong() {
        val out = coverage(3, setOf(0,1,2), listOf(facts.take(3).joinToString("；")+"；管理员小赵。"))
        assertFalse(out, "小赵" in out)
    }
    @Test fun independentConflictProducesFixedNumberedHint() {
        val out = coverage(3, setOf(0,1,2), facts.take(3)+"白枫书屋借书期限为十九天。")
        assertTrue(out, "第一项：记录的值可能冲突" in out)
    }
    @Test fun differentQuestionsDifferentUnitsAreNotConflicting() {
        val out = coverage(4, setOf(0,1,2,3))
        assertFalse(out, "记录的值可能冲突" in out)
    }
    @Test fun utf8BudgetTailsNeverStarveLaterLeaders() {
        val rows = facts+(0..69).map { facts[0]+"附注 $it。" }
        val out = coverage(4, setOf(0,1,2,3), rows)
        assertTrue(out, out.toByteArray().size <= 4096 && "Truncated" in out)
    }
    @Test fun clippedEvidenceDoesNotClearFourthBit() {
        val out = recall(query(4), facts.take(3)+(facts[3]+"x".repeat(2100)))
        assertTrue(out, "第四项缺少完整记录" in out && out.toByteArray().size <= 4096)
    }
    @Test fun legacyTwoWarningsRemainByteForByte() {
        assertEquals("第二项缺少完整记录。只答有据的项，明确标出缺项，不得套用另一项的值。\n", RecallCoverage.warning(1))
        assertEquals("第一项缺少完整记录。只答有据的项，明确标出缺项，不得套用另一项的值。\n", RecallCoverage.warning(2))
        assertEquals("两项均缺少完整记录。说明证据不足，不要推断或套用。\n", RecallCoverage.warning(0))
    }
    @Test fun warningsEnumerateAllMissingBitsWithoutUserText() {
        for (n in 3..4) for (mask in 0 until (1 shl n)) {
            val warning = RecallCoverage.warning(mask,n)
            for (i in 0 until n) assertEquals(warning, mask and (1 shl i) == 0, "第${nums[i]}项" in warning)
            assertTrue(warning.toByteArray().size <= RecallCoverage.reserve(n))
        }
    }
}

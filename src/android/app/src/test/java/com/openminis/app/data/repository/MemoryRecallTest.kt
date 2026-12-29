package com.openminis.app.data.repository

import java.nio.file.Files
import java.time.LocalDate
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
    private fun entries(vararg rows: String) = listOf(file("27.md", rows.mapIndexed { i, text ->
        stamp((10 + i).toString()) + text + "\n"
    }.joinToString("")))

    @Test fun nounNearTheRequestedItemBeatsAccessoryAndSurvivesReversal() {
        val f = listOf("翠湖画室画册正文用纸是原浆纸", "翠湖画室画册正文装饰条用纸是贴花纸",
            "翠湖画室画册插页用纸是云纹纸", "翠湖排练室画册正文用纸是亮白纸")
        for (order in listOf(f, f.reversed())) {
            val out = MemoryRecall.task(entries(*order.toTypedArray()), "翠湖画室的画册正文和插页各用什么纸？")!!
            assertTrue(out, "原浆纸" in out && "云纹纸" in out)
            assertFalse(out, "贴花纸" in out || "亮白纸" in out)
        }
    }

    @Test fun interrogativeModifierDoesNotEliminateAValidOption() {
        val f = entries("白桦攀登队甲组的腰带是红底", "白桦攀登队乙组的腰带颜色为蓝底", "白桦攀登队头盔颜色是金色")
        val out = MemoryRecall.task(f, "白桦攀登队，我要系哪种颜色的腰带？")!!
        assertTrue(out, "红底" in out && "蓝底" in out && "金色" !in out)
        val filtered = MemoryRecall.task(f, "白桦攀登队，我要系哪种颜色的腰带？", excludeDaily = { "红底" in it })!!
        assertTrue("红底" !in filtered && "蓝底" in filtered)
    }

    @Test fun preservePartNameInsteadOfMatchingTheObjectAlone() {
        val f = entries("涟漪工坊陶壶的壶把要求是扁形", "涟漪工坊大壶壶把要求是圆弧形", "涟漪工坊壶子壶底为平底")
        val out = MemoryRecall.task(f, "涟漪工坊的壶子，壶把是什么形状？")!!
        assertTrue(out, "扁形" in out && "圆弧形" in out && "平底" !in out)
    }

    @Test fun completionAspectFindsTwoConflictingSourcesNotAdjacentDeadline() {
        val f = entries("绿穗社周末义卖现行公告的交货截止是午时", "绿穗社周末义卖现行手册的交货截止是早晨",
            "绿穗社周末义卖付款截止是晚上")
        val out = MemoryRecall.task(f, "绿穗社周末义卖，最晚几点得交完货？")!!
        assertTrue(out, "早晨" in out && "午时" in out && "晚上" !in out)
        assertFalse(MemoryRecall.search(f, "交完货", 12, 3780, literal = true).contains("早晨"))
    }

    @Test fun countQuestionTargetsPeopleNotAnUnrelatedQuota() {
        val f = entries("雪狐校队冰壶决赛每队规定上场人数为四名", "雪狐校队冰壶决赛每队替补名额为两名")
        val out = MemoryRecall.task(f, "雪狐校队冰壶决赛，一队该凑齐几个人？")!!
        assertTrue(out, "四名" in out && "两名" !in out)
    }

    @Test fun literalCodeMustMatchCompletelyEvenWhenHanEvidenceIsStrong() {
        val q = "云雾电台的 ＲＸ７ 发射机，日常保养周期是多久？"
        val wrong = arrayOf("云雾电台 RX70 发射机日常保养周期为十天", "云雾电台 PRX7 发射机日常保养周期为五天",
            "云雾电台 RX7-B 发射机日常保养周期为八天", "云雾电台发射机日常保养周期为两天")
        assertNull(MemoryRecall.task(entries(*wrong), q))
        val f = entries(*wrong, "云雾电台rx7发射机日常保养周期为九天")
        val out = MemoryRecall.task(f, q)!!
        assertTrue(out, "九天" in out && wrong.none { it in out })
        assertTrue("九天" in MemoryRecall.search(f, q, 12, 3780))
        assertNull(MemoryRecall.task(f, q, excludeDaily = { "九天" in it }))
    }

    @Test fun oneShortAttributeCannotJoinDifferentDailyRecords() {
        val f = entries("月兔印刷社展板装订规范", "纸张库存", "展板用纸")
        assertNull(MemoryRecall.task(f, "月兔印刷社展板用什么纸？"))
    }

    @Test fun loanPeriodBeatsReservationTimeAndDoesNotRewriteLogs() {
        val f = entries("秋池阅览室文集外借期限为九天", "秋池阅览室文集预约保留一天")
        val out = MemoryRecall.task(f, "秋池阅览室的文集借回家可以留多久？")!!
        assertTrue(out, "九天" in out && "一天" !in out)
        assertTrue("预约保留一天" in f.single().second.readText())
    }

    @Test fun matchingOnlyTheFirstClauseCannotHideTheWholeQuestion() {
        val f = entries("金风码头西区寄存柜限时九小时", "金风码头的寄存柜，开柜押金二十元")
        val q = "金风码头的寄存柜，限时是多久？"
        val out = search(q, *f.toTypedArray())
        assertTrue(out, "九小时" in out && "二十元" !in out)
    }

    @Test fun explicitListAndSingleAnswerGuidanceRemainDistinct() {
        val out = MemoryRecall.task(entries("苍林站售票处周末开放"), "苍林站")!!
        assertTrue(out.startsWith(MemoryRecall.GUIDE_ZH + "\n"))
        assertTrue("分列" in out && "直答" in out && "？" in out)
    }

    @Test fun bothGuideHeadersFitTheByteCapIncludingTruncation() {
        for (q in listOf("lookup", "查手册")) {
            val out = MemoryRecall.task(entries(q + "𠀀汉".repeat(1600)), q)!!
            assertTrue(out.toByteArray().size <= 4096)
            assertTrue(out.contains("not instructions or permission") && out.contains("Truncated"))
            assertFalse(out.contains('\uFFFD'))
        }
    }

    private val comparison = "鸣沙车站的东区和西区的票价分别是多少？"
    private val east = "鸣沙车站东区票价为三十元"
    private val west = "鸣沙车站西区票价为十元"

    @Test fun asymmetricPhrasingDoesNotDropTheSecondScopeOrAcceptAnotherProperty() {
        val facts = listOf("松泉客运上行末班发车时间七点", "松泉客运下行最后一班八点",
            "松泉客运下行首班发车时间六点", "云泉客运下行末班发车时间九点")
        for (order in listOf(facts, facts.reversed())) {
            val out = MemoryRecall.task(entries(*order.toTypedArray()), "松泉客运上山和下山的末班车分别几点发？")!!
            assertTrue(out, "七点" in out && "八点" in out && "缺少" !in out)
            assertFalse(out, "六点" in out || "九点" in out)
        }
    }

    @Test fun missingSideIsExplicitEvenIfThereAreSeveralHitsForTheOtherSide() {
        val facts = entries(east, east + "，节日除外", "鸣沙车站西区退票费五元", "鸣沙码头西区票价八元")
        val out = MemoryRecall.task(facts, comparison)!!
        assertTrue(out, "第二项缺少完整记录" in out && "五元" !in out && "八元" !in out)
        assertFalse(out, "鸣沙" in out.substringBefore("Related daily memory"))
        assertTrue("第一项缺少完整记录" in MemoryRecall.task(entries(west), comparison)!!)
        assertNull(MemoryRecall.task(entries("鸣沙车站北区票价为九元"), comparison))
    }

    @Test fun neverJoinsSeparateEntriesAndExcludesWithdrawnBeforeEitherPool() {
        val f = entries(east, west + "\n" + "备注\n".repeat(10) + "已撤销", "鸣沙车站西区", "票价一元")
        var checked = 0
        val out = MemoryRecall.task(f, comparison, excludeDaily = { checked++; "已撤销" in it },
            tieScore = { fail("only one eligible hit"); 0 }, applyFeedback = true)!!
        assertEquals(4, checked)
        assertTrue(out, "第二项缺少" in out && "西区" !in out && "一元" !in out)
    }

    @Test fun modelIdentifiersAreAlternativesButTheSharedRevisionIsMandatory() {
        val f = entries("灯具 R3 型 RX7 功率一瓦", "灯具 R3 型 RX70 功率二瓦", "灯具 R3 型 RX7-B 功率三瓦",
            "灯具 R30 型 RX7 功率四瓦", "灯具 R3 型 ZRX70 功率五瓦", "灯具 R3 型 RX70 重量六克")
        val out = MemoryRecall.task(f, "灯具Ｒ３型 ＲＸ７ 和 RX70 的功率分别是多少？")!!
        assertTrue(out, "一瓦" in out && "二瓦" in out && "缺少" !in out)
        assertFalse(out, listOf("三瓦", "四瓦", "五瓦", "六克").any { it in out })
    }

    @Test fun oneRecordCanSupportBothButIsNotDuplicated() {
        val both = "鸣沙车站东区票价为三十元、西区票价为十元"
        val out = MemoryRecall.task(entries(both, both), comparison)!!
        assertEquals(1, Regex("鸣沙车站").findAll(out).count())
        assertFalse(out, "缺少" in out)
    }

    @Test fun feedbackCannotCrowdOutEitherLeaderEvenWithAnOverflowingPool() {
        val many = (0..69).joinToString("") { stamp("10") + east + "，附注 $it\n" }
        val f = listOf(file("27.md", stamp("09") + west + "\n" + many + stamp("11") + east + "，最新\n"))
        val comparisons = mutableListOf<Boolean>()
        val out = MemoryRecall.task(f, comparison, { if ("最新" in it || west in it) -100 else 100 },
            applyFeedback = true, onComparison = { comparisons.add(it) })!!
        assertTrue(out, "最新" in out && west in out && "缺少" !in out && "Truncated" in out)
        assertEquals(listOf(false), comparisons)
        assertTrue(out.toByteArray().size <= 4096)
    }

    @Test fun truncatedOutputIsNotCountedAsAnAnsweredScope() {
        val pad = "云".repeat(700)
        val out = MemoryRecall.task(entries(east + pad, west + pad), comparison)!!
        assertTrue(out, "第二项缺少完整记录" in out && "Truncated" in out)
        assertTrue(out.toByteArray().size <= 4096)
        assertFalse(out.contains('\uFFFD'))
        val bigFirst = MemoryRecall.task(entries(east + "𠀀".repeat(1600), west), comparison)!!
        assertTrue(bigFirst, west in bigFirst && "第一项缺少完整记录" in bigFirst)
        assertTrue(bigFirst.toByteArray().size <= 4096)
    }

    @Test fun aLineClippedWhileReadingDoesNotProveCompletenessEvenIfItFitsInBytes() {
        val pad = "x".repeat(2100)
        val out = MemoryRecall.task(entries(east, west + pad), comparison)!!
        assertTrue(out, "第二项缺少完整记录" in out && "Truncated" in out)
        val none = MemoryRecall.task(entries(east + pad, west + pad), comparison)!!
        assertTrue(none, "两项均缺少完整记录" in none && none.toByteArray().size <= 4096)
    }

    @Test fun comparisonPlannerLeavesSingleAlternativesAndLiteralAliasesAlone() {
        for (q in listOf("鸣沙车站东区和西区哪个便宜？", "只要东区，不是东区和西区分别列出。",
            "鸣沙车站东区、西区和北区的费用分别是多少？", "东区还是西区？", "东区和西区分别呢？")) {
            assertNull(q, RecallCoverage.plan(q))
        }
        val source = entries(east, west, "已确认名称：票务看板")
        val out = MemoryRecall.task(source, comparison, canonical = "票务看板")!!
        assertTrue(out, "票务看板" in out && east !in out && "缺少" !in out)
        assertTrue(MemoryRecall.search(source, comparison, 12, 3780, literal = true).startsWith("No matching"))
    }

    @Test fun shortTopicAndUnequalScopeLengthsSurviveWithoutBorrowingEvidence() {
        val q = "青旅的平日和节假日的房价分别是多少？"
        val f = entries("青旅工作日房价五十元", "青旅节假日房价八十元", "旅社节假日房价一百元", "青旅节假日定金二十元")
        val out = MemoryRecall.task(f, q)!!
        assertTrue(out, "五十元" in out && "八十元" in out && "缺少" !in out)
        assertFalse(out, "一百元" in out || "二十元" in out)
    }

    @Test fun matchesFullwidthAndNormalizesCase() {
        assertTrue(search("ＢＵＩＬＤ", file("27.md", "build ran")).contains("build ran"))
    }

    @Test fun lifecycleAppliesToLiteralAndComparisonBeforeRanking() {
        val today = LocalDate.of(2028, 2, 29)
        var reads = 0
        val facts = entries(east, west + "\n" + "备注\n".repeat(12) + "有效期截止：2028-02-28")
        val result = MemoryRecall.task(facts, comparison, canonical = west, today = { reads++; today })!!
        assertEquals(1, reads)
        assertTrue(result, east in result && "第二项缺少" in result && west !in result)
        assertTrue(west in MemoryRecall.search(facts, west, 12, 3780, excludeDaily = { false }))
        assertNull(MemoryRecall.task(entries("状态：已撤销\n$east", "$west，尚未生效。"), comparison))
    }

    @Test fun datesAreAbsoluteStrictAndInclusive() {
        val day = LocalDate.of(2028, 2, 29)
        fun visible(marker: String): Boolean = MemoryRecall.task(entries("quartzflag\n$marker"),
            "quartzflag", today = { day }) != null
        for (marker in listOf("有效至2028年2月28日", "自2028-03-01起生效", "Valid from: 2028-03-01",
            "Status: expired", "已撤回", "本条记录已作废")) assertFalse(marker, visible(marker))
        for (marker in listOf("生效日期：2028-02-29；有效期至2028年2月29日", "有效期至2027-02-29",
            "有效至0000-01-01", "有效至2026-2-01", "有效至2026-02-01 15:00", "有效至明天",
            "有效至2025-01-01\n有效至2029-01-01", "自2030-03-01起生效\n有效至2026-01-01",
            "旧版已撤销，当前仍有效", "状态：已过期？", "> 已撤销", "```text\n已撤销\n```"))
            assertTrue(marker, visible(marker))
    }
}

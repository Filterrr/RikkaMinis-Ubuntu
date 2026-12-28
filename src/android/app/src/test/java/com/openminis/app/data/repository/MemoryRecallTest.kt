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

    @Test fun matchesFullwidthAndNormalizesCase() {
        assertTrue(search("ＢＵＩＬＤ", file("27.md", "build ran")).contains("build ran"))
    }
}

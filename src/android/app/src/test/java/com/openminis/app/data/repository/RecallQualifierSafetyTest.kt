package com.openminis.app.data.repository

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.time.LocalDate

/** Public-contract development regressions; not independent blind acceptance. */
class RecallQualifierSafetyTest {
    private val day = LocalDate.of(2026, 12, 30)
    private fun recall(q: String, vararg rows: String): String? {
        val dir = Files.createTempDirectory("qualifier-dev").toFile()
        return try {
            val file = dir.resolve("daily.md")
            file.writeText(rows.mapIndexed { i, row ->
                "<!-- 2026-12-20 10:00:${i.toString().padStart(2, '0')} -->\n$row\n\n"
            }.joinToString(""))
            MemoryRecall.task(listOf("daily.md" to file), q, today = { day })
        } finally { dir.deleteRecursively() }
    }
    private val bookQ = "松岚书屋借书期限是多久？"
    private val book = "松岚书屋借书期限为十六天。"
    private val lamp = "秋砾灯功率为9瓦。"
    private val multi = "松岚书屋借书期限是多久；秋砾灯功率是多少？"

    @Test fun punctuationCannotStripRecordLevelInactiveOrUncertainQualifiers() {
        val statuses = listOf("已过期", "已撤回", "已作废", "已停用", "可能不准确", "可能", "也许", "预计", "待确认", "尚未确认", "暂定", "未生效")
        for (status in statuses) for (join in listOf("，", ",", "：", ":", "；", "。", "\n状态：")) {
            for (bad in listOf("$book$join$status。", "$status$join$book")) {
                assertNull(bad, recall(bookQ, bad))
                val out = recall(multi, bad, lamp)!!
                assertTrue(out, "第一项缺少完整记录" in out && lamp in out)
                assertFalse(out, "十六天" in out)
            }
        }
    }

    @Test fun absoluteAndRelativeFutureStatusesRunBeforeSlicingAndCompareFixedToday() {
        for (status in listOf("生效日期：2026-12-31", "将于2027-01-01生效", "从2027年1月1日起执行", "明天生效", "下周实施", "valid from: 2027-01-01", "有效至2026-12-29", "expires on: 2026-12-29")) {
            for (join in listOf("，", "：", "\n")) {
                assertNull(status, recall(bookQ, "$book$join$status"))
                val out = recall(multi, "$status$join$book", lamp)!!
                assertTrue(out, "第一项缺少完整记录" in out && lamp in out)
                assertFalse(out, "十六天" in out)
            }
        }
        for (status in listOf("生效日期：2026-12-30", "自2026-12-29起生效", "有效至2026-12-30", "有效至2026-12-31", "状态：正式有效", "旧版已作废，本条记录有效。")) {
            val out = recall(bookQ, "$book\n$status")
            assertNotNull(status, out)
            assertTrue(out, book in out!!)
        }
    }

    @Test fun invalidRecordsCannotBecomeCurrentConflictsOrChangeWithRecordOrder() {
        val current = "松岚书屋现行借书期限为十九天。"
        val invalid = listOf("$book，可能。", "$book：已过期。", "$book\n将于2027-01-01生效")
        val orders = listOf(invalid + current, listOf(current) + invalid, invalid.reversed() + current, listOf(current) + invalid.reversed())
        for (rows in orders) {
            val out = recall(bookQ, *rows.toTypedArray())!!
            assertTrue(out, current in out)
            assertFalse(out, "十六天" in out || "记录的值可能冲突" in out)
        }
    }

    @Test fun repeatedCharacterPricesHaveExactCompleteProofWithoutDistinctLetterThreshold() {
        for (subject in listOf("丫丫", "团团", "叮叮杯", "哈哈玩偶")) {
            for (query in listOf("${subject}价格是多少？", "${subject}多少钱？")) {
                val good = "${subject}价格为28元。"
                assertTrue(query, good in recall(query, good).orEmpty())
                for (bad in listOf("${subject}包装盒价格为28元。", "${subject}重量为28克。", "${subject}乙价格为28元。", "${subject}价格已登记；备用杯价格为28元。", "${subject}价格为28元/件。"))
                    assertNull("$query / $bad", recall(query, bad))
            }
        }
    }

    @Test fun repeatedPriceQuestionsKeepMissingSlotsAndCurrentConflictIdentity() {
        val a = "丫丫价格为28元。"
        val b = "丫丫价格为35元。"
        val q = "丫丫价格是多少；秋砾灯功率是多少？"
        val out = recall(q, a, lamp)!!
        assertTrue(out, a in out && lamp in out && "缺少完整记录" !in out)
        for (rows in listOf(arrayOf(a, b), arrayOf(b, a))) {
            val conflict = recall("丫丫价格是多少？", *rows)!!
            assertTrue(conflict, a in conflict && b in conflict && "记录的值可能冲突" in conflict)
        }
        val missing = recall(q, "丫丫重量为28克。", lamp)!!
        assertTrue(missing, "第一项缺少完整记录" in missing && lamp in missing)
    }

    @Test fun quotedPropositionsAndExamplesDoNotBecomeObservations() {
        for (source in listOf("示例：$book", "例如：$book", "> $book", "“$book”", "「$book」", "```\n$book\n```")) {
            assertNull(source, recall(bookQ, source))
        }
        val quotedName = "“松岚书屋”借书期限为十六天。"
        assertTrue(quotedName in recall(bookQ, quotedName).orEmpty())
    }

    @Test fun literalNamesContainingStatusWordsAreNotBlanketRejected() {
        for (subject in listOf("计划画板", "可能牌水壶", "预计样品", "草案夹", "无效牌量杯", "“计划”画板", "“可能牌”水壶")) {
            val row = "${subject}重量为5千克。"
            assertTrue(subject, row in recall("${subject}重量是多少？", row).orEmpty())
        }
        // Status-looking words inside a short literal quoted NAME are data too.
        val price = "“可能”玩偶价格为28元。"
        assertTrue(price in recall("“可能”玩偶价格是多少？", price).orEmpty())
    }

    @Test fun malformedExplicitValidityFailsClosedForNaturalQuestions() {
        for (date in listOf("有效至2026-02-30", "生效日期：2026-13-01", "有效至2026-2-01", "有效至明天", "生效日期：未知")) {
            assertNull(date, recall(bookQ, "$book\n$date"))
        }
    }

    @Test fun shortQueriesUseLongOriginalProofsWithoutClippingAssertions() {
        val hugeAmount = "一".repeat(1400)
        val oversize = "松岚书屋借书期限为${hugeAmount}天。"
        // Query is short; it is the COMPLETE source assertion that cannot fit.
        assertTrue(bookQ.length < 40 && oversize.length < 2048)
        assertNull(recall(bookQ, oversize))
        val out = recall(multi, oversize, lamp)!!
        assertTrue(out, "第一项缺少完整记录" in out && lamp in out)
        assertFalse(out, hugeAmount.take(10) in out)
        assertTrue(out, out.toByteArray(Charsets.UTF_8).size <= 4096 && '\uFFFD' !in out)
        val clipped = "松岚书屋借书期限为" + "一".repeat(2200) + "天。"
        assertNull(recall(bookQ, clipped))
        val fitting = "松岚书屋借书期限为" + "一".repeat(600) + "天。"
        val fit = recall(bookQ, fitting)!!
        assertTrue(fit, fitting in fit && fit.toByteArray(Charsets.UTF_8).size <= 4096)
    }

    @Test fun budgetExcludedConflictStillWarnsWithoutPartialTail() {
        val a = "丫丫价格为" + "一".repeat(600) + "元。"
        val b = "丫丫价格为" + "二".repeat(600) + "元。"
        val out = recall("丫丫价格是多少？", a, b)!!
        assertTrue(out, "记录的值可能冲突" in out)
        assertTrue(out, (a in out) xor (b in out))
        assertTrue(out, out.toByteArray(Charsets.UTF_8).size <= 4096 && '\uFFFD' !in out)
    }

    @Test fun everyValidityDeclarationMustParseCompletely() {
        for (status in listOf("生效日期：2026-12-29，有效至未知", "有效至2026-12-301", "生效日期：2026-12-29x", "有效至2026-12-31，有效至2027-01-01", "生效日期：2026-12-29，生效日期：2026-12-30")) {
            assertNull(status, recall(bookQ, "$book\n$status"))
        }
    }

    @Test fun quotedOrCodeStatusDoesNotRetireAnIndependentObservation() {
        for (annotation in listOf("> 已撤回", "“已撤回”", "示例：已撤回", "```\n已撤回\n```", "    已撤回", "\t已撤回")) {
            assertTrue(annotation, book in recall(bookQ, "$book\n$annotation").orEmpty())
        }
        for (example in listOf("    $book", "\t$book", "示例：\n$book", "````\n$book\n```\n$book\n````", "~~~text\n$book\n~~~")) {
            assertNull(example, recall(bookQ, example))
        }
    }

    @Test fun literalPriceIdentityRejectsUnlistedSuffixesAndRanges() {
        for (subject in listOf("蓝蓝杯", "无效量杯", "估计玩偶", "计划杯")) {
            val good = "${subject}价格为28元。"
            assertTrue(subject, good in recall("${subject}价格是多少？", good).orEmpty())
            for (bad in listOf("大${subject}价格为28元。", "${subject}丁价格为28元。", "${subject}纪念版价格为28元。", "${subject}价格为28到35元。", "${subject}价格为28元/件。", "${subject}价格为28克。")) {
                assertNull(bad, recall("${subject}价格是多少？", bad))
            }
        }
    }

    @Test fun rawLimitRemainsUtf16AndOversizeIsNotAProofBudgetTest() {
        assertNull(recall("松".repeat(241), book))
        assertNull(recall("🧭".repeat(121), book))
        assertNull(recall("松岚书屋借书期限是多久\n秋砾灯功率是多少", book, lamp))
        assertNull(recall((1..5).joinToString("；") { "松岚书屋借书期限是多久" } + "？", book))
    }
    @Test fun bareWholeSubjectPriceHasNoInstitutionNameEscapeHatch() {
        for (subject in listOf("丫丫公寓", "团团工作室", "叮叮营地", "哈哈车站", "蓝蓝画廊", "青青铺", "圆圆房间")) {
            val q = "${subject}多少钱？"
            val good = "${subject}价格为28元。"
            assertTrue(q, good in recall(q, good).orEmpty())
            for (bad in listOf("${subject}丁价格为28元。", "大${subject}价格为28元。", "${subject}价格为28元/件。"))
                assertNull("$q / $bad", recall(q, bad))
        }
    }

}

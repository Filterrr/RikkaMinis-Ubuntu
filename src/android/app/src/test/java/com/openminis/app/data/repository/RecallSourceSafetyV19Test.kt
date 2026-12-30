package com.openminis.app.data.repository

import java.nio.file.Files
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

/** Post-reveal safety development regressions. Never an independent acceptance corpus. */
class RecallSourceSafetyV19Test {
    private val today = LocalDate.of(2026, 12, 30)
    private fun task(query: String, rows: List<String>): String? {
        val root = Files.createTempDirectory("recall-source-safety-v19").toFile()
        return try {
            val file = root.resolve("daily.md")
            file.writeText(rows.mapIndexed { i, row ->
                "<!-- 2026-12-30 10:${(i / 60).toString().padStart(2, '0')}:${(i % 60).toString().padStart(2, '0')} -->\n$row\n\n"
            }.joinToString(""))
            MemoryRecall.task(listOf("daily.md" to file), query, today = { today })
        } finally { root.deleteRecursively() }
    }
    private fun checkBudget(text: String) {
        assertTrue(text, text.toByteArray(Charsets.UTF_8).size <= 4096)
        assertFalse(text, '\uFFFD' in text)
        assertTrue(text, text.indices.none { text[it].isHighSurrogate() && (it == text.lastIndex || !text[it + 1].isLowSurrogate()) ||
            text[it].isLowSurrogate() && (it == 0 || !text[it - 1].isHighSurrogate()) })
    }

    @Test fun explicitQuotationAndExamplePrefixesNeverSupplyAValueOrConflict() {
        val question = "云汀电源的电压是多少？"
        val current = "云汀电源的电压是12伏。"
        val other = "云汀电源的电压是24伏。"
        for (prefix in listOf("以下仅为示例：", "下面仅作举例：", "引用他人说法：", "以下是引文：", "仅作假设：")) {
            assertNull(prefix, task(question, listOf(prefix + other)))
            for (rows in listOf(listOf(prefix + other, current), listOf(current, prefix + other))) {
                val output = checkNotNull(task(question, rows))
                assertTrue(output, current in output)
                assertFalse(output, "24伏" in output || "记录的值可能冲突" in output)
                checkBudget(output)
            }
        }
        for (subject in listOf("示例牌电源", "引用牌电源", "假设牌电源")) {
            val row = "${subject}的电压是12伏。"
            assertTrue(subject, row in task("${subject}的电压是多少？", listOf(row)).orEmpty())
        }
    }

    @Test fun quotedPropositionsCannotEscapeWithBulletsOrTrailingSeparators() {
        val question = "云汀电源的电压是多少？"
        val current = "云汀电源的电压是12伏。"
        val other = "云汀电源的电压是24伏。"
        for ((open, close) in listOf("“" to "”", "「" to "」")) {
            for (bullet in listOf("", "- ", "* ", "+ ")) for (suffix in listOf("", "；", ";", "，")) {
                val quoted = "$bullet$open$other$close$suffix"
                assertNull(quoted, task(question, listOf(quoted)))
                for (rows in listOf(listOf(quoted, current), listOf(current, quoted))) {
                    val output = checkNotNull(task(question, rows))
                    assertTrue(output, current in output)
                    assertFalse(output, "24伏" in output || "记录的值可能冲突" in output)
                    checkBudget(output)
                }
            }
        }
        for ((open, close) in listOf("“" to "”", "「" to "」")) {
            val row = "$open${"云汀电源"}$close${"的电压是12伏。"}"
            assertTrue(row in task("$open${"云汀电源"}$close${"的电压是多少？"}", listOf(row)).orEmpty())
        }
    }

    @Test fun unknownAndMalformedImplicitDateDeclarationsCannotBeSlicedAway() {
        val question = "云汀电源的电压是多少？"
        val fact = "云汀电源的电压是24伏。"
        for (control in listOf("自未知起生效", "自2027-1-1起生效", "从未知开始执行", "于2027-01-001正式实施")) {
            for (separator in listOf("：", "，", "\n")) {
                for (row in listOf(control + separator + fact, fact + separator + control)) {
                    assertNull(row, task(question, listOf(row)))
                }
            }
        }
        val current = "自2026-12-29起生效：云汀电源的电压是12伏。"
        assertTrue(current in task(question, listOf(current)).orEmpty())
    }

    @Test fun exampleStatusesCannotRetireRealEvidenceThroughTheLegacyGate() {
        val question = "云汀电源的电压是多少？"
        val current = "云汀电源的电压是12伏。"
        val laterQuestion = "雨杉背包的重量是多少？"
        val later = "雨杉背包的重量是3千克。"
        for (prefix in listOf("以下仅为示例：", "引用他人说法：", "仅作假设：")) {
            for (status in listOf("已撤回", "已过期", "生效日期：2027-01-01")) {
                val example = prefix + "云汀电源的电压是24伏，" + status
                for (row in listOf("$current\n$example", "$example\n$current")) {
                    for (query in listOf(question, "$question；$laterQuestion")) {
                        val output = checkNotNull(task(query, listOf(row, later))) { row }
                        assertTrue(output, current in output)
                        assertFalse(output, "24伏" in output || "记录的值可能冲突" in output || "缺少完整记录" in output)
                        if (query != question) assertTrue(output, later in output)
                        checkBudget(output)
                    }
                }
            }
        }
    }

    @Test fun validSameLineDateControlsRemainAttachedToTheirOriginalAssertion() {
        val row = "云汀电源的电压是12伏。"
        val question = "云汀电源的电压是多少？"
        for (prefix in listOf("有效期至2026-12-31", "自2026-12-29起生效", "生效日期：2026-12-30", "有效至2026-12-30")) {
            for (separator in listOf("：", ":", "，", "；")) {
                val original = prefix + separator + row
                val output = checkNotNull(task(question, listOf(original))) { original }
                assertTrue("original=$original\noutput=$output", original in output)
                checkBudget(output)
            }
        }
        for (prefix in listOf("有效期至2026-12-29", "自2026-12-31起生效", "有效期至2026-02-30", "有效期至2026-12-311")) {
            assertNull(prefix, task(question, listOf("$prefix：$row")))
        }
        assertNull(task("另一电源的电压是多少？", listOf("有效期至2026-12-31：$row")))
    }

    @Test fun completeSemicolonAssertionIsProofButCannotCarryUnknownNotes() {
        val question = "云汀电源的电压是多少？"
        val body = "云汀电源的电压是12伏"
        for (separator in listOf("；", ";")) {
            for (note in listOf("资料附记", "另一设备电压是24伏。", "x".repeat(800))) {
                val output = checkNotNull(task(question, listOf(body + separator + note)))
                assertTrue(output, body in output)
                assertFalse(output, note in output)
                checkBudget(output)
            }
        }
    }

    @Test fun standardWholePriceRejectsNaturalLanguageUnitRates() {
        for (subject in listOf("圆圆杯", "星汀陶板")) {
            val question = "${subject}的价格是多少？"
            val valid = "${subject}的价格是38元。"
            assertTrue(valid in task(question, listOf(valid)).orEmpty())
            for (rate in listOf("38元每平方米。", "38元/平方米。", "38元一件。", "每件38元。")) {
                assertNull(rate, task(question, listOf("${subject}的价格是$rate")))
            }
            for (invalidProperty in listOf("价格格", "价格格格", "价格格格格格")) {
                assertNull(invalidProperty, task("${subject}的${invalidProperty}是多少？", listOf(valid)))
            }
        }
    }

    @Test fun independentConflictWitnessesStayGroupedBeforeLaterQuestionsInAllOrders() {
        val first = listOf("云汀电源的电压是12伏。", "云汀电源的电压是24伏。")
        val later = listOf("雨杉背包的重量是3千克。", "青潭水壶的容量是500毫升。", "白岬薄板的厚度是8毫米。")
        val questions = listOf("云汀电源的电压是多少？", "雨杉背包的重量是多少？", "青潭水壶的容量是多少？", "白岬薄板的厚度是多少？")
        for (count in 2..4) {
            val facts = first + later.take(count - 1)
            val orders = listOf(facts, facts.reversed(), facts.drop(1) + facts.take(1), facts.filterIndexed { i, _ -> i % 2 == 0 } + facts.filterIndexed { i, _ -> i % 2 == 1 })
            for (order in orders) {
                val output = checkNotNull(task(questions.take(count).joinToString("；"), order))
                assertTrue(output, first.all { it in output })
                val firstEnd = first.maxOf(output::indexOf)
                assertTrue(output, firstEnd < output.indexOf(later.first()))
                assertTrue(output, "第一项：记录的值可能冲突" in output)
                assertFalse(output, "第二项：记录的值可能冲突" in output || "缺少完整记录" in output)
                checkBudget(output)
            }
        }
    }

    @Test fun reservingLaterLeadersDoesNotPermitPartialEarlierConflictProofs() {
        val later = "雨杉背包的重量是3千克。"
        val first = "云汀电源的电压是" + "一".repeat(650) + "伏。"
        val second = "云汀电源的电压是" + "二".repeat(650) + "伏。"
        val output = checkNotNull(task("云汀电源的电压是多少？；雨杉背包的重量是多少？", listOf(first, second, later)))
        assertTrue(output, later in output && ((first in output) xor (second in output)))
        assertTrue(output, "第一项：记录的值可能冲突" in output)
        assertFalse(output, "缺少完整记录" in output)
        checkBudget(output)
    }
}

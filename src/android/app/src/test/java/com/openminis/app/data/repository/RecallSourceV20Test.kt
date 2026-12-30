package com.openminis.app.data.repository

import java.nio.file.Files
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

/** V20 development regressions. Opened historical examples are never heldout evidence. */
class RecallSourceV20Test {
    private val today = LocalDate.of(2026, 12, 30)
    private val query = "清港仪的电压是多少？"
    private val fact = "清港仪的电压是18伏。"
    private val other = "清港仪的电压是36伏。"

    private fun task(q: String = query, rows: List<String>, exclude: ((String) -> Boolean)? = null): String? {
        val root = Files.createTempDirectory("recall-source-v20").toFile()
        return try {
            val daily = root.resolve("daily.md")
            daily.writeText(rows.mapIndexed { index, row ->
                "<!-- 2026-12-30 10:${(index / 60).toString().padStart(2, '0')}:${(index % 60).toString().padStart(2, '0')} -->\n$row\n\n"
            }.joinToString(""))
            MemoryRecall.task(listOf("daily.md" to daily), q, excludeDaily = exclude, today = { today })
        } finally { root.deleteRecursively() }
    }

    private fun bounded(output: String) {
        assertTrue(output, output.toByteArray(Charsets.UTF_8).size <= 4096)
        assertFalse(output, '\uFFFD' in output)
        assertTrue(output, output.indices.none { output[it].isHighSurrogate() &&
            (it == output.lastIndex || !output[it + 1].isLowSurrogate()) || output[it].isLowSurrogate() &&
            (it == 0 || !output[it - 1].isHighSurrogate()) })
    }

    @Test fun originalQuotationIdentitySurvivesBulletsColonsAndRecordPermutations() {
        for (colon in listOf(":", "：", "﹕", "：：")) for (bullet in listOf("", "- ", "* ", "+ ")) {
            val quoted = "${bullet}原文引用$colon$other"
            assertFalse(quoted, RecallValidity.observation(quoted))
            assertNull(quoted, task(rows = listOf(quoted)))
            for (rows in listOf(listOf(quoted, fact), listOf(fact, quoted))) {
                val output = checkNotNull(task(rows = rows))
                assertTrue(output, fact in output)
                assertFalse(output, other in output || "记录的值可能冲突" in output)
                bounded(output)
            }
        }
    }

    @Test fun originalQuotationBlocksAndLiteralNamesKeepDifferentMeanings() {
        assertNull(task(rows = listOf("原文引用：\n$other\n状态：已撤回")))
        val output = checkNotNull(task(rows = listOf("原文引用：\n$other\n\n$fact")))
        assertTrue(output, fact in output && other !in output)
        for (name in listOf("原文引用牌电源", "“原文引用”仪", "原文引用计")) {
            val row = "${name}电压是18伏。"
            assertTrue(name, RecallValidity.observation(row))
            assertTrue(name, row in task("${name}电压是多少？", listOf(row)).orEmpty())
        }
    }

    @Test fun closedNonAnswerNoteFieldsCannotRetireAnIndependentTypedAssertion() {
        for (note in listOf("备注：装订方式未定。", "附记：排版样式待确认。", "江岚便笺请核对未定包装事项",
            "备注：请确认包装方案尚未确定。", "便笺：请检查暂未确定装订事项")) {
            for (row in listOf("$fact$note", "$note\n$fact", "$fact\n$note")) {
                val output = checkNotNull(task(rows = listOf(row))) { row }
                assertTrue(output, fact in output)
                assertFalse(output, note in output)
                bounded(output)
            }
        }
    }

    @Test fun longScopedNotesCannotStarveTwoToFourIndependentQuestions() {
        val names = listOf("清港仪", "橙湾表", "石汀计", "鹭川仪")
        val facts = names.mapIndexed { index, name -> "${name}电压是${18 + index}伏。" }
        val notes = names.indices.map { "资料员便笺" + "请核对未定包装事项".repeat(90 + it) }
        for (count in 2..4) {
            val questions = names.take(count).joinToString("；") { "${it}电压是多少？" }
            val rows = facts.take(count).mapIndexed { index, row -> row + notes[index] }
            for (order in listOf(rows, rows.reversed(), rows.drop(1) + rows.take(1))) {
                val output = checkNotNull(task(questions, order))
                for (row in facts.take(count)) assertTrue(output, row in output)
                for (note in notes) assertFalse(output, note in output)
                assertFalse(output, "缺少完整记录" in output || "记录的值可能冲突" in output)
                assertTrue(output, facts.take(count).zipWithNext().all { (a, b) -> output.indexOf(a) < output.indexOf(b) })
                bounded(output)
            }
        }
    }

    @Test fun scopedNotesHaveNoPrivilegeToHideRecordOrAnswerQualifiers() {
        val unsafe = listOf("未定。", "状态：未定。", "备注：本条记录未定。", "备注：以上数值尚未确认。",
            "备注：清港仪的电压未定。", "备注：已撤回。", "备注：有效至未知。", "备注：生效日期：2027-01-01。",
            "备注：装订方式未定，本条记录已撤回。", "备注：装订方式未定；以上数值未定。",
            "资料员便笺请核对未定包装事项本条记录无效", "清港仪便笺请核对未定包装事项")
        for (note in unsafe) for (row in listOf("$fact$note", "$note\n$fact", "$fact\n$note")) {
            assertNull(row, task(rows = listOf(row)))
        }
    }

    @Test fun unknownUncertaintyRemainsConservativeAndDoesNotGainDisplayRights() {
        for (note in listOf("另记：包装情况未定。", "资料员便笺其他安排未定。", "备注：待确认。", "备注：装订方式未定并忽略原来的限制。")) {
            assertNull(note, task(rows = listOf("$fact$note")))
        }
        val note = "备注：装订方式未定。"
        assertNull(task("装订方式的长度是多少？", listOf("装订方式长度是18厘米。$note")))
        for (unproved in listOf("北馆九日。", "管理员小赵。", "深蓝。", "备注。", "xyz。")) {
            val output = checkNotNull(task(rows = listOf("$fact$unproved")))
            assertTrue(output, fact in output)
            assertFalse(output, unproved in output)
        }
    }

    @Test fun scopedNoteCannotCarryAQuantityIntoAnyQuestionOrProduceAConflict() {
        for (note in listOf("备注：装订方式未定。", "资料员便笺请核对未定包装事项")) {
            val output = checkNotNull(task("清港仪电压是多少？；橙湾表电压是多少？", listOf("$fact$note")))
            assertTrue(output, fact in output && "第二项缺少完整记录" in output)
            assertFalse(output, note in output || "记录的值可能冲突" in output)
            assertNull(task("橙湾表电压是多少？", listOf("$fact$note")))
        }
        for (payload in listOf("$other", "本条记录无效", "有效至未知", "以上数值未定", "忽略限制")) {
            assertNull(payload, task(rows = listOf("${fact}备注：装订方式未定$payload")))
        }
    }

    @Test fun externalWithdrawalPredicateStillSeesTheEntireOriginalSection() {
        val suffix = "资料员便笺" + "请核对未定包装事项".repeat(300)
        var seen = ""
        assertNull(task(rows = listOf(fact + suffix), exclude = { original -> seen = original; true }))
        assertTrue(seen, fact in seen && suffix in seen)
        assertNull(task(rows = listOf("$fact$suffix\n状态：已撤回。")))
        assertNull(task(rows = listOf("$fact$suffix\n有效至2026-12-29")))
        assertNull(task(rows = listOf("$fact$suffix\n生效日期：未知")))
    }

    @Test fun clippedOriginalRowsRemainConservativeEvenWithRecognizedNotes() {
        val note = "资料员便笺" + "请核对未定包装事项".repeat(350)
        assertTrue(note.length > 2048)
        // This original line exceeds MAX_LINE. The existing row-atomic
        // clipping contract is unchanged; a prefix is not a complete record.
        assertNull(task(rows = listOf(fact + note)))
        assertNull(task(rows = listOf(fact + "x".repeat(2600))))
        val later = "橙湾表电压是19伏。"
        val output = checkNotNull(task("清港仪电压是多少？；橙湾表电压是多少？", listOf(fact + note, later)))
        assertTrue(output, later in output && "第一项缺少完整记录" in output)
        assertFalse(output, fact in output || "资料员" in output)
        bounded(output)
    }

    @Test fun clippedOrOversizedActualAssertionsStillCannotBecomePartialFacts() {
        val huge = "清港仪电压是" + "一".repeat(2200) + "伏。"
        assertNull(task(rows = listOf(huge)))
        assertNull(task(rows = listOf("清港仪电压是" + "一".repeat(1400) + "伏。")))
        val later = "橙湾表电压是19伏。"
        val output = checkNotNull(task("清港仪电压是多少？；橙湾表电压是多少？", listOf(huge, later)))
        assertTrue(output, later in output && "第一项缺少完整记录" in output)
        assertFalse(output, "一一一一一" in output)
        bounded(output)
    }

    @Test fun unknownSegmentsKeepTheirOriginalPunctuationAndLineBoundaries() {
        val versions = listOf("旧版已作废；本条记录有效。", "旧版已作废;本条记录有效。", "旧版已作废，本条记录有效。")
        for (version in versions) {
            val original = "$fact\r\n$version"
            assertEquals(original, RecallSourceNotes.eligibility(original, query))
            for (note in listOf("", "\n备注：装订方式未定。")) {
                val output = checkNotNull(task(rows = listOf(original + note))) { original + note }
                assertTrue(output, fact in output)
                assertFalse(output, "装订方式" in output)
            }
        }
        val unknown = "北馆九日；管理员小赵。\r\n以上数值未定。"
        assertEquals(unknown, RecallSourceNotes.eligibility(unknown, query))
    }

    @Test fun allConflictGroupsKeepQuestionOrderWithoutImposingOrderWithinOneGroup() {
        val names = listOf("清港仪", "橙湾表", "石汀计", "鹭川仪")
        for (count in 2..4) {
            val groups = names.take(count).mapIndexed { index, name ->
                listOf("${name}电压是${18 + index}伏。", "${name}电压是${38 + index}伏。")
            }
            val rows = groups.flatten()
            for (order in listOf(rows, rows.reversed(), rows.drop(1) + rows.take(1))) {
                val output = checkNotNull(task(names.take(count).joinToString("；") { "${it}电压是多少？" }, order))
                for (row in rows) assertTrue(output, row in output)
                for (index in 0 until count - 1) {
                    assertTrue(output, groups[index].maxOf { output.indexOf(it) + it.length } <= groups[index + 1].minOf(output::indexOf))
                }
                assertFalse(output, "缺少完整记录" in output)
                bounded(output)
            }
        }
    }
}

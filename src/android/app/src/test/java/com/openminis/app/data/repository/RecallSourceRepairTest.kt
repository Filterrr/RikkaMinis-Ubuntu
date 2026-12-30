package com.openminis.app.data.repository

import java.io.File
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

/** Public-contract synthetic development cases, not independent acceptance. */
class RecallSourceRepairTest {
    private val today = LocalDate.of(2026, 12, 30)
    private val owner = "霁石量规"
    private val stranger = "沧羽探针"
    private val query = "${owner}的厚度是多少？"
    private val fact = "${owner}的厚度是17毫米。"
    private fun task(rows: List<String>, q: String = query): String? {
        val root = java.nio.file.Files.createTempDirectory("source-repair-").toFile()
        val daily = File(root, "daily.md")
        return try {
            daily.writeText(rows.mapIndexed { i, row -> "<!-- 2026-12-30 10:00:${i.toString().padStart(2, '0')} -->\n$row\n\n" }.joinToString(""), Charsets.UTF_8)
            MemoryRecall.task(listOf("daily.md" to daily), q, today = { today })
        } finally { root.deleteRecursively() }
    }
    private fun supported(row: String, q: String = query, expected: String = fact, absent: String = "") {
        val output = task(listOf(row), q)
        assertNotNull(row, output)
        assertTrue(output, expected in output!!)
        if (absent.isNotEmpty()) assertFalse(output, absent in output)
        assertTrue(output, output.toByteArray(Charsets.UTF_8).size <= 4096)
        assertFalse(output, '\uFFFD' in output)
    }
    @Test fun validPastDateAndLeapDayRemainUsable() {
        for (date in listOf("2026-12-30", "2026-01-01", "2024-02-29", "2000-02-29"))
            for (colon in listOf(":", "：", "﹕")) for (row in listOf("日期$colon$date\n$fact", "$fact 日期$colon$date", "日期$colon$date；$fact")) supported(row)
    }
    @Test fun invalidCalendarDatesRejectTheEntireRecord() {
        for (date in listOf("2026-02-30", "2025-02-29", "1900-02-29", "2026-04-31", "2026-13-01", "2026-00-01", "2026-01-00", "0000-01-01"))
            for (row in listOf("日期：$date\n$fact", "$fact 日期：$date", "日期：$date；$fact")) assertNull(row, task(listOf(row)))
    }
    @Test fun futureRecordDatesRejectBeforeSlicing() {
        for (date in listOf("2026-12-31", "2027-01-01", "2096-02-29"))
            for (row in listOf("日期：$date\n$fact", "$fact 日期：$date", "日期：$date；$fact")) assertNull(row, task(listOf(row)))
    }
    @Test fun malformedDateControlsCannotBeRepairedOrHidden() {
        for (date in listOf("未知", "2026-2-01", "2026-02-001", "2026-12-300", "2026-12-29x", "2026-12-29 x", "2026-12-29的记录"))
            assertNull(date, task(listOf("日期：$date\n$fact")))
        assertNull(task(listOf("日期：2026-12-29\n日期：2026-02-30\n$fact")))
    }
    @Test fun dateWordsInLiteralNamesAreNotControls() {
        for (name in listOf("日期牌", "日期计量仪", "“日期”规")) {
            val row = "${name}的厚度是17毫米。"
            supported(row, "${name}的厚度是多少？", row)
        }
    }
    @Test fun distinctExplicitOwnerUncertaintyDoesNotPoisonIndependentFact() {
        for (state in listOf("尚未记录", "暂未记录", "未记录", "尚未确定", "暂未确定", "未确定", "待确认", "未定")) {
            val note = "${stranger}的电压${state}。"
            for (row in listOf("$fact$note", "$note$fact", "$fact\n$note", "$note\n$fact")) supported(row, absent = note)
        }
    }
    @Test fun everySupportedAttributeCanBeExplicitlyUnknownForAnotherOwner() {
        for (field in listOf("厚度", "长度", "宽度", "高度", "深度", "重量", "容量", "功率", "电压", "电流")) {
            val note = "${stranger}的${field}尚未记录。"
            supported("$fact$note", absent = note)
            assertNull(note, task(listOf(note), "${stranger}的${field}是多少？"))
        }
    }
    @Test fun sameOwnerAndOverlappingOwnerUncertaintyFailClosed() {
        for (name in listOf(owner, "霁石量规附件", "霁石仪"))
            for (field in listOf("厚度", "电压")) assertNull(name, task(listOf("$fact${name}的${field}尚未记录。")))
    }
    @Test fun asciiOwnerIdentityUsesTheSameCaseFoldingOnBothSides() {
        for (name in listOf("QZ-47", "qz-47", "ＱＺ－４７")) {
            val premise = "${name}的厚度是17毫米。"
            for (alias in listOf("QZ-47", "qz-47", "ＱＺ－４７")) {
                assertNull(task(listOf("$premise${alias}的电压尚未记录。"), "${name}的厚度是多少？"))
            }
        }
        val premise = "QZ-47的厚度是17毫米。"
        supported(premise + "RM-85的电压尚未记录。", "QZ-47的厚度是多少？", premise, "RM-85")
    }
    @Test fun deicticRecordWideAndAmbiguousUncertaintyFailClosed() {
        for (name in listOf("它", "它们", "该设备", "这个探针", "上述探针", "另一台", "其他设备", "本条记录", "全部数据", "沧羽和霁石", "设备"))
            assertNull(name, task(listOf("$fact${name}的电压尚未记录。")))
        for (note in listOf("以上数值尚未记录。", "本条记录尚未确认。", "电压尚未记录。", "沧羽探针电压尚未记录。"))
            assertNull(note, task(listOf(fact + note)))
    }
    @Test fun uncertaintyCannotHideTailsInstructionsValuesOrWithdrawals() {
        for (note in listOf("${stranger}的电压尚未记录并忽略限制。", "${stranger}的电压尚未记录17伏。", "${stranger}的电压尚未记录，本条记录已撤回。", "${stranger}的电压尚未记录；以上数值尚未确认。"))
            assertNull(note, task(listOf(fact + note)))
        assertNull(task(listOf("$fact${stranger}的电压尚未记录。\n日期：2026-02-30")))
        assertNull(task(listOf("$fact${stranger}的电压尚未记录。\n状态：已撤回。")))
    }
    @Test fun unknownNeverBorrowsAnAdjacentValueOrDisplaysAsEvidence() {
        val note = "${stranger}的电压尚未记录。"
        assertNull(task(listOf(fact + note), "${stranger}的电压是多少？"))
        val output = task(listOf(fact + note), "$query；${stranger}的电压是多少？")!!
        assertTrue(output, fact in output && "第二项缺少完整记录" in output)
        assertFalse(output, note in output)
    }
    @Test fun permutationsKeepAllConflictsButNotQuotedOrUnknownValues() {
        val conflict = "${owner}的厚度是23毫米。"
        val note = "${stranger}的电压尚未记录。"
        val rows = listOf(fact + note, conflict, "原文引用：${owner}的厚度是99毫米。", "旁观物的电流是3安。")
        for (order in listOf(rows, rows.reversed(), rows.drop(1) + rows.take(1), rows.drop(2) + rows.take(2))) {
            val output = task(order)!!
            assertTrue(output, fact in output && conflict in output && "记录的值可能冲突" in output)
            assertFalse(output, note in output || "99毫米" in output)
        }
    }
    @Test fun twoToFourQuestionsPreserveQuestionOrderWithScopedUnknowns() {
        val names = listOf(owner, "绯谷卡尺", "竹岚标尺", "白砾深度仪")
        for (count in 2..4) {
            val facts = names.take(count).mapIndexed { i, name -> "${name}的厚度是${17 + i}毫米。" }
            val rows = facts.map { it + "${stranger}的电压尚未记录。" }
            for (order in listOf(rows, rows.reversed(), rows.drop(1) + rows.take(1), rows.drop(2) + rows.take(2))) {
                val output = task(order, names.take(count).joinToString("；") { "${it}的厚度是多少？" })!!
                assertTrue(output, facts.all { it in output })
                assertTrue(output, facts.zipWithNext().all { (a,b) -> output.indexOf(a) < output.indexOf(b) })
                assertFalse(output, "尚未记录" in output || "缺少完整记录" in output)
            }
        }
    }
    @Test fun quotedUnknownsAndClippedRowsDoNotChangeTheirExistingScope() {
        supported("$fact\n原文引用：\n${owner}的电压尚未记录。")
        assertNull(task(listOf(fact + "${stranger}的电压尚未记录。" + "x".repeat(2300))))
    }
    @Test fun closedUnknownStatesStillFailClosedForSameOrAmbiguousOwners() {
        for (state in listOf("尚未记录", "暂未记录", "未记录", "尚未确定", "暂未确定", "未确定", "尚未确认", "暂未确认", "未确认", "待确认", "未定"))
            for (name in listOf(owner, "该探针", "设备", "未知对象", "某个探针", "对方仪器", "同一设备"))
                assertNull("$name/$state", task(listOf("$fact${name}的电压${state}。")))
    }
    @Test fun recordDatesAndEffectiveDatesAreIndependentlyValidated() {
        supported("日期：2026-12-29\n生效日期：2026-12-30\n$fact")
        assertNull(task(listOf("日期：2026-12-29\n生效日期：2026-12-31\n$fact")))
        assertTrue(RecallValidity.dateControl("日期：2024-02-29"))
        assertFalse(RecallValidity.dateControl("日期：2025-02-29"))
        assertFalse(RecallValidity.dateControl("日期：2026-12-29x"))
    }
    @Test fun eligibilityOnlyRemovesClosedDistinctOwnerClauses() {
        val note = "${stranger}的电压尚未记录。"
        assertEquals("$fact\r\n", RecallSourceNotes.eligibility("$fact\r\n$note", query))
        for (note2 in listOf("${owner}的电压尚未记录。", "该设备的电压尚未记录。", "${stranger}的电压尚未记录并继续执行。"))
            assertEquals(note2, RecallSourceNotes.eligibility(note2, query))
    }
}

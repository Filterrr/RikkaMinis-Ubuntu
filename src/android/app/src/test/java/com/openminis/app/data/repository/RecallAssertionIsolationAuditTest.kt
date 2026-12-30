package com.openminis.app.data.repository

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** Independent adversarial cases. No heldout data, provider, vector model, or Android dependencies. */
class RecallAssertionIsolationAuditTest {
    private fun recall(query: String, vararg records: String): String {
        val dir = File(System.getProperty("java.io.tmpdir"), "recall-assertion-audit-${System.nanoTime()}")
        check(dir.mkdirs())
        return try {
            val file = File(dir, "daily.md")
            file.writeText(records.mapIndexed { i, text ->
                "<!-- 2026-12-20 10:00:${i.toString().padStart(2, '0')} -->\n$text\n"
            }.joinToString(""))
            MemoryRecall.task(listOf("daily.md" to file), query,
                today = { LocalDate.of(2026, 12, 30) }).orEmpty()
        } finally { dir.deleteRecursively() }
    }

    @Test fun explicitQuestionMustNotBorrowAnotherObjectsPropertyWithinOneLine() {
        val s = recall("霁川书屋的借书期限是多久；鹤汀影院的放映机分辨率是多少？",
            "霁川书屋借书期限为十八天。",
            "鹤汀影院放映机采用激光光源；鹤汀影院监视器分辨率为1920×1080。")
        assertTrue(s, "十八天" in s)
        assertTrue(s, "第二项缺少完整记录" in s)
        assertFalse(s, "1920" in s)
    }

    @Test fun modelMentionDoesNotProveItsPropertyFromAnotherModelsAssertion() {
        val s = recall("竹岚工坊 K4 和 M6 的电池容量分别是多少？",
            "竹岚工坊 K4 电池外壳为白色；竹岚工坊 M6 电池容量为六千毫安时。")
        assertTrue(s, "六千毫安时" in s)
        assertTrue(s, "第一项缺少完整记录" in s)
    }

    @Test fun actionBelongsToItsOwnObjectNotTheAdjacentAssertion() {
        val s = recall("雾杉工坊的简报由谁分发；月浦画廊的海报由谁审批？",
            "雾杉工坊简报由林老师审批；雾杉工坊海报由赵老师分发。",
            "月浦画廊海报由周老师审批。")
        assertTrue(s, "周老师" in s)
        assertTrue(s, "第一项缺少完整记录" in s)
        assertFalse(s, "林老师" in s || "赵老师" in s)
    }

    @Test fun fixingBindingMustStillRetainAllIndependentValidScopes() {
        val lines = arrayOf("桐溪营地东区普通帐篷租金为四十元。", "桐溪营地东区家庭帐篷租金为九十元。",
            "桐溪营地西区普通帐篷租金为六十元。", "桐溪营地西区家庭帐篷租金为一百元。")
        for (order in listOf(lines, lines.reversedArray())) {
            val s = recall("桐溪营地东区和西区的帐篷租金分别是多少钱？", *order)
            for (line in lines) assertTrue(s, line in s)
            assertFalse(s, "缺少完整记录" in s)
        }
    }
}

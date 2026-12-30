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

    @Test fun sourceControlMarkersAreNeverDecodedOrUsedAsQuoteIndexes() {
        for (digits in listOf("0", "1", "2147483648", "999999999999999999999999999999")) {
            val marker = "\u0001${digits}\u0002"
            for (text in listOf("白枫书屋借书期限为十七天。$marker",
                "（白枫书屋）${marker}借书期限为十七天。",
                "（R7）雁泽工坊 $marker 电池容量为九千毫安时。")) {
                // All non-whitespace source bytes survive splitting; none are
                // interpreted as an index or substituted with another name.
                assertEquals(text, RecallEvidence.assertions(text).joinToString(""))
            }
            val out = recall("白枫书屋借书期限是多久？", "白枫书屋借书期限为十七天。$marker")
            assertTrue(out, "十七天" in out)
            val attested = "（R7）雁泽工坊 $marker 电池容量为九千毫安时。"
            // The original row really names R7: retrieval is valid. The marker
            // must not invent another identifier or duplicate the quoted name.
            val exact = recall("雁泽工坊 R7 的电池容量是多少？", attested)
            assertTrue(exact, "九千" in exact)
            assertFalse(recall("雁泽工坊 R8 的电池容量是多少？", attested).contains("九千"))
        }
    }

    @Test fun quotedNamesModelsAndLocalCorrectionsSurviveBoundaryMasking() {
        for (name in listOf("“白枫书屋”", "「白枫书屋」", "（白枫书屋）")) {
            val source = "${name}借书期限为十七天。"
            assertEquals(listOf(source), RecallEvidence.assertions(source))
            assertTrue(source, "十七天" in recall("白枫书屋借书期限是多久？", source))
        }
        for (model in listOf("（R7）", "(R7)", "R7/2", "R7:2")) {
            val source = "雁泽工坊 $model 电池容量为七千毫安时。"
            assertEquals(listOf(source), RecallEvidence.assertions(source))
            assertTrue(source, "七千" in recall("雁泽工坊 $model 的电池容量是多少？", source))
        }
        val source = "白枫书屋借书期限不是十天，而是十七天。"
        assertEquals(listOf(source), RecallEvidence.assertions(source))
        assertTrue(source, "十七天" in recall("白枫书屋借书期限是多久？", source))
    }

    @Test fun unknownShortClausesNeverRideAlongWithProvedAssertions() {
        val q = "白枫书屋借书期限是多久？"
        val proved = "白枫书屋借书期限为十七天"
        // Not a keyword list: include terse values, names and unknown prose.
        for (unproved in listOf("北馆借书限期九日。", "北馆九日。", "北馆。", "管理员小赵。", "深蓝。", "备注。", "xyz。")) {
            for (source in listOf("$proved；$unproved", "$unproved$proved。")) {
                val out = recall(q, source)
                assertTrue(out, "十七天" in out)
                assertFalse(out, unproved in out)
            }
        }
        val paired = recall("白枫书屋借书期限是多久；栖鹭书屋借书期限是多久？",
            "$proved；北馆九日。", "栖鹭书屋借书期限为十九天。")
        assertTrue(paired, "十七天" in paired && "十九天" in paired)
        assertFalse(paired, "北馆" in paired)
    }

    @Test fun presentationTagsAreClosedAndCannotCarryFacts() {
        for (tag in listOf("最新", "最新。", "附注 0", "附注 69。")) {
            assertTrue(tag, RecallEvidence.presentationTag(tag))
            assertTrue(tag, tag in recall("白枫书屋借书期限是多久？", "白枫书屋借书期限为十七天；$tag"))
        }
        for (text in listOf("最新北馆九日", "最新：北馆九日", "附注 9日", "附注 69 北馆", "附注 9999", "附注 1元", "备注北馆九日")) {
            assertFalse(text, RecallEvidence.presentationTag(text))
            val out = recall("白枫书屋借书期限是多久？", "白枫书屋借书期限为十七天；$text。")
            assertTrue(out, "十七天" in out)
            assertFalse(out, text in out)
        }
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

    @Test fun componentAndActionCannotBorrowValuesAcrossWeakBoundaries() {
        val q = "青岬实验室的主机电池容量是多少；白枫书屋的借书期限是多久？"
        val book = "白枫书屋借书期限为十七天。"
        for (join in listOf("，", "（", "：", "、", "但", "而", "但是", "以及", "并且", "同时", " / ")) {
            val out = recall(q, "青岬实验室主机电池采用金属外壳${join}备用电池容量为九千毫安时。", book)
            assertTrue(out, "十七天" in out && "第一项缺少完整记录" in out)
            assertFalse(out, "九千" in out)
        }
        val out = recall("银杉工坊主机校准要多久；白枫书屋的借书期限是多久？",
            "银杉工坊主机校准使用光学法而主机清洗需二十分钟。", book)
        assertTrue(out, "第一项缺少完整记录" in out && "十七天" in out)
        assertFalse(out, "二十分钟" in out)
    }

    @Test fun attributeOnlyBatteryContinuationHasNoCompetingObject() {
        val q = "澜石实验室的主机电池容量是多少；栖鹭书屋借书期限是多久？"
        val out = recall(q, "澜石实验室主机电池采用铝壳，容量为七千毫安时。", "栖鹭书屋借书期限为十九天。")
        assertTrue(out, "七千" in out && "十九天" in out)
        assertFalse(out, "缺少完整记录" in out)
    }

    @Test fun quotedPropositionCannotFillAnotherComponentsCapacity() {
        val out = recall("澜石实验室的主机电池容量是多少；栖鹭书屋借书期限是多久？",
            "澜石实验室主机电池标签印着“备用电池容量为九千毫安时”。", "栖鹭书屋借书期限为十九天。")
        assertTrue(out, "第一项缺少完整记录" in out && "十九天" in out)
        assertFalse(out, "九千" in out)
    }

    @Test fun hierarchicalIdsRemainAtomicAndExactQueriesKeepWorking() {
        for (id in listOf("R7/2", "R7:2")) {
            val out = recall("雁泽工坊 R7 的电池容量是多少？", "雁泽工坊 $id 电池容量为九千毫安时。")
            assertFalse(out, "九千" in out)
            val exact = recall("雁泽工坊 $id 的电池容量是多少？", "雁泽工坊 $id 电池容量为七千毫安时。")
            assertTrue(exact, "七千" in exact)
        }
    }

    @Test fun pureNegativeAmountDoesNotClearMissingButCorrectionRemainsValid() {
        val q = "桐溪营地东区和西区的帐篷租金分别是多少钱？"
        val west = "桐溪营地西区帐篷租金为六十元。"
        val absent = recall(q, "桐溪营地东区帐篷租金不是四十元。", west)
        assertTrue(absent, "第一项缺少完整记录" in absent && "六十元" in absent)
        val corrected = recall(q, "桐溪营地东区帐篷租金不是四十元，而是五十元。", west)
        assertTrue(corrected, "五十元" in corrected && "六十元" in corrected)
        assertFalse(corrected, "缺少完整记录" in corrected)
    }

    @Test fun excludedScopeIsNeverInjectedAndIndependentQuestionSurvives() {
        val east = "桐溪营地东区帐篷租金为四十元。"
        val west = "桐溪营地西区帐篷租金为六十元。"
        val out = recall("霁川书屋的借书期限是多久；只问桐溪营地西区而非东区的帐篷租金是多少钱？",
            "霁川书屋借书期限为十八天。", east, west)
        assertTrue(out, "十八天" in out && "第二项缺少完整记录" in out)
        assertFalse(out, east in out)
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

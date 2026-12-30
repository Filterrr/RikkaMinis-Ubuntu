package com.openminis.app.data.repository

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.time.LocalDate

/** Synthetic development fixtures only. Each successful relation has isolated counterexamples. */
class RecallRelationTest {
    private fun recall(q: String, vararg rows: String): String? {
        val dir = Files.createTempDirectory("relation-dev").toFile()
        return try {
            val f = dir.resolve("daily.md")
            f.writeText(rows.mapIndexed { i, row ->
                "<!-- 2026-12-20 09:${(i / 60).toString().padStart(2, '0')}:${(i % 60).toString().padStart(2, '0')} -->\n$row\n"
            }.joinToString(""))
            MemoryRecall.task(listOf("daily.md" to f), q, today = { LocalDate.of(2026, 12, 30) })
        } finally { dir.deleteRecursively() }
    }
    private fun paired(q: String, good: String, vararg bad: String) {
        val out = recall(q, good)
        assertNotNull("positive: $q / $good", out)
        assertTrue(out, good in out!!)
        for (row in bad) assertNull("negative: $q / $row", recall(q, row))
        val mixed = recall(q, *(bad.toList() + good).toTypedArray())!!
        assertTrue(mixed, good in mixed)
        for (row in bad) assertFalse(mixed, row in mixed)
    }

    @Test fun shortSubjectAndAdjectiveHaveIndependentExactProof() {
        paired("岑弧多厚？", "岑弧厚度为2.7毫米。",
            "岑狐厚度为2.7毫米。", "岑弧宽度为2.7毫米。", "岑弧厚度为2.7千克。",
            "岑弧厚度已登记；岑狐厚度为2.7毫米。", "岑弧厚度\n为2.7毫米。",
            "岑弧包装盒厚度为2.7毫米。", "大岑弧厚度为2.7毫米。", "岑弧乙厚度为2.7毫米。")
    }
    @Test fun possessiveOmissionAndSpacedAsciiUnits() {
        for (q in listOf("嵘砂测距器的长度是多少？", "嵘砂测距器长度多少？", "嵘砂测距器多长？")) {
            paired(q, "嵘砂测距器的长度为17.6 cm。",
                "嵘沙测距器的长度为17.6 cm。", "嵘砂测距器的宽度为17.6 cm。",
                "嵘砂测距器的长度为17.6 kg。", "嵘砂测距器长度未填；它的长度为17.6 cm。")
        }
    }
    @Test fun explicitElectricalDimensionsDoNotTreatAnyNumberAsAnAnswer() {
        paired("苇钛仪电压是多少伏？", "苇钛仪电压为13.8伏特。",
            "苇钛仪电流为13.8安培。", "苇钛仪电压为13.8瓦。", "苇汰仪电压为13.8伏特。",
            "苇钛仪电压已核对；备用机电压为13.8伏特。")
        paired("砾鸢灯功率是多少？", "砾鸢灯的功率为6.4 W。",
            "砾鸢灯的功率为6.4 V。", "砾鸢灯的电压为6.4 W。", "砾鸢灯罩的功率为6.4 W。",
            "砾鸢灯功率\n6.4 W。")
    }
    @Test fun subjectCodesAndQuotedEmojiAreAtomicAndOutputIsOriginal() {
        paired("“栎🧭舟”量杯 R8/4 的容量是多少？", "“栎🧭舟”量杯 R8/4 容量为0.73 L。",
            "“栎🧭舟”量杯 R8/40 容量为0.73 L。", "“栎🧭舟”量杯 R8/4-B 容量为0.73 L。",
            "“栎🧭舟乙”量杯 R8/4 容量为0.73 L。", "“栎🧭舟”量杯 R8/4 重量为0.73 L。",
            "“栎🧭舟”量杯 R8/4 容量为0.73 kg。")
    }
    @Test fun propertyFirstWordingKeepsTheSameSubject() {
        paired("楮鹭尺的宽度是多少？", "宽度为4.8厘米的楮鹭尺。",
            "宽度为4.8厘米的楮鹭尺盒。", "高度为4.8厘米的楮鹭尺。",
            "宽度为4.8千克的楮鹭尺。", "楮鹭尺；宽度为4.8厘米。")
    }
    @Test fun twoToFourQuestionsShareTheSameProofAndKeepQuestionOrder() {
        val qs = listOf("岑弧多厚", "砾鸢灯功率是多少", "苇钛仪电压是多少伏", "嵘砂测距器多长")
        val rows = listOf("岑弧厚度为2.7毫米。", "砾鸢灯功率为6.4 W。", "苇钛仪电压为13.8伏特。", "嵘砂测距器长度为17.6 cm。")
        for (n in 2..4) {
            val q = qs.take(n).joinToString("；") + "？"
            val out = recall(q, *rows.take(n).reversed().toTypedArray())!!
            assertFalse(out, "缺少完整记录" in out)
            assertTrue(out, rows.take(n).zipWithNext().all { (a,b) -> out.indexOf(a) < out.indexOf(b) })
            val partial = recall(q, *(rows.take(n).drop(1) + "岑狐厚度为2.7毫米。").toTypedArray())!!
            assertTrue(partial, "第一项缺少完整记录" in partial)
            assertFalse(partial, "岑狐" in partial)
        }
    }
    @Test fun sourceSpecialCharactersAreNeverDecodedOrReassembled() {
        val good = "“栎🧭舟”量杯 R8/4 容量为0.73 L。"
        val out = recall("“栎🧭舟”量杯 R8/4 容量是多少？", "未知\u0001999999999999\u0002；$good")!!
        assertTrue(out, good in out)
        assertFalse(out, "未知" in out || '\uFFFD' in out)
    }
    @Test fun clippedRelationDoesNotClearCoverageBitAndBudgetIsUtf8() {
        val out = recall("岑弧多厚；砾鸢灯功率是多少？", "岑弧厚度为2.7毫米。" + "🪶".repeat(1300), "砾鸢灯功率为6.4 W。")!!
        assertTrue(out, "第一项缺少完整记录" in out && "6.4 W" in out)
        assertTrue(out, out.toByteArray().size <= 4096 && '\uFFFD' !in out)
        assertNull(recall("岑弧多厚？", "岑弧厚度为2.7毫米。" + "x".repeat(2200)))
    }
    @Test fun lifecycleStillFiltersBeforeRelationProof() {
        val good = "岑弧厚度为2.7毫米。"
        for (marker in listOf("状态：已撤销", "有效至2026-12-29", "生效日期：2026-12-31", "暂定", "尚未确定")) {
            assertNull(marker, recall("岑弧多厚？", "$good\n$marker"))
        }
    }
    @Test fun slashDenominatorsCannotBecomeWholeWeightsOrCoverMissingSlots() {
        val q = "青石背包重量是多少？"
        val good = "青石背包重量为850克。"
        val other = "赤岩水壶容量为600毫升。"
        assertTrue(good in recall(q, good)!!)
        for (unit in listOf("克", "g", "毫克", "mg")) {
            for (tail in listOf("/平方米", "/m2", "/小时", "/件", " / 平方米", "／平方米", " ／ ｍ２", " / 平方米 / 小时")) {
                val bad = "青石背包重量为850$unit$tail。"
                assertNull(bad, recall(q, bad))
                val multi = recall("青石背包重量是多少；赤岩水壶容量是多少？", bad, other)!!
                assertTrue(multi, "第一项缺少完整记录" in multi && other in multi)
                assertFalse(multi, "850" in multi)
            }
        }
        for (join in listOf("/", " / ", "／", " ／ ")) {
            val source = "青石背包重量为850克${join}赤岩水壶容量为600毫升。"
            val multi = recall("青石背包重量是多少；赤岩水壶容量是多少？", source)!!
            assertTrue(multi, "850克" in multi && "600毫升" in multi && "缺少完整记录" !in multi)
        }
    }
    @Test fun separatedUncertaintyRejectsRecordBeforeSingleOrMultiProof() {
        val good = "青石背包重量为850克。"
        val other = "赤岩水壶容量为600毫升。"
        val statuses = listOf("暂定", "尚未核准", "未敲定", "不确定", "可能不准确", "无效", "并非正式记录")
        for (status in statuses) {
            for (suffix in listOf("$status。", " $status。", "\n- 状态：$status", "\n状态: $status！")) {
                val bad = good + suffix
                assertNull(bad, recall("青石背包重量是多少？", bad))
                val multi = recall("青石背包重量是多少；赤岩水壶容量是多少？", bad, other)!!
                assertTrue(multi, "第一项缺少完整记录" in multi && other in multi)
                assertFalse(multi, "850" in multi)
            }
        }
        for (metadata in listOf("状态：正式有效", "旧版已作废，本条记录有效。", "有效至2026-12-31")) {
            assertTrue(metadata, good in recall("青石背包重量是多少？", "$good\n$metadata")!!)
        }
        // An unrelated tentative comment is never a new source of positive proof.
        assertNull(recall("青石背包重量是多少？", "青石背包重量未填。\n别的背包重量为850克，暂定。"))
        val generic = "白枫书屋借书期限为十七天。"
        assertTrue(generic in recall("白枫书屋借书期限是多久？", generic)!!)
        for (suffix in listOf("暂定。", " 尚未核准。", "\n- 状态：未敲定！")) {
            assertNull(suffix, recall("白枫书屋借书期限是多久？", generic + suffix))
        }
    }
    @Test fun allTenTypedColonFieldsReachExactGrammarWithoutPrefixBorrowing() {
        val dimensions = listOf("厚度" to "12毫米", "长度" to "12厘米", "宽度" to "12毫米",
            "高度" to "12毫米", "深度" to "12米", "重量" to "12克", "容量" to "12毫升",
            "功率" to "12毫瓦", "电压" to "12毫伏", "电流" to "12毫安")
        for ((field, value) in dimensions) {
            for (colon in listOf(":", "：")) {
                paired("青石样品${field}是多少？", "青石样品${field}$colon$value。",
                    "青山样品${field}$colon$value。", "青石样品${field}$colon 备用机${field}为$value。",
                    "青石样品${field}$colon\n$value。", "青石样品已登记：备用机${field}为$value。")
            }
        }
    }
    @Test fun milligramsAndCompoundCodesKeepOriginalUtf8AndExactDimension() {
        val subject = "“栎🧭舟”样品 R7/2"
        for (value in listOf("０.７３ ｍｇ", "0.73 mg", "0.73毫克")) {
            val good = "$subject 的重量：$value。"
            paired("$subject 的重量是多少？", good,
                "“栎🧭舟”样品 R7/20 的重量：$value。", "$subject 的容量：$value。",
                "$subject 的重量：0.73毫升。", "$subject 的重量：${value}/件。")
            val out = recall("$subject 的重量是多少；赤岩水壶容量是多少？", good, "赤岩水壶容量为600毫升。")!!
            assertTrue(out, good in out && "缺少完整记录" !in out)
            assertTrue(out, out.toByteArray(Charsets.UTF_8).size <= 4096 && '\uFFFD' !in out)
        }
    }
    @Test fun conflictingCompleteRelationsKeepBothValuesAndHint() {
        val a = "岑弧厚度为2.7毫米。"
        val b = "岑弧的厚度为3.1毫米。"
        for (rows in listOf(arrayOf(a,b), arrayOf(b,a))) {
            val out = recall("岑弧多厚？", *rows)!!
            assertTrue(out, a in out && b in out && "记录的值可能冲突" in out)
            val multi = recall("岑弧多厚；砾鸢灯功率是多少？", *rows, "砾鸢灯功率为6.4 W。")!!
            assertTrue(multi, "第一项：记录的值可能冲突" in multi)
        }
    }
}

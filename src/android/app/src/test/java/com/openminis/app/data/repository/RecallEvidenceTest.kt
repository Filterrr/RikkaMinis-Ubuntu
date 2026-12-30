package com.openminis.app.data.repository

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.time.LocalDate

class RecallEvidenceTest {
    private val root = Files.createTempDirectory("evidence").toFile()
    private val file = root.resolve("2026-02-15.md")
    private val sources = listOf(file.name to file)
    private fun write(vararg lines: String) {
        file.writeText(lines.mapIndexed { i, line -> "<!-- 2026-02-15 10:00:${(i + 10)} -->\n$line\n" }.joinToString(""))
    }
    private fun recall(q: String) = MemoryRecall.task(sources, q).orEmpty()
    private val high = RecallSimilarity { _, batch -> FloatArray(batch.size) { .99f } }
    private fun absent(q: String, vararg lines: String) {
        write(*lines)
        assertNull(q, MemoryRecall.task(sources, q))
        assertNull(q, MemoryRecall.task(sources, q, similarity = high))
    }
    @After fun close() { root.deleteRecursively() }

    @Test fun pendingOrRetiredClaimsDoNotReachTheScorer() {
        val q = "青山工作室的画框定金是多少钱？"
        val valid = "青山工作室画框定金为二十元。"
        write(valid, "青山工作室画框定金为三十元。\n已作废", "青山工作室画框定金为十五元，待确认。")
        val s = MemoryRecall.task(sources, q, similarity = RecallSimilarity { _, candidates ->
            assertTrue(candidates.all { it == valid }); FloatArray(candidates.size) { .95f }
        })!!
        assertTrue(s, valid in s && "三十元" !in s && "十五元" !in s)
        assertTrue("三十元" in MemoryRecall.search(sources, "三十元", 12, 3780))
    }

    @Test fun numeralSuffixIsNotAnIdentifier() {
        val q = "原桥实验室黑鹭五型校准周期是多久？"
        absent(q, "原桥实验室黑鹭十五型校准周期是三周。")
        write("原桥实验室黑鹭五型校准周期是两周。")
        assertTrue("两周" in recall(q))
    }

    @Test fun durationCannotBeBorrowedFromTheNextLine() {
        absent("紫鹿物业服务中心换卡要等多久？", "紫鹿物业服务中心换卡需要填写登记表。\n洗车服务耗时三十分钟。")
    }

    @Test fun moneyNeedsTheCorrectObjectAndUnit() {
        val q = "红榆公寓 E8 房间的窗帘要多少钱？"
        absent(q, "红榆公寓 E8 房间的窗帘长两米。", "红榆公寓 E8 房间的地毯售价一百元。", "红榆公寓 E80 房间的窗帘售价五十元。")
    }

    @Test fun nameOfASensorIsNotAskingForAReading() {
        write("岚野仪器 Q18 温度传感器的接口为圆口。", "岚野仪器 Q18 湿度传感器的接口为方口。")
        val s = recall("岚野仪器 Q18 温度传感器用什么接口？")
        assertTrue(s, "圆口" in s && "方口" !in s)
    }

    @Test fun usableBatteryTimeIsNotChargeTime() {
        absent("芒果车灯断电后备用电池能撑多久？", "芒果车灯断电后备用电池重新充满需要三小时。")
    }

    @Test fun submitterAndApproverDoNotAnswerDistributionQuestion() {
        val q = "花桥事务所谁负责把简报发出去？"
        val valid = "花桥事务所简报由王老师分发。"
        val other = "花桥事务所简报由张老师审批。"
        absent(q, other)
        write(other, valid)
        assertTrue(recall(q).let { valid in it && other !in it })
    }

    @Test fun twoCurrentValuesDoNotSilentlyPickNewest() {
        val a = "灯塔画廊现行收费表规定海报定金为十元。"
        val b = "灯塔画廊现行收费表规定海报定金为三十元。"
        for (order in listOf(listOf(a,b), listOf(b,a))) {
            write(*order.toTypedArray())
            val s = recall("灯塔画廊的海报定金是多少钱？")
            assertTrue(s, a in s && b in s && "记录的值可能冲突" in s)
        }
    }

    @Test fun separateScopesDoNotAnnounceAConflictOrReaskAList() {
        val a = "林下营地东区帐篷租金为四十元。"
        val b = "林下营地西区帐篷租金为六十元。"
        write(a, b)
        val s = recall("林下营地的帐篷租金是多少钱？")
        assertTrue(s, a in s && b in s && "记录可能对应不同范围" in s && "记录的值可能冲突" !in s)
        val listed = recall("林下营地东区和西区的帐篷租金分别是多少？")
        assertTrue(listed, a in listed && b in listed && "记录可能对应" !in listed)
    }

    @Test fun withdrawnRecordsCannotContributeEvenNegativeEvidence() {
        val q = "青山活动室的会议座椅租金是多少钱？"
        val valid = "青山活动室会议座椅租金为六元。"
        write(valid)
        val single = recall(q)
        assertTrue(valid in single)
        write(valid, "青山活动室会议座椅租金为七元。")
        assertEquals(single, MemoryRecall.task(sources, q, excludeDaily = { "七元" in it }, similarity = high))
    }

    @Test fun reversingTheRouteDoesNotCount() {
        val q = "星沙客运从北港开往南港的末班车几点出发？"
        absent(q, "星沙客运南港至北港末班车出发时间为七点。")
        write("星沙客运北港至南港末班车出发时间为八点。")
        assertTrue("八点" in recall(q))
    }

    @Test fun listPriceDoesNotUseAnotherPackageSize() {
        write("石湖面点铺桃酥每个三块五。", "石湖面点铺花卷每个两块五。", "石湖面点铺花卷整盒售价二十元。")
        val s = recall("石湖面点铺的桃酥和花卷各多少钱一个？")
        assertTrue(s, "三块五" in s && "两块五" in s && "整盒" !in s)
    }


    @Test fun expiredAndWithdrawnRecordsNeverReachVectorOrSupplement() {
        val q = "山石公寓三号楼搬家用货梯，得提前几天预约？"
        val valid = "山石公寓三号楼搬家用货梯需提前两天预约。"
        val companion = "山石公寓三号楼搬家用货梯至少提前四天预订。"
        val dates = { LocalDate.of(2028, 3, 1) }
        val score = RecallSimilarity { _, batch -> FloatArray(batch.size) { .99f } }
        write(valid, companion)
        val baseline = MemoryRecall.task(sources, q, today = dates, similarity = score)!!
        assertTrue(valid in baseline && companion in baseline)
        write(valid, companion, "山石公寓三号楼搬家用货梯提前七天预约。\n有效期截止：2028-02-29",
            "山石公寓三号楼搬家用货梯提前八天预约，已过期。", "山石公寓三号楼搬家用货梯提前九天预约。")
        var actual = emptyList<String>()
        val result = MemoryRecall.task(sources, q, today = dates, excludeDaily = { "九天" in it },
            similarity = RecallSimilarity { _, batch -> actual = batch.toList(); FloatArray(batch.size) { .99f } })
        assertEquals(setOf(valid, companion), actual.toSet())
        assertTrue(result, valid in result.orEmpty() && companion in result.orEmpty() &&
            listOf("七天", "八天", "九天").none { it in result.orEmpty() })
        assertTrue("七天" in MemoryRecall.search(sources, "七天", 12, 3780))
    }

    @Test fun pairedModelsOwnTheirIdentifiersAndAttribute() {
        val q = "青湾工坊 A7 和 B9 的电池容量分别是多少？"
        val a = "青湾工坊 A7 电池容量为两千毫安时。"
        val b = "青湾工坊 B9 电池容量为三千毫安时。"
        write(a, b, "青湾工坊 B90 电池容量为九千毫安时。", "青湾工坊 B9 电池售价为五十元。")
        val result = recall(q)
        assertTrue(result, a in result && b in result)
        assertFalse(result, "九千" in result || "五十元" in result)
    }

    @Test fun pairedMissingAttributeCannotBorrowTheOtherObjectsValue() {
        val q = "青湾工坊 A7 和 B9 的电池容量分别是多少？"
        val a = "青湾工坊 A7 电池容量为两千毫安时。"
        write(a, "青湾工坊 B9 电池采用黑色外壳。", "青湾工坊 B9 电池售价为五十元。")
        val result = recall(q)
        assertTrue(result, a in result && "第二项缺少" in result)
        assertFalse(result, "黑色" in result || "五十元" in result)
    }

    @Test fun eachEnumeratedSideRetainsMoreThanItsLexicalLeader() {
        val q = "榆舟营地东区和西区的帐篷租金分别是多少钱？"
        val a = "榆舟营地东区帐篷租金为四十元。"
        val b = "榆舟营地东区帐篷每晚租金为六十元。"
        val c = "榆舟营地西区帐篷租金为八十元。"
        for (order in listOf(listOf(a,b,c), listOf(c,b,a))) {
            write(*order.toTypedArray())
            val result = recall(q)
            assertTrue(result, order.all { it in result })
        }
    }

    @Test fun pairedValidityAndStatusRemainLocalToTheSource() {
        val q = "青湾工坊 A7 和 B9 的电池容量分别是多少？"
        val a = "青湾工坊 A7 电池容量为两千毫安时。"
        val b = "青湾工坊 B9 电池容量为三千毫安时。"
        write(a, "$b\n有效期截止：2020-01-01", "青湾工坊 B9 电池容量为九千毫安时。\n状态：已撤销")
        val result = MemoryRecall.task(sources, q, today = { LocalDate.of(2028, 1, 1) }).orEmpty()
        assertTrue(result, a in result && "第二项缺少" in result)
        assertFalse(result, "三千" in result || "九千" in result)
    }

    @Test fun pairedEvidenceDoesNotJoinLinesUnderOneTimestamp() {
        val q = "青湾工坊 A7 和 B9 的电池容量分别是多少？"
        write("青湾工坊 A7 电池采用白色外壳。\n青湾工坊 B9 电池容量为三千毫安时。")
        val result = recall(q)
        assertTrue(result, "三千" in result && "第一项缺少" in result)
        assertFalse(result, "白色" in result)
    }

    @Test fun independentClausesHaveIndependentObjectsAndAnswerTypes() {
        val q = "松汀书屋的借书期限是多久，白鹭影院的放映机分辨率是多少？"
        val a = "松汀书屋借书期限为二十天。"
        val b = "白鹭影院放映机分辨率为3840×2160。"
        write(a, b, "松汀书屋办卡耗时五分钟。", "白鹭影院放映机亮度为六千流明。")
        val result = recall(q)
        assertTrue(result, a in result && b in result)
        assertFalse(result, "五分钟" in result || "六千流明" in result)
        write(a, "白鹭影院放映机亮度为六千流明。")
        val partial = recall(q)
        assertTrue(partial, a in partial && "第二项缺少" in partial && "六千流明" !in partial)
    }

    @Test fun explicitClauseMissingObjectCannotUseAnotherObjectsAttribute() {
        val q = "松汀书屋的借书期限是多久；白鹭影院的放映机分辨率是多少？"
        write("松汀书屋借书期限为二十天。", "白鹭影院放映机采用激光光源。", "白鹭影院监视器分辨率为1920×1080。")
        val result = recall(q)
        assertTrue(result, "二十天" in result && "第二项缺少" in result)
        assertFalse(result, "1920" in result || "激光" in result)
        write("松汀书屋借书期限为二十天。", "白鹭影院监视器分辨率为1920×1080。")
        val alone = recall(q)
        assertTrue(alone, "第二项缺少" in alone && "1920" !in alone)
    }

    @Test fun pastAndCurrentClausesDoNotShareTheWholeQuestionsState() {
        val q = "松汀书屋原先的借书期限是多久；松汀书屋现在的借书期限是多久？"
        val a = "松汀书屋原先借书期限为十天。"
        val b = "松汀书屋现在借书期限为二十天。"
        write(a, b)
        val result = recall(q)
        assertTrue(result, a in result && b in result)
    }

    @Test fun standaloneRetirementStillFiltersTheEntireEnumeratedRecord() {
        val q = "榆舟营地东区和西区的帐篷租金分别是多少钱？"
        val a = "榆舟营地东区帐篷租金为四十元。"
        write(a, "榆舟营地西区帐篷租金为八十元。\n已作废")
        val result = recall(q)
        assertTrue(result, a in result && "第二项缺少" in result)
        assertFalse(result, "八十元" in result)
    }

    @Test fun historicalPhrasingDoesNotDeclareRevocation() {
        val q = "青山工作室的画框定金是多少钱？"
        val valid = "青山工作室画框定金为二十元。"
        write("去年也使用这张表，未登记到期日。\n旧版已撤回，本条仍有效。\n$valid")
        assertTrue(valid in recall(q))
    }
}

package com.openminis.app.conversation

import org.junit.Assert.*
import org.junit.Test

class OptionCorrectionTest {
    private val pair = listOf("## 构建\n1. 本机构建\n2. 分支构建")
    private fun decision(text: String, answers: List<String> = pair) = OptionReference.decide(text, answers)

    @Test fun contradictoryNumericCorrectionsNeverBecomeSelections() {
        for (line in listOf("不是第一个，是第一个", "不是第1个，而是第一个", "不是第二个，是第2个",
            "不是第一个，是前者", "不是前者，是第一个", "不是后者，是第2个")) {
            assertEquals(line, OptionReference.Resolution.CONFLICT, decision(line).resolution)
            assertNull(line, decision(line).at)
            assertEquals(line, ReferenceGate.Block.CONFLICT, ReferenceGate.block(ReferenceGate.Kind.OPTION, line,
                TurnScope("s", "p", 1), null, true, true, pair))
        }
    }

    @Test fun differentNumericAndRelativeCorrectionsUseTheSameCoordinates() {
        for ((line, item) in listOf("不是第一个，是第二个" to 2, "不是第2个，是第一个" to 1,
            "不是前者，是第2个" to 2, "不是第一个，是后者" to 2, "不是后者，是第一个" to 1,
            "不是第二个，是前者" to 1, "我说的是第二个" to 2)) {
            assertEquals(line, OptionReference.Decision(OptionReference.Resolution.UNIQUE, OptionReference.Coordinate(1, item, 2)), decision(line))
        }
    }

    @Test fun bothEndsMustExistAndDenoteAUniqueTopic() {
        assertEquals(OptionReference.Resolution.ASK_TOPIC, decision("不是第十个，是第二个").resolution)
        val three = listOf(pair.single() + "\n3. 缓存复用")
        assertEquals(OptionReference.Resolution.ASK_TOPIC, decision("不是前者，是第二个", three).resolution)
        assertEquals(OptionReference.Resolution.ASK_TOPIC, decision("不是第一个，是第二个", pair + "## 测试\n1. 宿主\n2. 模拟器").resolution)
        assertEquals(OptionReference.Resolution.UNIQUE,
            decision("构建：不是第一个，是第二个", pair + "## 测试\n1. 宿主\n2. 模拟器").resolution)
    }

    @Test fun selectedRisksAndTailRestrictionsStillApply() {
        val risky = listOf("## 构建\n1. 本机构建\n2. 推送代码")
        assertEquals(OptionReference.Resolution.HIGH_IMPACT, decision("不是第一个，是第二个", risky).resolution)
        assertEquals(OptionReference.Resolution.UNIQUE, decision("不是第二个，是第一个", risky).resolution)
        assertEquals(OptionReference.Resolution.HIGH_IMPACT, decision("不是第二个，是第一个，直接推送").resolution)
        assertEquals(OptionReference.Resolution.CONFLICT, decision("不是第二个，是第一个，交付改为报告，交付改为补丁").resolution)
        assertNull(OptionReference.amendment("不是第一个，是第一个，不安装"))
        assertFalse(OptionReference.isReference("解释不是第一个，是第一个这句话"))
    }

    @Test fun allTwoThroughTenItemListsRejectOnlyTheSameOrMissingCoordinates() {
        for (size in 2..10) {
            val answers = listOf("## 构建\n" + (1..size).joinToString("\n") { "$it. 构建方式$it" })
            for (from in 1..10) for (to in 1..10) {
                val line = "不是第${from}个，是第${to}个"
                val expected = when {
                    from == to -> OptionReference.Resolution.CONFLICT
                    from > size || to > size -> OptionReference.Resolution.ASK_TOPIC
                    else -> OptionReference.Resolution.UNIQUE
                }
                assertEquals("size=$size $line", expected, decision(line, answers).resolution)
            }
        }
    }
}

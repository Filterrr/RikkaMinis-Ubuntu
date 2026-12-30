package com.openminis.app.data.repository

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/** V19 development regressions, not independent acceptance. */
class RecallValidityV19Test {
    private val today = LocalDate.of(2026, 12, 30)
    private val fact = "青梧仪电压是244伏。"
    private fun inactive(value: String) = RecallValidity.inactive(value, today)

    @Test fun boundedPresentationPrefixesAreNotObservations() {
        val labels = listOf("示例", "例如", "引用", "引文", "样例", "假设", "quotation", "example",
            "以下仅为示例", "以下内容仅是样例", "下面是例子", "下列作为示例", "如下引用", "仅供示例",
            "仅为引用", "作为样例", "引用他人说法", "引用别人的陈述", "转述对方的原话", "转引作者观点",
            "他人的说法", "引用顾工的陈述", "转述林师傅观点", "for example", "quoted statement")
        for (label in labels) for (colon in listOf(":", "：", "﹕")) {
            for (bullet in listOf("", "- ", "* ", "+ ")) {
                val value = "$bullet$label$colon$fact"
                assertFalse(value, RecallValidity.observation(value))
                assertEquals(value, "", RecallValidity.observations(value))
            }
        }
        // Revealed development samples are not blind acceptance.
        assertEquals("", RecallValidity.observations("以下仅为示例：主体电压是244伏。"))
        assertEquals("", RecallValidity.observations("引用他人说法：主体电压是300伏。"))
    }

    @Test fun presentationWordsInLiteralNamesRemainObservations() {
        for (name in listOf("示例灯", "引用牌", "以下示例器", "以下仅为示例灯", "引用他人说法牌", "转述作者计",
            "quotation lamp", "example meter", "“示例”灯", "「引用」仪", "计划画板", "可能牌水壶", "预计样品", "草案夹")) {
            val value = "${name}电压为244伏。"
            assertTrue(value, RecallValidity.observation(value))
            assertEquals(value, RecallValidity.observations(value))
            assertFalse(value, inactive(value))
        }
    }

    @Test fun quotedSubjectsAreDistinctFromWholePropositions() {
        for ((open, close) in listOf("“" to "”", "「" to "」", "『" to "』", "\"" to "\"", "'" to "'")) {
            for (bullet in listOf("", "- ", "* ", "+ ")) for (suffix in listOf("", "。", "！", ".", "；", ";", ",", "，")) {
                val quote = "$bullet$open$fact$close$suffix"
                assertFalse(quote, RecallValidity.observation(quote))
            }
            val name = "${open}青梧仪${close}电压为244伏。"
            assertTrue(name, RecallValidity.observation(name))
            val value = "${open}青梧仪${close}电压为${open}244伏${close}。"
            assertTrue(value, RecallValidity.observation(value))
        }
        assertTrue(RecallValidity.observation("“可能”玩偶价格为28元。"))
    }

    @Test fun blockScopeStopsOnlyAtBlankAndCodeFencesKeepTheirLength() {
        for (prefix in listOf("以下仅为示例：", "引用他人说法:", "例如﹕")) {
            assertEquals(prefix, "", RecallValidity.observations("$prefix\n$fact\n已撤回"))
            assertEquals(prefix, "\n$fact", RecallValidity.observations("$prefix\n已撤回\n\n$fact"))
        }
        for (code in listOf("```\n$fact\n```", "~~~text\n$fact\n~~~", "````\n$fact\n```\n$fact\n````",
            "    $fact", "\t$fact", "> $fact")) {
            assertEquals(code, "", RecallValidity.observations(code))
        }
    }

    @Test fun presentationStatusesDoNotRetireIndependentFacts() {
        for (annotation in listOf("以下仅为示例：已撤回", "引用他人说法：已过期", "“已撤回”", "> 已过期",
            "```\n已撤回\n```", "引用他人说法：\n已撤回", "    已撤回", "\t已撤回")) {
            assertFalse(annotation, inactive("$fact\n$annotation"))
            assertTrue(annotation, fact in RecallValidity.observations("$fact\n$annotation"))
        }
    }

    @Test fun startAndEndUseTheSameBoundedTailGrammar() {
        for (control in listOf("有效期至2026-12-31", "有效至2026-12-30", "到期日期：2027-01-01",
            "生效日期：2026-12-30", "自2026年12月29日起生效", "valid from: 2026-12-29", "valid until: 2026-12-31")) {
            for (separator in listOf(":", "：", "﹕", "，", ",", "；", ";", "。", "!", "！", "?", "？", "\n")) {
                val value = "$control$separator$fact"
                assertFalse(value, inactive(value))
            }
            assertFalse(control, inactive(control))
            assertFalse(control, inactive("$fact\n$control"))
        }
    }

    @Test fun futureExpiredInvalidAndUncertainRecordsFailClosedBeforeSlicing() {
        for (control in listOf("有效期至2026-12-29", "生效日期：2026-12-31", "自2027年1月1日起生效",
            "自未知起生效", "自2027-1-1起生效", "从未知开始执行", "于2027-01-001正式实施",
            "生效日期：2026-02-30", "有效至2026-13-01", "有效至0000-12-31", "有效至2026-2-01", "有效至未知",
            "有效至2026-12-311", "有效至2026-12-31x", "生效日期：2026-12-29x", "自2026-12-29起生效x",
            "有效至2026-12-31 x", "明天生效", "下周实施", "可能", "尚未确认", "未生效", "已撤回")) {
            for (separator in listOf(":", "：", ",", "。", "\n")) {
                assertTrue("$control$separator$fact", inactive("$control$separator$fact"))
                assertTrue("$fact$separator$control", inactive("$fact$separator$control"))
            }
        }
    }

    @Test fun everyDeclarationAndBothRangeBoundsAreChecked() {
        for (controls in listOf("生效日期：2026-12-29，有效至未知", "有效至2026-12-31；有效至2027-01-01",
            "生效日期：2026-12-29；生效日期：2026-12-30", "生效日期：2026-12-31；有效至2026-12-29")) {
            assertTrue(controls, inactive("$controls\n$fact"))
        }
        assertFalse(inactive("生效日期：2026-12-29；有效至2026-12-31：$fact"))
        assertFalse(inactive("$fact\n旧版已作废，本条记录有效。"))
    }

    @Test fun dateControlAcceptsOnlyACompleteValidAbsoluteDateFragment() {
        for (value in listOf("有效期至2026-12-31", "自2026-12-29起生效", "生效日期：2026-12-30", "生效时间:2026-12-29",
            "有效期起始日期：2026-12-29", "valid until: 2026-12-31", "effective from: 2026-12-29",
            "有效至２０２６－１２－３１", "生效日期﹕2026-12-30", "从2026年12月29日开始执行")) {
            for (suffix in listOf("", "。", ".", ";", "；", ",", "，")) assertTrue(value + suffix, RecallValidity.dateControl(" $value$suffix "))
        }
        // Currentness is intentionally the record-level caller's responsibility.
        assertTrue(RecallValidity.dateControl("有效至2026-12-29"))
        assertTrue(RecallValidity.dateControl("生效日期：2027-01-01"))
    }

    @Test fun dateControlCannotProvideAnAssertionOrLaunderAnUnknownTail() {
        for (value in listOf("有效期至2026-12-31：$fact", "$fact 有效至2026-12-31", "有效至2026-12-31x", "有效至2026-12-311",
            "有效至2026-02-30", "有效至0000-12-31", "有效至未知", "有效至2026-2-01", "有效至2026-12-31 x",
            "示例：有效至2026-12-31", "“有效至2026-12-31”", "有效至2026-12-31，有效至2027-01-01", "有效至2026-12-31：", "", fact)) {
            assertFalse(value, RecallValidity.dateControl(value))
        }
    }

    @Test fun literalNamesDoNotBecomeEmbeddedDateDeclarations() {
        for (name in listOf("蓝色有效期牌", "“有效至”标签", "“生效日期”仪", "计划画板", "可能牌水壶")) {
            val value = "${name}电压为244伏。"
            assertFalse(value, inactive(value))
            assertTrue(value, RecallValidity.observation(value))
        }
    }
}

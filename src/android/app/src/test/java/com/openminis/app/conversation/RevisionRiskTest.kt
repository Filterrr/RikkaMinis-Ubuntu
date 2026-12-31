package com.openminis.app.conversation

import com.openminis.app.data.db.MessageEntity
import com.openminis.app.ui.chat.buildUserPartsJson
import org.junit.Assert.*
import org.junit.Test

/** Regression cases exercise the real parser and stored user turns; no model, device or approval. */
class RevisionRiskTest {
    private val local = "## 打包\n1. 本地构建\n2. 分支构建"
    private val remote = "## 发布\n1. 生成清单\n2. 直接发布到正式渠道"
    private val scope = TurnScope("s", "p", 1)
    private val first = "基于 V20，优化记忆模块，独立分支，构建 APK 并验签"
    private val second = "基于 V21，优化记忆模块，不安装，输出补丁"
    private val third = "基于 V22，优化记忆模块，不推送，输出报告"
    private fun step(text: String, previous: StoredTurnIntent? = null) =
        TurnIntent.advance(previous, listOf(TurnInput(text)), "p")!!.copy(binding = StoredTurnIntent.INITIAL)
    private fun row(text: String, state: StoredTurnIntent, n: Int) = MessageEntity("m$n", "s", "user",
        buildUserPartsJson(text, emptyList(), storedTurnIntent = state), 0L, sortOrder = n)
    private fun history(vararg texts: String): List<MessageEntity> {
        var state: StoredTurnIntent? = null
        return texts.mapIndexed { i, text -> step(text, state).let { state = it; row(text, it, i) } }
    }
    private fun decide(text: String, rows: List<MessageEntity>) = TaskPlan.decide(
        ProjectInput(scope, 4, text, false, true, false, false), CommittedTurn.latest(rows, scope), rows)
    private fun selected(text: String, rows: List<MessageEntity>): StoredTurnIntent {
        val d = requireNotNull(decide(text, rows)) { text }
        return requireNotNull(TurnIntent.fromPlan(d, CommittedTurn.latest(rows, scope), scope, TurnInput(text)))
    }

    @Test fun vagueSideEffectsNeedConcreteTargetsEvenWithPriorConversation() {
        for (text in listOf("删除那个文件", "把它删掉", "请直接覆盖旧的那个", "把之前那个版本发出去", "把这个推送到 main", "清空那个目录", "直接部署上一个版本", "把第二个删了", "delete that file")) {
            for (prior in listOf(true, false)) assertNotNull(text, TaskClarification.reason(text,
                TaskClarification.Context(loaded = true, hasConversation = prior, hasCurrentTarget = prior)))
        }
    }

    @Test fun quotedExplanationsNegationsAndConcreteObjectsAreNotVagueCommands() {
        val c = TaskClarification.Context(loaded = true)
        for (text in listOf("不要删除那个文件", "解释‘删除那个文件’", "怎么删除那个文件？", "删除那个文件会怎样？", "删除 old.apk", "发布 v1.2.3 到测试渠道", "告诉我怎么部署上一个版本", "请给删除那个文件的方案", "把这个问题写成报告", "保留旧的那个", "delete draft.txt", "only explain how to delete that file"))
            assertNull(text, TaskClarification.reason(text, c))
    }

    @Test fun soleOrdinalIsNotConsentToAHighImpactChoice() {
        for (text in listOf("第二个", "发布：用第二个", "不是第一个，是第二个", "use option 2"))
            assertTrue(text, OptionReference.needsClarification(text, listOf(remote)))
        assertFalse(OptionReference.needsClarification("第一个", listOf(remote)))
        assertFalse(OptionReference.needsClarification("第二个", listOf(local)))
        assertTrue(OptionReference.choices("第二个", listOf(local, remote)).isEmpty())
    }

    @Test fun trailingEffectAndCorrectionsCannotBypassClarification() {
        for (text in listOf("用第二个，直接上线", "打包：第二个并推送到 main", "不是第一个，是第二个，直接覆盖", "选二，然后删除旧版本", "use option 2 and publish")) {
            assertTrue(text, OptionReference.needsClarification(text, listOf(local)))
            assertTrue(text, OptionReference.needsClarification(text, emptyList()))
        }
    }

    @Test fun harmlessStyleAndNegativeClausesKeepTheOrdinal() {
        for (text in listOf("第二个，用表格说明", "用第二个，不推送", "不是第一个，是第二个，先别修改", "选二，只分析")) {
            assertFalse(text, OptionReference.needsClarification(text, listOf(local)))
            assertTrue(text, OptionReference.needsClarification(text, listOf(local, "## 测试\n1. 宿主\n2. 真机")))
            assertEquals(text, listOf("打包", "测试"), OptionReference.choices(text, listOf(local, "## 测试\n1. 宿主\n2. 真机")))
        }
    }

    @Test fun duplicatedOrTruncatedEvidenceDoesNotProveUniqueness() {
        for (answer in listOf("$local\n2. 另外一个", "## 打包\n1. a\n3. b", "## 打包\n1. a\n2. b\n   直接发布到生产"))
            assertTrue(answer, OptionReference.needsClarification(if ("3." in answer) "第三个" else "第二个", listOf(answer)))
        assertTrue(OptionReference.needsClarification("第二个", listOf(local, "a", "b", "c", local)))
    }

    @Test fun changeOnlyTheVersionLimitsAndDeliverablesNotTheTarget() {
        val old = step(first)
        for (verb in listOf("换成", "改为", "切到", "换到")) {
            val text = "$verb V23.2，不安装，交付改为报告和测试结果"
            val result = step(text, old).frame
            assertNotNull(text, result)
            assertEquals(text, old.frame!!.copy(version = "V23.2", revision = 2,
                limits = old.frame!!.limits + TaskFrame.Limit.NO_INSTALL,
                outputs = setOf(TaskFrame.Output.REPORT, TaskFrame.Output.TEST_RESULTS)), result)
            assertEquals(result, step("继续", step(text, old)).frame)
            assertEquals("V20", selected("换回上一版方案", history(first, text, "继续")).frame!!.version)
        }
    }

    @Test fun historicalSwitchCanReplaceDeliverablesWithoutLosingRetentionOrLimits() {
        val rows = history(first, second, third)
        val text = "换回 V20 的方案，保留现在的记忆机制，交付改为报告和补丁，先别修改"
        val next = selected(text, rows)
        assertTrue(next.readOnly)
        val frame = next.frame!!
        assertEquals("V20", frame.version)
        assertEquals(setOf(TaskFrame.Output.REPORT, TaskFrame.Output.PATCH), frame.outputs)
        assertEquals(setOf(TaskFrame.Limit.SEPARATE_BRANCH, TaskFrame.Limit.NO_INSTALL, TaskFrame.Limit.NO_PUSH), frame.limits)
        assertEquals(PlanRetention(PlanRetention.Feature.MEMORY, "V22"), frame.retention)
        val derived = rows + row(text, next, rows.size)
        val back = selected("换回上一版方案", derived)
        assertEquals("V22", back.frame!!.version)
        assertTrue(back.readOnly)
        val original = selected("按最初的方案来", derived + row("换回上一版方案", back, derived.size))
        assertEquals(setOf(TaskFrame.Output.APK, TaskFrame.Output.SIGNATURE_CHECK), original.frame!!.outputs)
    }

    @Test fun qualifyingAnAmbiguousRevisionDoesNotDropANewConstraint() {
        val rows = history(first, second, third)
        val text = "用之前那个更好的方案，只要报告，保留当前的接口，不安装"
        val d = requireNotNull(decide(text, rows))
        assertNull(d.selected())
        assertEquals(2, d.candidates.size)
        val draft = d.request.qualify("V20")
        assertTrue(draft.contains("只要报告"))
        val next = selected(draft, rows)
        assertEquals(setOf(TaskFrame.Output.REPORT), next.frame!!.outputs)
        assertTrue(next.readOnly)
        assertEquals(PlanRetention.Feature.API, next.frame!!.retention!!.feature)
    }

    @Test fun styleOrAReadOnlyFollowupDoesNotEraseTheVersionChain() {
        val rows = history(first, second, "用表格回答", "先别修改", "继续")
        val next = selected("回到 V20 的方案", rows)
        assertTrue(next.readOnly)
        assertEquals(TaskFocus.Format.TABLE, next.focus.format)
        assertEquals("V20", next.frame!!.version)
        assertNull(decide("回到 V20 的方案", history(first, second, "今天的天气", third)))
    }

    @Test fun restrictionRowsCannotManufactureASoleCandidate() {
        val rows = history(first, "不安装", "基于 V21，优化记忆模块，输出补丁", third)
        val d = requireNotNull(decide("用之前那个更好的方案", rows))
        assertNull(d.selected())
        assertEquals(listOf("V21", "V20"), d.candidates.map { it.frame.version })
        for (item in d.candidates) assertTrue(item.frame.limits.containsAll(setOf(
            TaskFrame.Limit.NO_INSTALL, TaskFrame.Limit.SEPARATE_BRANCH, TaskFrame.Limit.NO_PUSH)))
        val bad = rows[1].copy(partsJson = rows[1].partsJson.replace("NO_INSTALL", "NO_PUSH"))
        assertNull(decide("用之前的方案", rows.toMutableList().also { it[1] = bad }))
    }

    @Test fun malformedVersionCannotBecomeANewModule() {
        for (text in listOf("换成 V23 不安装", "改为 V23 直接上线", "换到 V2.4\n不推送", "切到 V23并发布")) {
            assertEquals(text, TaskClarification.Reason.CONFLICTING_REVISION,
                TaskClarification.reason(text, TaskClarification.Context(true, hasCurrentTarget = true)))
            assertNull(text, step(text, step(first)).frame)
        }
        assertNotNull(step("换成 Viewer", step(first)).frame)
    }

    @Test fun standaloneReplacementRetainsTaskAndNarrowsPolicy() {
        val old = step(first)
        val next = step("只要报告", old)
        assertEquals(old.frame!!.copy(outputs = setOf(TaskFrame.Output.REPORT), revision = 2), next.frame)
        assertTrue(next.readOnly)
        assertTrue(step("继续", next).readOnly)
        assertEquals(next.frame, step("继续", next).frame)
        assertEquals("V20", selected("换回上一版方案", history(first, "只要报告", second)).frame!!.version)
        assertNull(step("只要报告", null).frame)
        assertNull(TaskClarification.reason("只要明天的天气", TaskClarification.Context(true)))
    }

    @Test fun indentedRiskIsNotASafeHeading() {
        val details = "$local\n   发布到生产环境：\n   正式渠道"
        assertEquals(OptionReference.Resolution.HIGH_IMPACT, OptionReference.resolve("第二个", listOf(details)))
        assertEquals(OptionReference.Resolution.UNIQUE, OptionReference.resolve("第一个", listOf(details)))
    }

    @Test fun sameVersionTighteningIsNotADuplicateOrigin() {
        val rows = history(first, "改为 V23，交付改为补丁", "改为 V23，不安装")
        val next = selected("改用历史版本 V20 的方案", rows)
        assertTrue(TaskFrame.Limit.NO_INSTALL in next.frame!!.limits)
        assertEquals("V20", next.frame!!.version)
        assertNull(decide("换回上一版方案", history(first, "基于 V20，优化记忆模块，输出补丁", third)))
    }

    @Test fun contradictoryOrdinalClausesAreOneEdit() {
        val text = "第二个，只要报告，只要补丁"
        assertTrue(OptionReference.needsClarification(text, listOf(local)))
        assertTrue(OptionReference.choices(text, listOf(local, "## 测试\n1. A\n2. B")).isEmpty())
        assertTrue(step("第二个，只要报告", step(first)).readOnly)
        assertFalse(OptionReference.needsClarification("第二个，只要报告", listOf(local)))
    }

    @Test fun revisionIsVisibleOnItsOwnRequestWithoutLeakingToAnotherRow() {
        val text = "换成 V23.2，不安装，交付改为报告和测试结果"
        val turn = requireNotNull(CommittedTurn.latest(history(first, text), scope))
        val row = com.openminis.app.data.model.LLMMessage(com.openminis.app.data.model.LLMMessage.Role.USER, text, dbMessageId = turn.rowId)
        val rows = listOf(row)
        val hint = turn.forRequest(rows, scope, checkpointHistory = rows).single().content
        for (slot in listOf("target=记忆模块", "user_version=V23.2", "NO_INSTALL", "outputs=REPORT+TEST_RESULTS"))
            assertTrue(slot, slot in hint)
        assertFalse("outputs=APK" in hint)
        assertSame(rows, turn.forRequest(rows, scope, checkpointHistory = rows + rows))
        assertSame(rows, turn.forRequest(rows, scope, checkpointHistory = listOf(row.copy(content = "继续"))))
        assertSame(rows, turn.forRequest(rows, scope, checkpointHistory = null))
        assertEquals(text, row.content)
    }

    @Test fun ordinalAmendmentsReplayWithoutInventingAnIndependentVersion() {
        val amend = "第二个，不推送，交付改为报告"
        val rows = history(first, second, amend, "继续")
        val restored = selected("换回上一版方案", rows)
        assertEquals("V20", restored.frame!!.version)
        assertEquals(setOf(TaskFrame.Limit.SEPARATE_BRANCH, TaskFrame.Limit.NO_INSTALL,
            TaskFrame.Limit.NO_PUSH), restored.frame!!.limits)
        val tampered = rows[2].copy(partsJson = rows[2].partsJson.replace("NO_PUSH", "KEEP_MAIN"))
        assertNull(decide("换回上一版方案", rows.toMutableList().also { it[2] = tampered }))
        val turn = requireNotNull(CommittedTurn.latest(rows.take(3), scope))
        val row = com.openminis.app.data.model.LLMMessage(com.openminis.app.data.model.LLMMessage.Role.USER,
            amend, dbMessageId = turn.rowId)
        val body = turn.forRequest(listOf(row), scope, checkpointHistory = listOf(row)).single().content
        for (slot in listOf("user_version=V21", "NO_INSTALL", "NO_PUSH", "outputs=REPORT")) assertTrue(slot, slot in body)
        assertEquals(OptionReference.Resolution.CONFLICT,
            OptionReference.resolve("第二个，用表格回答，用列表回答", listOf(local)))
    }

    @Test fun unsupportedOrContradictoryUpdatesMustNotBecomeNewVersionTargets() {
        for (suffix in listOf("，交付改为报告，交付改为补丁", "，交付改为报告和邮件", "，执行发布", "，只要报告，构建 APK", "，改成 V29")) {
            val text = "换回 V20 的方案$suffix"
            assertTrue(text, TaskPlan.parse(text)?.unsupported == true)
            assertNull(decide(text, history(first, second)))
            assertNull(suffix, step("换成 V23$suffix", step(first)).frame)
        }
        assertNull(step("换成 V23，不安装", null).frame)
        assertNull(TurnIntent.advance(step(first), listOf(TurnInput("换成 V23，不安装")), "other")!!.frame)
    }
}

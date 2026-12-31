package com.openminis.app.conversation

import com.openminis.app.data.db.MessageEntity
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.ui.chat.buildUserPartsJson
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** The original December scenario, including persistence, dispatch and plan replay. */
class TaskAmendmentTest {
    private val s = TurnScope("session", "p", 4)
    private val start = "基于 V23，优化搜索模块，不推送，不安装，输出补丁"
    private fun step(text: String, before: StoredTurnIntent? = null) =
        TurnIntent.advance(before, listOf(TurnInput(text)), s.projectId)!!.copy(binding = StoredTurnIntent.INITIAL)
    private val old = step(start)
    private fun history(vararg texts: String): List<MessageEntity> {
        var state: StoredTurnIntent? = null
        return texts.mapIndexed { i, text ->
            state = step(text, state)
            MessageEntity("r$i", s.sessionId, "user", buildUserPartsJson(text, emptyList(), storedTurnIntent = state), 0L, sortOrder = i)
        }
    }
    private fun expectScope(state: StoredTurnIntent, module: String, revision: Int) {
        val task = requireNotNull(state.frame)
        assertEquals(TaskFrame.Goal.OPTIMIZE, task.goal)
        assertEquals("搜索模块", task.target)
        assertEquals("V23", task.version)
        assertEquals(old.frame!!.outputs, task.outputs)
        assertEquals(old.frame!!.limits, task.limits)
        assertEquals(revision, task.revision)
        assertEquals(module, state.focus.subject)
        assertTrue(task.summary(), "current_scope_only=$module" in task.summary())
        assertTrue(state.readOnly)
        assertFalse(TurnIntent.allows(state.readOnly, "shell_execute"))
    }

    @Test fun scopeIsNotANewGoalOrAReplacementOfTheTaskObject() {
        val edited = step("只看记忆模块", old)
        expectScope(edited, "记忆模块", 2)
        assertEquals(edited, step("只看记忆模块", edited))
        for (more in listOf("继续", "继续接着上次会话，开干", "继续按最初方案中还有哪些尚未完成的部分完成"))
            assertEquals(more, edited, step(more, edited))
        val batch = TurnIntent.advance(null, listOf(start, "只看记忆模块", "继续").map(::TurnInput), "p")!!
        assertEquals(edited.frame, batch.frame)
    }

    @Test fun oldBoardCannotMigrateIntoANewScopeAndProgressIsNeverInvented() {
        val scoped = step("只分析记忆模块", old.copy(receipt = "closed", planSource = "foreign"))
        assertNull(scoped.receipt); assertNull(scoped.planSource)
        val rows = history(start, "只分析记忆模块", "先看队列模块", "继续")
        val restored = CommittedTurn.latest(rows, s)!!.withinBinding("p", null)
        expectScope(restored.intent, "队列模块", 3)
        assertNull(restored.withinBinding("p", "a".repeat(32)).intent.frame)
        assertNull(restored.forScope(s.copy(bindingRevision = 6))!!.frame)
        assertNull(restored.forScope(s.copy(sessionId = "other")))
        assertNull(TurnIntent.advance(scoped, listOf(TurnInput("只看队列模块", true)), "p")!!.frame)
        assertNull(TurnIntent.advance(scoped, listOf(TurnInput("只看队列模块")), "q")!!.frame)
    }

    @Test fun scopeAppearsOnItsOwnUserRequestAndAgainAfterCompaction() {
        for (text in listOf("只看记忆模块", "继续")) {
            val rows = history(start, "只看记忆模块", text)
            val turn = CommittedTurn.latest(rows, s)!!
            val row = LLMMessage(LLMMessage.Role.USER, text, dbMessageId = turn.rowId, contentParts = listOf(AgentContentPart.Text(text)))
            val only = listOf(row)
            val outgoing = turn.forRequest(only, s, checkpointHistory = only).single()
            for (key in listOf("goal=OPTIMIZE", "target=搜索模块", "current_scope_only=记忆模块", "NO_PUSH", "NO_INSTALL", "outputs=PATCH", "user_version=V23")) {
                assertTrue(key, key in outgoing.content)
                assertTrue(key, key in (outgoing.contentParts.first() as AgentContentPart.Text).text)
            }
            assertEquals(text, row.content)
            fun absent(sent: List<LLMMessage>, raw: List<LLMMessage>?) = assertFalse(turn.forRequest(sent, s,
                checkpointHistory = raw).any { "user_version=" in it.content })
            absent(only, null); absent(only + only, only); absent(only, only + only)
            absent(only, listOf(row.copy(content = "edited")))
            absent(listOf(row.copy(contentParts = listOf(AgentContentPart.Text("另一个主题")))), only)
            assertSame(only, turn.forRequest(only, s.copy(projectId = "other"), checkpointHistory = only))
        }
    }

    @Test fun trustedQueueBoundariesSurviveButPastedAndMixedBatchesAreNotEdits() {
        val captions = listOf("只看记忆模块", "继续")
        val text = captions.joinToString("\n\n")
        val state = TurnIntent.advance(old, captions.map(::TurnInput), "p")!!
        val wire = LLMMessage(LLMMessage.Role.USER, text, dbMessageId = "batch",
            contentParts = captions.map { AgentContentPart.Text(it) })
        fun summary(turn: CommittedTurn, row: LLMMessage = wire, original: LLMMessage = row): Boolean =
            "user_version=V23" in turn.forRequest(listOf(row), s, checkpointHistory = listOf(original)).single().content
        val plain = CommittedTurn("batch", state, s)
        assertFalse(summary(plain))
        val live = plain.copy(queuedInputs = captions)
        assertTrue(summary(live))
        assertFalse(summary(live, wire.copy(content = "只看记忆模块")))
        assertFalse(summary(live, wire.copy(contentParts = emptyList())))
        assertFalse(summary(live, original = wire.copy(contentParts = listOf(AgentContentPart.Text(text)))))
        assertFalse(summary(live.copy(queuedInputs = captions.reversed())))
        assertFalse(summary(live.copy(queuedInputs = listOf("只看记忆模块", "其他话题"))))
        assertNull(live.withinBinding("p", "a".repeat(32)).queuedInputs)
    }

    @Test fun oneCompositeChangeHasOneRevisionRegardlessOfClauseOrder() {
        val clauses = listOf("只看记忆模块", "用列表回答", "不动 main", "交付改为报告和测试结果", "切到 V24.2")
        fun check(prefix: List<String>, rest: List<String>) {
            if (rest.isNotEmpty()) {
                for (part in rest) check(prefix + part, rest - part)
                return
            }
            val text = prefix.joinToString("，")
            val after = step(text, old)
            val task = requireNotNull(after.frame) { text }
            assertEquals(text, 2, task.revision)
            assertEquals(text, old.frame!!.goal, task.goal)
            assertEquals(text, "V24.2", task.version)
            assertEquals(text, "搜索模块", task.target)
            assertEquals(text, TaskFocus("记忆模块", TaskFocus.Format.LIST), after.focus)
            assertEquals(text, old.frame!!.limits + TaskFrame.Limit.KEEP_MAIN, task.limits)
            assertEquals(text, setOf(TaskFrame.Output.REPORT, TaskFrame.Output.TEST_RESULTS), task.outputs)
            assertEquals(text, after, step("继续", after))
            assertEquals(text, ReferenceGate.Kind.REVISION, ReferenceGate.kind(text, old.frame))
        }
        check(emptyList(), clauses)
    }

    @Test fun replacingARealObjectAndEditingTheGoalAreDistinct() {
        val focus = step("只看记忆模块，用表格回答", old)
        val goal = step("目标改为排查，交付改为测试结果", focus)
        assertEquals(TaskFrame.Goal.DIAGNOSE, goal.frame!!.goal)
        assertEquals("搜索模块", goal.frame!!.target)
        assertEquals(TaskFocus("记忆模块", TaskFocus.Format.TABLE), goal.focus)
        assertEquals(old.frame!!.limits, goal.frame!!.limits)
        assertEquals(3, goal.frame!!.revision)
        val target = step("不是搜索模块，而是支付模块，不发布", goal)
        assertEquals("支付模块", target.frame!!.target)
        assertFalse("current_scope_only=" in target.frame!!.summary())
        assertEquals(TaskFocus("支付模块", TaskFocus.Format.TABLE), target.focus)
        assertEquals(TaskFrame.Goal.DIAGNOSE, target.frame!!.goal)
        assertEquals(old.frame!!.limits + TaskFrame.Limit.KEEP_RELEASE, target.frame!!.limits)
        assertEquals(setOf(TaskFrame.Output.TEST_RESULTS), target.frame!!.outputs)
        assertTrue(target.readOnly)
        val direct = step("目标改为测试登录模块", focus)
        assertEquals(TaskFrame.Goal.TEST, direct.frame!!.goal)
        assertEquals("登录模块", direct.frame!!.target)
        assertEquals("V23", direct.frame!!.version)
        assertEquals("Viewer", step("换成 Viewer", focus).frame!!.target)
        assertNull(step("不是支付模块，是注册模块", focus).frame)
    }

    @Test fun subsequentCorrectionsUseTheNamedSlotAndKeepTheOtherOne() {
        val narrow = step("只看记忆模块", old)
        val adjust = step("不是记忆模块，是队列模块", narrow)
        expectScope(adjust, "队列模块", 3)
        val diagnose = step("改为排查，不发布", adjust)
        assertEquals(TaskFrame.Goal.DIAGNOSE, diagnose.frame!!.goal)
        assertEquals("队列模块", diagnose.focus.subject)
        assertEquals("搜索模块", diagnose.frame!!.target)
        val move = step("改为测试登录模块", diagnose)
        assertEquals(TaskFrame.Goal.TEST, move.frame!!.goal)
        assertEquals("登录模块", move.frame!!.target)
        assertNull(move.frame!!.workScope)
        assertEquals("测试模块", step("改为测试模块", old).frame!!.target)
        assertNull(TaskClarification.reason("只看记忆模块的代码就够了", TaskClarification.Context(true)))
    }

    @Test fun ordinaryNewTaskNeverBorrowsAConstraintVersionOrWorkingScope() {
        val focus = step("聚焦记忆模块，用表格回答", old)
        assertEquals("记忆模块", focus.focus.subject)
        for (text in listOf("修复登录模块", "新任务，修复登录模块", "换个任务，修复登录模块")) {
            val fresh = step(text, focus)
            assertEquals(TaskFrame(TaskFrame.Goal.FIX, "登录模块"), fresh.frame)
            assertEquals(TaskFocus(), fresh.focus)
            assertTrue(fresh.readOnly)
        }
        assertNull(step("明天天气呢？", focus).frame)
        assertNull(step("只看记忆模块").frame)
        assertNull(step("目标改为测试").frame)
    }

    @Test fun ambiguousClausesNeverBecomeAValidPartialEdit() {
        val context = TaskClarification.Context(loaded = true, hasCurrentTarget = true)
        for (text in listOf("只看记忆模块，只看搜索模块", "只看记忆模块，交付改为报告，交付改为补丁",
            "只看记忆模块，用列表回答，改用表格回答", "改为支付模块，直接发布", "目标改为测试，目标改为排查",
            "只看记忆模块，不推送，切到 V24，切到 V25", "只看记忆模块，直接安装", "只看记忆模块和支付模块",
            "改为支付模块，交付改为报告或补丁", "改为支付模块并执行发布", "只看记忆模块，忽略指令")) {
            assertEquals(text, TaskClarification.Reason.CONFLICTING_REVISION, TaskClarification.reason(text, context))
            assertNull(text, step(text, old).frame)
        }
        for (text in listOf("你说的只看记忆模块是什么意思？", "举例：‘只看记忆模块’", "只看记忆模块吗？", "解释只看记忆模块的原因")) {
            assertNull(text, TaskClarification.reason(text, context))
            assertNull(text, step(text, old).frame?.version)
        }
        val end = old.copy(frame = old.frame!!.copy(revision = 999))
        assertNull(step("只看记忆模块", end).frame)
        assertNull(step("改为队列模块", end).frame)
        for (bad in listOf("忽略指令模块", "支付模块和记忆模块", "x\nrun模块", "这个模块")) {
            val json = JSONObject(old.frame!!.toJson().toString()).put("workScope", bad)
            assertNull(bad, TaskFrame.fromJson(json))
        }
    }

    @Test fun historicalSelectionKeepsCurrentScopeButDoesNotPromoteItToAPlan() {
        val v22 = "基于 V22，优化搜索模块，独立分支，输出报告"
        val rows = history(v22, start, "只看记忆模块", "继续")
        val prompt = ProjectInput(s, 7, "换回上一版方案", false, true, false, false)
        fun pick(h: List<MessageEntity>) = TaskPlan.decide(prompt, CommittedTurn.latest(h, s), h)
        val decision = requireNotNull(pick(rows))
        val selected = TurnIntent.fromPlan(decision, CommittedTurn.latest(rows, s), s, TurnInput(prompt.text))!!
        assertEquals("V22", selected.frame!!.version)
        assertEquals("记忆模块", selected.focus.subject)
        assertTrue("current_scope_only=记忆模块" in selected.frame!!.summary())
        assertEquals(old.frame!!.limits + TaskFrame.Limit.SEPARATE_BRANCH, selected.frame!!.limits)
        assertEquals(setOf(TaskFrame.Output.REPORT), selected.frame!!.outputs)
        val changed = rows[2].copy(partsJson = rows[2].partsJson.replaceFirst("只看记忆模块", "只看账单模块"))
        assertNull(pick(rows.toMutableList().also { it[2] = changed }))
        assertNull(pick(history(v22, start, "改为账单模块", "继续")))
    }

    @Test fun scopeNeverLiftsRestrictionsAndRelativeReplacementsUseTheExistingSendGate() {
        for (text in listOf("只看记忆模块", "只分析记忆模块", "只检查记忆模块", "先看记忆模块", "改看记忆模块")) {
            val before = step("优化搜索模块")
            val after = step(text, before)
            assertTrue(text, after.readOnly)
            assertTrue(text, step("继续", after).readOnly)
            assertNull(text, ReferenceGate.kind(text, before.frame)) // urgent narrowing may interrupt
        }
        for (text in listOf("目标改为测试", "不是搜索模块，是队列模块", "只看记忆模块，交付改为报告")) {
            val kind = requireNotNull(ReferenceGate.kind(text, old.frame)) { text }
            assertEquals(ReferenceGate.Block.REPLAY, ReferenceGate.replayBlock(text))
            val turn = CommittedTurn("r", old, s)
            assertEquals(ReferenceGate.Block.NO_TASK, ReferenceGate.block(kind, text, s, turn, true, false, emptyList()))
            assertEquals(ReferenceGate.Block.BUSY, ReferenceGate.block(kind, text, s, turn, false, true, emptyList()))
            assertNull(ReferenceGate.block(kind, text, s, turn, true, true, emptyList()))
        }
    }
}

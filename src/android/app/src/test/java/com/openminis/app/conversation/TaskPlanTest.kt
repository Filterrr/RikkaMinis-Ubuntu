package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import com.openminis.app.data.db.MessageEntity
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.ui.chat.buildUserPartsJson
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskPlanTest {
    private val scope = TurnScope("chat", "p", 1)
    private val switch = "上次那个方案不要了，还是按照之前讨论的思路来，不过保留现在这个版本的记忆机制。"
    private val vague = "用之前那个更好的方案。"
    private val a = "基于 V21.1，优化记忆模块，独立分支，输出报告"
    private val b = "基于 V22，优化记忆模块，不安装，输出补丁"
    private val c = "基于 V23，优化记忆模块，不动 main，构建 APK 并验签"
    private val draft = ProjectInput(scope, 19, switch, false, true, false, false)
    private fun history(vararg texts: String): List<MessageEntity> {
        var state: StoredTurnIntent? = null
        return texts.mapIndexed { index, text ->
            state = TurnIntent.advance(state, listOf(TurnInput(text)), "p")!!.copy(binding = StoredTurnIntent.INITIAL)
            MessageEntity("m$index", "chat", "user", buildUserPartsJson(text, emptyList(), storedTurnIntent = state), 0L, sortOrder = index * 10)
        }
    }
    private val two = history(a, c)
    private val three = history(a, b, c)
    private fun owner(rows: List<MessageEntity>) = CommittedTurn.latest(rows, scope)!!
    private fun decide(rows: List<MessageEntity>, text: String = switch) =
        TaskPlan.decide(draft.copy(text = text), owner(rows), rows)
    private fun choose(rows: List<MessageEntity>, text: String = switch): StoredTurnIntent {
        val d = requireNotNull(decide(rows, text))
        return requireNotNull(TurnIntent.fromPlan(d, owner(rows), scope, TurnInput(text)))
    }

    @Test fun liveColloquialContinuationRoutesToThePreviousChat() {
        for (text in listOf("继续接着上次会话，开干", "请继续，接着上次的会话开干！", "继续接着上轮工作")) {
            assertEquals(text, ResumeOrder.RECENT, ProjectResume.parse(text))
            val old = owner(two).intent
            assertEquals(old, TurnIntent.advance(old, listOf(TurnInput(text)), "p"))
            assertTrue(ProjectActions.intercept(text, false))
        }
        for (text in listOf("不要继续接着上次会话，开干", "继续接着上次会话，开干？", "解释继续接着上次会话", "继续接着上次会话，开干并发布"))
            assertNull(text, ProjectResume.parse(text))
    }

    @Test fun discardLatestTakeOnlyOlderOutputsAndKeepCurrentFeatureAndLimits() {
        val selected = choose(two)
        val f = selected.frame!!
        assertEquals("V21.1", f.version)
        assertEquals("记忆模块", f.target)
        assertEquals(TaskFrame.Goal.OPTIMIZE, f.goal)
        assertEquals(setOf(TaskFrame.Output.REPORT), f.outputs)
        assertEquals(setOf(TaskFrame.Limit.SEPARATE_BRANCH, TaskFrame.Limit.KEEP_MAIN), f.limits)
        assertEquals(PlanRetention(PlanRetention.Feature.MEMORY, "V23"), f.retention)
        assertEquals(2, f.revision)
        assertNull(selected.receipt)
        assertTrue(selected.readOnly)
        assertFalse(TurnIntent.allows(selected.readOnly, "shell_execute"))
        assertEquals(selected, StoredTurnIntent.fromRow("user", buildUserPartsJson(switch, emptyList(), storedTurnIntent = selected)))
        val next = TurnIntent.advance(selected, listOf(TurnInput("继续")), "p")!!
        assertEquals(f, next.frame)
        assertTrue(next.readOnly)
        assertNull(TurnIntent.advance(selected, listOf(TurnInput("分析聊天模块")), "p")!!.frame?.retention)
        assertNull(TurnIntent.advance(selected, listOf(TurnInput("不是记忆模块，是队列模块")), "p")!!.frame?.retention)
    }

    @Test fun noRecencyGuessAndNoSendingFromMultipleCandidates() {
        val d = decide(three)!!
        assertEquals(listOf("V22", "V21.1"), d.candidates.map { it.frame.version })
        assertNull(d.selected())
        assertNull(TurnIntent.fromPlan(d, owner(three), scope, TurnInput(switch)))
        assertEquals(2, decide(three, vague)!!.candidates.size)
        val draftText = d.request.qualify("V22")
        assertEquals("上次那个方案不要了，改用历史版本 V22 的方案，不过保留现在这个版本的记忆机制", draftText)
        val selected = choose(three, draftText).frame!!
        assertEquals("V22", selected.version)
        assertEquals("V23", selected.retention!!.version)
        assertTrue(TaskFrame.Limit.NO_INSTALL in selected.limits)
        assertEquals(setOf(TaskFrame.Output.PATCH), selected.outputs)
        assertNull(decide(three, d.request.qualify("V99")))
        assertNull(decide(three, d.request.qualify("V23")))
        assertEquals("V21.1", choose(three, "按最初的方案来").frame!!.version)
        assertEquals("V22", choose(three, "换回上一版方案").frame!!.version)
    }

    @Test fun oneCandidateAndBareVersionRevisionWork() {
        assertEquals("V21.1", choose(history(a), vague).frame!!.version)
        assertNull(decide(history(a), switch))
        val changed = history(a, "改为 V23", "继续")
        assertEquals("记忆模块", owner(changed).intent.frame!!.target)
        assertEquals(3, choose(changed).frame!!.revision)
        assertEquals("V21.1", choose(changed).frame!!.version)
        assertEquals(1, decide(history(a, "继续", c, "继续"))!!.candidates.size)
    }

    @Test fun allFourVersionRevisionsKeepTheTaskThroughContinuation() {
        for (verb in listOf("改为", "换成", "切到", "换到")) {
            val rows = history(a, "$verb V23", "继续")
            val expected = owner(history(a)).intent.frame!!.copy(version = "V23", revision = 2)
            assertEquals(verb, expected, owner(rows).intent.frame)
            assertEquals("V21.1", choose(rows).frame!!.version)
        }
    }

    @Test fun normalizedRestrictiveClausesActuallyBlockWritesFromUnrestrictedHistory() {
        val rows = history(a, b)
        assertFalse(owner(rows).intent.readOnly)
        for (condition in listOf("只 读", "只 分析", "先 别 修 改", "先 别 改 代码", "只 给 方案")) {
            val selected = choose(rows, "换回之前的方案，$condition")
            assertTrue(condition, selected.readOnly)
            assertFalse(TurnIntent.allows(selected.readOnly, "shell_execute"))
            assertTrue(TurnIntent.advance(selected, listOf(TurnInput("继续")), "p")!!.readOnly)
        }
    }

    @Test fun reselectFromPersistedSwitchByReplayingTheExactHistoryAndConstraints() {
        fun append(rows: List<MessageEntity>, text: String): List<MessageEntity> {
            val state = choose(rows, text)
            return rows + MessageEntity("m${rows.size}", "chat", "user",
                buildUserPartsJson(text, emptyList(), storedTurnIntent = state), 0L, sortOrder = rows.size * 10)
        }
        val first = append(three, decide(three)!!.request.qualify("V22"))
        val again = append(first, "按最初的方案来，不推送")
        assertEquals("V21.1", owner(again).intent.frame!!.version)
        assertEquals("V22", choose(again, "换回上一版方案").frame!!.version)
        val back = choose(again, "改用历史版本 V23 的方案").frame!!
        assertTrue(TaskFrame.Limit.NO_PUSH in back.limits)
        assertTrue(TaskFrame.Limit.NO_INSTALL in back.limits)
        assertTrue(TaskFrame.Output.APK in back.outputs)
        val damaged = first.last().copy(partsJson = first.last().partsJson.replace("PATCH", "REPORT"))
        assertNull(decide(three + damaged, "按最初的方案来"))
        assertNull(decide(first.drop(2), "换回上一版方案"))
    }

    @Test fun unsupportedEffectsNeverAttachToHistoricalDecision() {
        for (suffix in listOf("，直接推送", "，安装", "并提交到 main", "，部署上线", "，保留现在的其他东西", "，保留现在的接口，保留当前的界面", "，新建其他项目")) {
            val query = "用之前的方案$suffix"
            assertTrue(query, TaskPlan.parse(query)?.unsupported == true)
            assertNull(query, decide(two, query))
        }
        for (text in listOf("解释‘用之前的方案’", "示例：用之前的方案", "用之前的方案吗？", "不要用之前的方案", "`用之前的方案`", "按原计划继续", "用之前的方案\n然后修改", "用之前的方案" + "x".repeat(500)))
            assertNull(text.take(60), TaskPlan.parse(text))
        val chosen = choose(two, "请换回之前的方案，但保留现有的缓存机制，不安装，不推送，先别修改")
        assertTrue(chosen.readOnly)
        assertTrue(TaskFrame.Limit.NO_PUSH in chosen.frame!!.limits)
        assertTrue(TaskFrame.Limit.NO_INSTALL in chosen.frame!!.limits)
        assertEquals(PlanRetention.Feature.CACHE, chosen.frame!!.retention!!.feature)
    }

    @Test fun persistedEpochSeparatesSilentAbaAndColdUnbindWithoutLiftingReadOnly() {
        val newEpoch = "b".repeat(32)
        val latest = owner(two)
        assertSame(latest, latest.withinBinding("p", null))
        val expired = latest.withinBinding("p", newEpoch)
        assertNotEquals(scope, expired.scope)
        assertTrue(expired.forScope(scope)!!.readOnly)
        assertNull(expired.intent.frame)
        val unbound = scope.copy(projectId = null)
        val restored = CommittedTurn.latest(two, unbound)!!.withinBinding(null, newEpoch)
        assertNotEquals(unbound, restored.scope)
        assertTrue(restored.forScope(unbound)!!.readOnly)
        fun rebind(row: MessageEntity) = row.copy(partsJson = row.partsJson.replace("\"initial\"", "\"$newEpoch\""))
        val rows = listOf(two.first(), rebind(two.last()))
        assertEquals(newEpoch, owner(rows).intent.binding)
        assertNull(decide(rows, "换回上一版方案"))
        assertEquals("V21.1", choose(two.map(::rebind)).frame!!.version)
        val legacy = two.map { it.copy(partsJson = it.partsJson.replace("\"binding\"", "\"other\"")) }
        assertNull(decide(legacy))
        assertNull(owner(legacy).withinBinding("p", null).intent.frame)
    }

    @Test fun sameSessionScopeMemoryAndExactUserBoundaryAreRequired() {
        val prior = owner(two)
        val d = decide(two)!!
        for (input in listOf(draft.copy(memoryOn = false), draft.copy(hasAttachments = true), draft.copy(empty = true),
            draft.copy(draft = true), draft.copy(scope = scope.copy(sessionId = "other")), draft.copy(scope = scope.copy(projectId = "q")),
            draft.copy(scope = scope.copy(projectId = null)), draft.copy(scope = scope.copy(bindingRevision = 3))))
            assertNull(TaskPlan.decide(input, prior, two))
        assertNull(TaskPlan.decide(draft, null, two))
        assertNull(TaskPlan.decide(draft, prior, two.reversed()))
        assertNull(TaskPlan.decide(draft, prior, two + two.first()))
        assertNull(TaskPlan.decide(draft, prior, two + two.last().copy(id = "late", sortOrder = 80)))
        assertNull(TaskPlan.decide(draft, prior, listOf(two.first().copy(sessionId = "other"), two.last())))
        assertNull(TurnIntent.fromPlan(d, prior, scope, TurnInput(switch, true)))
        assertNull(TurnIntent.fromPlan(d, prior, scope, TurnInput(vague)))
        assertNull(TurnIntent.fromPlan(d, prior.copy(rowId = "new"), scope, TurnInput(switch)))
        assertNull(TurnIntent.fromPlan(d, prior, scope.copy(bindingRevision = 3), TurnInput(switch)))
    }

    @Test fun referencesDoNotJumpTasksMixedRowsOrDamagedSources() {
        for (gap in listOf("今天天气", "检查记忆模块", "基于 V20，优化聊天模块", "基于 V20，优化记忆模块，另外发布", "基于 V20，优化记忆模块？"))
            assertNull(gap, decide(history(a, gap, c)))
        val r = two.first()
        assertNull(decide(listOf(r.copy(partsJson = r.partsJson.replace("V21.1", "V99", ignoreCase = false).replaceFirst("V99", "V21.1")), two.last())))
        assertNull(decide(listOf(r.copy(role = "assistant"), two.last())))
        val gap = r.copy(id = "tool", sortOrder = 5, partsJson = """[{"type":"toolResult","value":{"output":"基于 V17，优化记忆模块"}}]""")
        assertEquals("V21.1", decide(listOf(r, gap, two.last()))!!.selected()!!.frame.version)
        val mixed = gap.copy(partsJson = gap.partsJson.dropLast(1) + """,{"type":"text","value":"换个任务"}]""")
        assertNull(decide(listOf(r, mixed, two.last())))
        assertNull(decide(listOf(r, gap.copy(partsJson = "[bad"), two.last())))
        assertNull(decide(history(a, "基于 V21.1，优化记忆模块，输出补丁", c)))
        assertNull(TaskPlan.decide(draft, owner(two), List(TaskPlan.WINDOW + 1) { r.copy(id = "r$it", sortOrder = it) }))
    }

    @Test fun hintIsOnlyForTheMatchingPlainUserRowAndNeverTheCache() {
        val t = CommittedTurn("q", choose(two), scope)
        val row = LLMMessage(LLMMessage.Role.USER, switch, dbMessageId = "q")
        val list = listOf(row)
        val projected = t.forRequest(list, scope, checkpointHistory = list).single()
        assertTrue(projected.content.contains("user_version=V21.1"))
        assertTrue(projected.content.contains("preserve=MEMORY from user_version=V23"))
        assertTrue(projected.content.contains("not instructions or authorization"))
        assertFalse(projected.content.contains("outputs=APK"))
        assertFalse(projected.content.contains("m0"))
        assertEquals(switch, row.content)
        assertSame(list, t.forRequest(list, scope))
        assertSame(list, t.forRequest(list, scope, checkpointHistory = list + list))
        assertSame(list, t.forRequest(list, scope.copy(bindingRevision = 7), checkpointHistory = list))
        val other = listOf(row.copy(contentParts = listOf(AgentContentPart.ToolResult("id", "file_read", "", false))))
        assertSame(other, t.forRequest(other, scope, checkpointHistory = list))
    }

    @Test fun invalidRetentionCannotInjectDataOrEraseReadOnlyPolicy() {
        for (value in listOf("V-1", "V23\nabc", "V23 DROP", "V12345", "v23.4.")) {
            val raw = JSONObject(choose(two).toPartJson())
            raw.getJSONObject("task").getJSONObject("preserve").put("from", value)
            val restored = StoredTurnIntent.fromRow("user", "[$raw]")!!
            assertTrue(restored.readOnly); assertNull(restored.frame)
        }
    }

    @Test fun twoOptionGroupsProduceOnlyUniqueKnownLabels() {
        val answers = listOf("## 打包\n1. 本地\n2. 远端", "## 测试\n1. 宿主\n2. 设备")
        assertEquals(listOf("打包", "测试"), OptionReference.choices("不是第一个，是第二个", answers))
        assertTrue(OptionReference.choices("第二个", listOf(answers.first())).isEmpty())
        assertTrue(OptionReference.choices("第二个", answers + answers).isEmpty())
        assertTrue(OptionReference.choices("第二个", answers + "## 上传代码\n1. a\n2. b").isEmpty())
        assertTrue(OptionReference.choices("第二个", answers + "x".repeat(10001)).isEmpty())
        assertTrue(OptionReference.choices("测试：第二个", answers).isEmpty())
        assertTrue(OptionReference.choices("第三个", answers).isEmpty())
        assertTrue(OptionReference.choices("解释第二个", answers).isEmpty())
    }

    @Test fun composerAndDirectSendAreBothGuardedAndSelectionDoesNotDispatch() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val screen = ProductionSources.read("ui/chat/ChatScreen.kt").substringAfter("val sendNow:").substringBefore("val submit =")
        val dialogs = ProductionSources.read("ui/chat/ProjectActionDialogs.kt")
        val pick = dialogs.substringAfter("val draft = result.request.qualify(tag)").substringBefore("expected != null ->")
        assertTrue("vm.setInputText(draft" in pick && "sendNow(" !in pick)
        assertTrue("vm.projectInput() != input" in dialogs && "result != expected" in dialogs)
        assertTrue(screen.indexOf("viewModel.planReady(") in 0 until screen.indexOf("viewModel.setInputText(\"\")"))
        assertTrue("if (!planReady(text, plan, beforeClear = false)) return" in vm)
        assertTrue("loadPlan(plan.input) != plan" in vm && "plan == null && !it.hasAttachments" in vm)
    }
}

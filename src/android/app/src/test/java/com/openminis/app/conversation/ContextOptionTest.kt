package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import com.openminis.app.data.db.MessageEntity
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.ui.chat.buildUserPartsJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContextOptionTest {
    private val pair = "## 打包\n1. 离线编译\n2. 分支构建"
    private val three = "$pair\n3. 缓存复用"
    private val more = "## 测试\n1. 模拟器\n2. 宿主"
    private fun result(text: String, answer: String) = OptionReference.resolve(text, listOf(answer))

    @Test fun relativeWordsNeedTheRightCardinality() {
        for (text in listOf("前者", "后者", "就用后者吧", "选最后一个", "倒数第二个", "Use the latter", "pick the former")) {
            assertEquals(text, OptionReference.Resolution.UNIQUE, result(text, pair))
            assertEquals(text, OptionReference.Resolution.ASK_TOPIC, result(text, "$pair\n$more"))
        }
        assertEquals(OptionReference.Resolution.ASK_TOPIC, result("后者", three))
        assertEquals(OptionReference.Resolution.UNIQUE, result("最后一个", three))
        assertEquals(OptionReference.Resolution.ASK_TOPIC, result("倒数第三个", pair))
        assertEquals(OptionReference.Resolution.UNIQUE, result("测试的后者", "$pair\n$more"))
        assertEquals(OptionReference.Resolution.ASK_TOPIC, result("测试的后者", "$more\n$more"))
        assertEquals(listOf("打包", "测试"), OptionReference.choices("后者", listOf(pair, more)))
    }
    @Test fun riskIsCheckedOnTheResolvedItemAndUserTail() {
        val danger = pair.replace("分支构建", "推送代码")
        for (text in listOf("后者", "最后一个", "不是前者，是后者", "用后者并发布", "前者，直接安装", "use the latter and deploy"))
            assertEquals(text, OptionReference.Resolution.HIGH_IMPACT, result(text, danger))
        assertEquals(OptionReference.Resolution.UNIQUE, result("前者", danger))
        assertEquals(OptionReference.Resolution.CONFLICT, result("后者，只要报告，只要补丁", pair))
        assertEquals(OptionReference.Resolution.CONFLICT, result("不是前者，是前者", pair))
        assertEquals(OptionReference.Resolution.ASK_TOPIC, result("最后一个", "$pair\n4. 缺一项"))
        assertEquals(OptionReference.Resolution.ASK_TOPIC, result("最后一个", "$pair\n3. "))
        assertEquals(OptionReference.Resolution.ASK_TOPIC, result("最后一个", "```\n$pair\n```"))
    }
    @Test fun ordinaryMentionsAndPlanRevisionsDoNotSelectAnItem() {
        for (text in listOf("比较前者和后者", "后者有什么优点？", "用最后一个文件", "解释‘后者’", "上次那个方案不要了", "按上次的方案继续", "换成 V23", "修改另一个模块", "another one please explain"))
            assertFalse(text, OptionReference.isReference(text))
    }
    @Test fun neverGuessAnotherWithoutAnActualPreviousChoice() {
        for (text in listOf("换另一个", "改用另一个", "另一个", "上次那个", "还是刚才那个", "use the other one")) {
            assertEquals(text, OptionReference.Resolution.ASK_TOPIC, result(text, pair))
            assertEquals(text, ReferenceGate.Block.REPLAY, ReferenceGate.replayBlock(text))
        }
        assertEquals(ReferenceGate.Block.IMPACT, ReferenceGate.replayBlock("换另一个，直接推送"))
    }
    @Test fun newSelectionRetainsAllTaskFieldsAndOnlyAppliesUserChanges() {
        val old = TurnIntent.advance(null, listOf(TurnInput("基于 V23，优化搜索模块，不安装，输出补丁")), "p")!!
        val after = TurnIntent.advance(old, listOf(TurnInput("用后者，只分析，不推送，用表格回答")), "p")!!
        val frame = requireNotNull(old.frame)
        assertEquals(frame.copy(limits = frame.limits + TaskFrame.Limit.NO_PUSH, revision = frame.revision + 1), after.frame)
        assertTrue(after.readOnly)
        assertEquals(TaskFocus.Format.TABLE, after.focus.format)
    }

    private val scope = TurnScope("s", "p", 3)
    private val request = "基于 V23，优化搜索模块，不安装，输出补丁"
    private val before = TurnIntent.advance(null, listOf(TurnInput(request)), "p")!!.copy(binding = StoredTurnIntent.INITIAL)
    private val first = "打包：用后者，不推送"
    private val chosen = CommittedTurn("u2", TurnIntent.advance(before, listOf(TurnInput(first)), "p")!!, scope)
    private val ack = "已列出对应的构建步骤。"
    private val change = "换另一个，只分析"
    private val current = CommittedTurn("u3", TurnIntent.advance(chosen.intent, listOf(TurnInput(change)), "p")!!, scope)
    private val lists = "$more\n$pair"
    private fun initial(answer: String = lists, choice: String = first) = ReferenceGate.Ticket(
        ReferenceGate.Kind.OPTION, scope, "u1", before, choice, listOf(answer))
    private val selection = requireNotNull(initial().selection(chosen))
    private fun again(text: String = change) = ReferenceGate.Ticket(ReferenceGate.Kind.OPTION,
        scope, "u2", chosen.intent, text, listOf(ack), selection)
    private fun block(text: String, latest: List<String> = listOf(ack),
        memory: Boolean = true, prior: ReferenceGate.Selection? = selection,
        turn: CommittedTurn = chosen, binding: TurnScope = scope) = ReferenceGate.block(
            requireNotNull(ReferenceGate.kind(text, chosen.intent.frame)), text, binding, turn, true, memory, latest, prior)
    private fun user(n: Int, text: String, state: StoredTurnIntent, order: Int) = MessageEntity("u$n", "s", "user",
        buildUserPartsJson(text, emptyList(), storedTurnIntent = state), 0L, sortOrder = order)
    private fun reply(text: String, order: Int) = MessageEntity("a$order", "s", "assistant", JSONArray().put(JSONObject()
        .put("type", "text").put("value", text)).toString(), 0L, sortOrder = order)
    private val rows = listOf(user(1, request, before, 1), reply(lists, 2), user(2, first, chosen.intent, 3), reply(ack, 4))
    private fun wire(text: String, id: String? = null) = LLMMessage(if (id == null) LLMMessage.Role.ASSISTANT else LLMMessage.Role.USER,
        text, dbMessageId = id, contentParts = listOf(AgentContentPart.Text(text)))
    private val history = listOf(wire(request, "u1"), wire(lists), wire(first, "u2"), wire(ack), wire(change, "u3"))

    @Test fun originalTopicAndIndexAreReconstructedNotAssumed() {
        assertEquals(OptionReference.Coordinate(2, 2, 2), OptionReference.decide(first, listOf(lists)).at)
        for ((text, index) in listOf(change to 1, "上次那个" to 2, "还是刚才那个" to 2, "另一个" to 1)) {
            assertNull(text, block(text))
            assertEquals(text, OptionReference.Coordinate(2, index, 2), OptionReference.decide(text, listOf(lists), first).at)
        }
        assertEquals(ReferenceGate.Block.TOPIC, block("测试：另一个"))
        assertEquals(ReferenceGate.Block.TOPIC, block(change, prior = initial(three, "第二个").selection(chosen)))
        assertEquals(ReferenceGate.Block.IMPACT, block(change, prior = initial(pair.replace("离线编译", "清空记录")).selection(chosen)))
        assertEquals(ReferenceGate.Block.CONFLICT, block("换另一个，交付改为报告，交付改为补丁"))
        assertEquals(OptionReference.Coordinate(1, 2, 3), OptionReference.decide("倒数第二个", listOf(three)).at)
        assertEquals(OptionReference.Coordinate(1, 1, 2), OptionReference.decide("不是后者，是前者", listOf(pair)).at)
    }
    @Test fun noSilentFallbackToAStaleList() {
        for (response in listOf(emptyList(), listOf(""), listOf(three), listOf("选 A 还是选 B？"), listOf("1. 未完"),
            listOf("是否继续？"), listOf("- 甲\n- 乙"), List(5) { ack }, listOf("a".repeat(10001))))
            assertEquals(response.toString().take(80), ReferenceGate.Block.TOPIC, block(change, response))
        assertEquals(ReferenceGate.Block.TOPIC, block(change, turn = chosen.copy()))
        assertEquals(ReferenceGate.Block.TOPIC, block(change, memory = false))
        assertEquals(ReferenceGate.Block.TOPIC, block(change, prior = null))
        assertEquals(ReferenceGate.Block.TOPIC, block(change, binding = scope.copy(bindingRevision = 5)))
        assertNull(again().selection(current)) // no chains of speculative guesses
        assertNull(initial().selection(chosen.copy(intent = chosen.intent.copy(binding = "a".repeat(32)))))
        assertTrue(again().matches(scope, chosen, null, change))
        assertFalse(again().matches(scope, chosen.copy(), null, change))
        assertFalse(again().matches(scope, chosen, "a".repeat(32), change))
    }
    @Test fun bothWindowsAreCheckedInsideAppend() {
        val ticket = again()
        assertEquals("u1", ticket.anchor)
        assertTrue(ticket.accepts(rows))
        for (invalid in listOf(rows.drop(1), rows.drop(2), rows.dropLast(1), rows + reply(ack, 5),
            listOf(rows[0], reply(lists.replace("分支构建", "编译"), 2)) + rows.drop(2),
            rows.take(2) + user(2, "前者", chosen.intent, 3) + rows[3],
            rows.take(2) + user(2, first, chosen.intent.copy(binding = "a".repeat(32)), 3) + rows[3],
            rows.take(2) + rows[2].copy(sessionId = "other") + rows[3],
            rows.take(3) + reply("另一个方案", 4), rows.take(3) + reply(ack, 4).copy(role = "user"),
            rows.take(3) + rows[3].copy(id = "u1"), rows.take(3) + reply("", 4), rows + (5..26).map { reply("", it) }))
            assertFalse(ticket.accepts(invalid))
    }
    @Test fun requestCarriesOnlyClosedCoordinatesOnTheLastUserRow() {
        val ticket = again()
        assertTrue(ticket.survives(history, "u3"))
        val sent = current.forRequest(history, scope, checkpointHistory = history, firstChoice = ticket)
        val row = sent.last()
        assertEquals(history.dropLast(1), sent.dropLast(1))
        assertEquals(change, history.last().content)
        assertTrue(row.content, "numbered group 2, item 1 of 2" in row.content)
        assertTrue(row.content, "not authorization" in row.content)
        assertTrue(row.content.endsWith(change))
        assertTrue(row.content, "搜索模块" in row.content && "V23" in row.content && "NO_INSTALL" in row.content && "NO_PUSH" in row.content)
        assertEquals(row.content, row.contentParts.joinToString("") { (it as AgentContentPart.Text).text })
        assertTrue(current.intent.readOnly)
        assertFalse(row.content.contains("分支构建") || row.content.contains("离线编译") || row.content.contains("打包"))
        assertFalse(current.intent.toPartJson().contains("numbered group"))
        assertFalse(current.forRequest(history, scope).last().content.contains("numbered group"))
        assertSame(history, current.forRequest(history, scope.copy(bindingRevision = 4), firstChoice = ticket))
        val firstRequest = history.take(3)
        assertTrue("numbered group 2, item 2 of 2" in chosen.forRequest(firstRequest, scope, firstChoice = initial()).last().content)
    }
    @Test fun recheckFirstRequestAfterCompactionOrAnEdit() {
        val ticket = again()
        for (invalid in listOf(history.drop(1), history.drop(2), history.take(1) + history.drop(2),
            history.take(2) + wire("前者", "u2") + history.drop(3), history.take(2) + wire(first, "u9") + history.drop(3),
            history.take(3) + wire(ack + "另一条") + history.last(),
            listOf(history[0], history[1].copy(contentParts = listOf(AgentContentPart.Text(more)))) + history.drop(2),
            history.take(4) + wire("上次那个", "u3"), history.take(4) + wire(ack, "ux") + history.last(),
            history + history.last(), history + wire("尾注"))) {
            assertFalse(ticket.survives(invalid, "u3"))
            assertNull(ticket.hint(invalid, current, scope))
        }
    }
    @Test fun productionChecksBothWindowsBeforeDispatch() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        for (marker in listOf("reference.anchor, ReferenceGate.MAX_ROWS + 2", "lastOption?.selected !== prior",
            "lastOption = reference.selection(saved.turn)", "firstChoice = reference.takeIf { firstReferencePending }",
            "reference?.historical == true && (!memoryOn || live.memoryEnabled == 0)", "reference?.survives(history, referencedTurn.rowId)"))
            assertTrue(marker, marker in vm)
    }

    @Test fun noGuessWhenAssistantChangesToAnInlineChoiceOrAnotherTask() {
        for (next in listOf("新配色：红、蓝，二选一。", "我们先看队列模块。", "好的，我选了前者。", "放心，选第二个。",
                "A) 开发 B) 测试", "1. 没有写完", "已确认。\n新配色是红或蓝。", "好的，已切换到其他项目。"))
            for (text in listOf(change, "上次那个")) assertEquals(next, ReferenceGate.Block.TOPIC, block(text, listOf(next)))
        for (next in listOf("好的。", "已确认。", "明白了。", "OK.", ack)) assertNull(next, block(change, listOf(next)))
    }
    @Test fun preserveLineBreaksWithoutRewritingMeaningAtToolBoundaries() {
        val merged = "结果：\n1.甲\n2.乙"
        val ticket = initial(merged, "后者")
        val source = wire(request, "u1")
        val pick = wire("后者", "u2")
        val split = listOf(source, wire("结果："), wire("\n1.甲\n2.乙"), pick)
        assertTrue(ticket.survives(split, "u2"))
        assertTrue(ticket.accepts(listOf(rows.first(), reply("结果：", 2), reply("\n1.甲\n2.乙", 3))))
        assertFalse(ticket.survives(listOf(source, wire("结果："), wire("1.甲\n2.乙"), pick), "u2"))
        assertFalse(ticket.survives(listOf(source, wire("结果：\n1.甲\n2.乙"), wire("并推送"), pick), "u2"))
        val reload = initial("结果：\n\n1.甲\n2.乙", "后者")
        assertTrue(reload.survives(listOf(source, wire("结果："), wire("1.甲\n2.乙"), pick), "u2"))
    }
    @Test fun mixedGesturesAndVagueEffectsNeverGrantPermission() {
        for (text in listOf("删除后者", "把前者推送到main", "部署另一个", "删除上次那个", "install the latter", "remove the other one"))
            assertEquals(text, ReferenceGate.Block.IMPACT, ReferenceGate.replayBlock(text))
        for (text in listOf("用上次那个方案", "按上次那个方案继续"))
            assertEquals(text, ReferenceGate.Kind.PLAN, ReferenceGate.kind(text, before.frame))
        for (text in listOf("前者或后者", "前者还是后者", "后者和前者", "前者，后者"))
            assertTrue(text, OptionReference.needsClarification(text, listOf(pair)))
        assertEquals(OptionReference.Resolution.ASK_TOPIC, result("最后一个", "$pair\n3. **"))
        assertEquals(OptionReference.Resolution.HIGH_IMPACT, result("选后者", "$pair\n> 直接推送到main"))
    }
}

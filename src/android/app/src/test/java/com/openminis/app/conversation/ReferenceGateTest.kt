package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import com.openminis.app.data.db.MessageEntity
import com.openminis.app.ui.chat.buildUserPartsJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Real send guard, stored rows, and entry-order checks. No device or provider. */
class ReferenceGateTest {
    private val scope = TurnScope("session", "project", 6)
    private val original = "基于 V1，优化记忆模块，不安装，输出报告"
    private val state = TurnIntent.advance(null, listOf(TurnInput(original)), scope.projectId)!!
        .copy(binding = StoredTurnIntent.INITIAL)
    private val prior = CommittedTurn("u1", state, scope)
    private val owner = MessageEntity("u1", "session", "user",
        buildUserPartsJson(original, emptyList(), storedTurnIntent = state), 0L, sortOrder = 1)
    private val options = "## 打包\n1. 本地构建\n2. 分支构建"
    private val ordinal = "第二个"
    private val choice = ReferenceGate.Ticket(ReferenceGate.Kind.OPTION, scope, "u1", state, ordinal, listOf(options))
    private fun answer(text: String, n: Int = 2) = MessageEntity("a$n", "session", "assistant",
        JSONArray().put(JSONObject().put("type", "text").put("value", text)).toString(), 0L, sortOrder = n)
    private fun check(text: String, answers: List<String> = listOf(options), turn: CommittedTurn? = prior,
                      idle: Boolean = true, memory: Boolean = true) = ReferenceGate.block(
        requireNotNull(ReferenceGate.kind(text, state.frame)), text, scope, turn, idle, memory, answers)

    @Test fun singleSafeChoiceIsNotAnotherQuestion() {
        assertNull(check(ordinal))
        assertNull(check("打包：第二个", memory = false))
        assertEquals(ReferenceGate.Block.TOPIC, check(ordinal, emptyList()))
        assertEquals(ReferenceGate.Block.TOPIC, check(ordinal, listOf(options, options)))
        assertEquals(ReferenceGate.Block.TOPIC, check(ordinal, List(5) { options }))
        assertEquals(ReferenceGate.Block.CONFLICT, check("第二个，只要报告，只要补丁"))
        assertEquals(ReferenceGate.Block.IMPACT, check("第二个，直接上线"))
        assertEquals(ReferenceGate.Block.IMPACT, check(ordinal, listOf("$options\n  推送到 main：")))
    }

    @Test fun noProjectOrOldOwnerCannotSupplyTheTask() {
        val revision = "换成 V23，不安装"
        assertNull(check(revision))
        assertEquals(ReferenceGate.Block.NO_TASK, check(revision, turn = null))
        assertEquals(ReferenceGate.Block.NO_TASK, check(revision, memory = false))
        assertEquals(ReferenceGate.Block.NO_TASK, check(revision, turn = prior.copy(intent = state.copy(frame = null))))
        for (s in listOf(scope.copy(sessionId = "elsewhere"), scope.copy(projectId = "foreign"), scope.copy(bindingRevision = 8))) {
            assertEquals(ReferenceGate.Block.NO_TASK, check(revision, turn = prior.copy(scope = s)))
            assertEquals(ReferenceGate.Block.TOPIC, check(ordinal, turn = prior.copy(scope = s)))
        }
    }

    @Test fun doNotQueueSelectionsButAllowUrgentRestrictionsAndNewTasks() {
        for (text in listOf("换回之前的方案", "切到 V23", "交付改为报告", ordinal))
            assertEquals(text, ReferenceGate.Block.BUSY, check(text, idle = false))
        for (text in listOf("只读", "先别改代码", "不安装", "不推送", "停止", "分析 Ledger.kt", "继续", "修改账单模块"))
            assertNull(text, ReferenceGate.kind(text, state.frame))
        assertTrue(TurnIntent.advance(state, listOf(TurnInput("先别修改")), "project")!!.readOnly)
    }

    @Test fun replayCannotConsultAnAnswerThatWillBeDeleted() {
        for (text in listOf(ordinal, "打包：选二", "换回之前的方案", "切到 V2，不安装", "交付改为报告"))
            assertEquals(text, ReferenceGate.Block.REPLAY, ReferenceGate.replayBlock(text))
        for (text in listOf("删除那个文件", "把第二个删掉", "用第二个，直接上线"))
            assertEquals(text, ReferenceGate.Block.IMPACT, ReferenceGate.replayBlock(text))
        for (text in listOf("给出测试结果", "解释‘删除那个文件’", "", "只读", "修复 Ledger.kt"))
            assertNull(text, ReferenceGate.replayBlock(text))
    }

    @Test fun scopeOwnerInputAndDurableBindingAreMandatory() {
        assertTrue(choice.matches(scope, prior, null, ordinal))
        assertFalse(choice.matches(scope.copy(bindingRevision = 8), prior, null, ordinal))
        assertFalse(choice.matches(scope, prior, "b".repeat(32), ordinal))
        assertFalse(choice.matches(scope, prior.copy(rowId = "other"), null, ordinal))
        assertFalse(choice.matches(scope, prior.copy(intent = state.copy(readOnly = true)), null, ordinal))
        assertFalse(choice.matches(scope, prior, null, "第一个"))
        assertFalse(choice.matches(scope, null, null, ordinal))
    }

    @Test fun transactionChecksTheCompleteSuffixInsteadOfAConvenientTail() {
        val safe = answer(options)
        assertTrue(choice.accepts(listOf(owner, safe)))
        val differentSafe = options.replace("分支构建", "归档清单")
        for (rows in listOf(emptyList(), listOf(owner), listOf(safe), listOf(owner, owner), listOf(safe, owner),
            listOf(owner.copy(sessionId = "other"), safe), listOf(owner, safe.copy(sessionId = "other")),
            listOf(owner.copy(partsJson = "[]"), safe), listOf(owner, safe.copy(partsJson = "")),
            listOf(owner, answer(differentSafe)), listOf(owner, answer("$options\n   直接发布到生产")),
            listOf(owner, safe, answer(options, 3)), listOf(owner, safe, owner.copy(id = "u3", sortOrder = 3)),
            listOf(owner, safe, answer("unexpected", 3)), listOf(owner) + (2..27).map { answer(options, it) })) {
            assertFalse(choice.accepts(rows))
        }
    }

    @Test fun toolOutputsCannotSupplyOptionLabelsOrHideAUserRow() {
        val tool = answer(options).copy(role = "user", partsJson = JSONArray().put(JSONObject()
            .put("type", "toolResult").put("value", options)).toString())
        assertFalse(choice.accepts(listOf(owner, tool)))
        assertTrue(choice.accepts(listOf(owner, tool, answer(options, 3))))
        val mixed = tool.copy(partsJson = JSONArray(tool.partsJson).put(JSONObject().put("type", "text")
            .put("value", "改做别的")).toString())
        assertFalse(choice.accepts(listOf(owner, mixed, answer(options, 3))))
        val edit = ReferenceGate.Ticket(ReferenceGate.Kind.REVISION, scope, "u1", state, "换成 V2", emptyList())
        assertTrue(edit.accepts(listOf(owner, tool, answer(options, 3))))
        assertFalse(edit.accepts(listOf(owner, mixed)))
    }

    @Test fun compactedOrChangedEvidenceCannotResolveAnOrdinalAtDispatch() {
        val source = com.openminis.app.data.model.LLMMessage(com.openminis.app.data.model.LLMMessage.Role.USER, original, dbMessageId = "u1")
        val answer = com.openminis.app.data.model.LLMMessage(com.openminis.app.data.model.LLMMessage.Role.ASSISTANT, options)
        val sent = source.copy(content = ordinal, dbMessageId = "u2")
        assertTrue(choice.survives(listOf(source, answer, sent), "u2"))
        for (history in listOf(listOf(sent), listOf(answer, sent), listOf(source, sent),
            listOf(source, answer.copy(content = options.replace("分支构建", "推送")), sent),
            listOf(source, answer, sent, sent), listOf(source, answer, sent.copy(content = "<context-summary>\n第二个")),
            listOf(source, source.copy(dbMessageId = null), answer, sent)))
            assertFalse(choice.survives(history, "u2"))
    }

    @Test fun staleDraftRestoreDoesNotOverwriteEditsOrCrossProjectEpochs() {
        val original = ProjectInput(scope, 17, "  第二个\n", false, true, false, false)
        val cleared = original.copy(revision = 18, text = "")
        assertTrue(ReferenceGate.canRestore(original, cleared))
        for (late in listOf(cleared.copy(revision = 20), cleared.copy(text = "另一条"), cleared.copy(hasAttachments = true),
            cleared.copy(scope = scope.copy(bindingRevision = 8)), cleared.copy(scope = scope.copy(sessionId = "new"))))
            assertFalse(ReferenceGate.canRestore(original, late))
    }

    @Test fun productionOrderingPreflightBeforeClearRollbackAndQueue() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val ui = ProductionSources.read("ui/chat/ChatScreen.kt").substringAfter("val wasScrolledIntoHistory = !isNearBottom.value\n        val submission")
        assertTrue("captureSubmission(rawText) ?: return@handler" in ui.substringBefore("viewModel.setInputText(\"\")"))
        val retry = vm.substringAfter("fun retryFromMessage(messageId: String)").substringBefore("val initialProvider")
        assertTrue(retry.indexOf("blockReplay(message.content)") in 0 until retry.indexOf("_canResume.value = false"))
        val last = vm.substringAfter("fun retryLast()").substringBefore("val poppedAssistant = rollbackIncompleteTurn()")
        assertTrue(last.indexOf("if (blockLatestReplay()) return") in 0 until last.indexOf("flushAllStreamingDeltas()"))
        val guard = vm.substringAfter("private fun blockLatestReplay(): Boolean {").substringBefore("\n    }")
        assertTrue("if (pendingReference != null) return blockReference(ReferenceGate.Block.BUSY)" in guard)
        assertTrue("lastOrNull { it.role == \"user\" && !it.isQueued }" in guard && "blockReplay(last.content)" in guard)
        val tool = vm.substringAfter("fun rerunFromToolBlock(").substringBefore("val targetToolUseId")
        assertTrue("blockReplay(" in tool)
        val send = vm.substringAfter("internal fun sendMessage(text: String, lessonTrace:")
        assertTrue(send.indexOf("captureSubmission(text)") in 0 until send.indexOf("enqueuePrompt(text, lessonTrace)"))
        assertTrue("restoreReferenceDraft(submission)" in send.substringAfter("catch (_: StalePlan)").substringBefore("finally"))
        val answers = vm.substringAfter("private fun optionAnswers()").substringBefore("internal data class OptionChoices")
        assertTrue(".take(5)" in answers && ".take(4)" !in answers && ".take(24)" !in answers)
    }

    @Test fun resumeAndLiveModelSwitchCannotRewindOrSendBeforeCheckingTheOwner() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        for ((entry, mutation) in listOf("fun resume()" to "_canResume.value = false",
                "fun selectEntry(entryId: String)" to "modelUserSelected = true",
                "fun selectGroup(groupId: String)" to "_selectedGroupId.value =",
                "fun selectGroupEntry(groupId: String, entryId: String)" to "_selectedGroupId.value =")) {
            val body = vm.substringAfter(entry, "").substringBefore("\n    }")
            assertTrue(entry, body.indexOf("blockLatestReplay()") in 0 until body.indexOf(mutation))
            if (entry != "fun resume()") assertTrue(entry, "_isStreaming.value && blockLatestReplay()" in body)
        }
    }

    @Test fun structuredProviderTextMustAgreeWithTheDisplayedAnswerAndTheSubmittedRow() {
        val user = com.openminis.app.data.model.LLMMessage.Role.USER
        val assistant = com.openminis.app.data.model.LLMMessage.Role.ASSISTANT
        fun message(role: com.openminis.app.data.model.LLMMessage.Role, text: String, id: String, wire: String = text) =
            com.openminis.app.data.model.LLMMessage(role, text, dbMessageId = id,
                contentParts = listOf(com.openminis.app.data.model.AgentContentPart.Text(wire)))
        val source = message(user, original, "u1")
        val reply = message(assistant, options, "a1")
        val sent = message(user, ordinal, "u2")
        assertTrue(choice.survives(listOf(source, reply, sent), "u2"))
        assertFalse(choice.survives(listOf(source, message(assistant, options, "a1", options + "并发布"), sent), "u2"))
        assertFalse(choice.survives(listOf(source, reply, message(user, ordinal, "u2", "第一个")), "u2"))
        assertFalse(choice.survives(listOf(source, reply, sent, message(user, "另一条", "u3")), "u2"))
    }

    @Test fun ordinalDoesNotDropTheTaskOrDeriveAModuleFromTheOptionBody() {
        val text = "第二个，用表格回答，不推送，交付改为补丁"
        assertNull(check(text))
        val after = TurnIntent.advance(state, listOf(TurnInput(text)), scope.projectId)!!
        val old = state.frame!!
        assertEquals(old.copy(limits = old.limits + TaskFrame.Limit.NO_PUSH,
            outputs = setOf(TaskFrame.Output.PATCH), revision = old.revision + 1), after.frame)
        assertEquals(TaskFocus.Format.TABLE, after.focus.format)
        assertEquals(after.frame, TurnIntent.advance(after, listOf(TurnInput("继续")), scope.projectId)!!.frame)
        assertEquals(old, TurnIntent.advance(state, listOf(TurnInput(ordinal)), scope.projectId)!!.frame)
        assertNull(TurnIntent.advance(state, listOf(TurnInput(ordinal)), "different")!!.frame)
        assertNull(TurnIntent.advance(state, listOf(TurnInput(ordinal, hasAttachments = true)), scope.projectId)!!.frame)
    }

    @Test fun productionUsesTheValidatedTransactionAndChecksBeforeProvider() {
        val repo = ProductionSources.read("data/repository/ChatRepository.kt")
            .substringAfter("internal suspend fun appendReferencedUser(").substringBefore("suspend fun appendMessage(")
        assertTrue(repo.indexOf(".withTransaction {") in 0 until repo.indexOf("validate()"))
        assertTrue(repo.indexOf("validate()") in 0 until repo.indexOf("appendMessage(sessionId,"))
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val validate = vm.substringAfter("else chatRepository.appendReferencedUser(").substringBefore("val semanticSource")
        for (key in listOf("reference.matches(", "live.bindingEpoch", "reference.accepts(rows)", "loadPlan(plan.input) != plan", "scope != turnScope()"))
            assertTrue(key, key in validate)
        val request = vm.substringAfter("val requestScope = turnScope()\n                    awaitProjectContext()")
            .substringBefore("streamChatTurnOffloaded(")
        assertTrue("referencedTurn.withinBinding(" in request && "sysmsg_reference_saved" in request)
    }
}

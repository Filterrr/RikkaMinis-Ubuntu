package com.openminis.app.conversation

import com.openminis.app.conversation.ProjectResult.Notice.*
import com.openminis.app.conversation.ReplyChoice.*
import com.openminis.app.conversation.ReplyKey.*
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectBusinessPreferenceActionsTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = TurnScope("s", "p", 1)
    private var input = ProjectInput(scope, 0, "分析股票时优先读取昨天的复盘报告", false, true, true, true)
    private var project: String? = "项目"
    private val actions = ProjectActions({ folder.root }, { input }, { project })
    private fun read() = ProjectReplies.read(folder.root, "p")
    private suspend fun show() = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Preferences

    @Test fun businessPreferenceRequiresVisibleConfirmationThenAppliesAndCanBeWithdrawn() = runBlocking {
        val dialog = show()
        assertEquals(YESTERDAY_REVIEW, dialog.proposal!!.choice)
        assertEquals(ReplyProfile(), read())
        assertEquals(EXPIRED, actions.sendOnce(dialog))
        assertEquals(SAVED, actions.apply(dialog))
        assertEquals(EXPIRED, actions.apply(dialog))
        assertEquals(mapOf(STOCK_ANALYSIS to YESTERDAY_REVIEW), read().values)
        assertEquals(UNCHANGED, actions.prepare(input, false))
        assertTrue(ProjectReplies.read(folder.root, "second").values.isEmpty())
        val turn = CommittedTurn("r", StoredTurnIntent(false, projectId = "p"), scope)
        val rows = listOf(LLMMessage(LLMMessage.Role.USER, "分析股票600519", dbMessageId = "r"))
        val outgoing = turn.forRequest(rows, scope, read())
        assertTrue("yesterday’s review report" in outgoing.single().content)
        assertEquals("分析股票600519", rows.single().content)
        assertSame(rows, turn.forRequest(rows, scope.copy(projectId = "second"), read()))
        assertSame(rows, turn.forRequest(rows, scope, null))
        input = input.copy(text = "/prefs")
        val manage = show()
        assertEquals(read(), manage.profile)
        assertNull(manage.proposal)
        assertEquals(REMOVED, actions.apply(manage, STOCK_ANALYSIS))
        assertSame(rows, turn.forRequest(rows, scope, read()))
        assertTrue(folder.root.resolve("project-replies-p.v1").readText().startsWith("R1|"))
    }

    @Test fun replacementIsExplicitAndDoesNotEraseOtherSlots() = runBlocking {
        assertEquals(SAVED, actions.apply(show()))
        input = input.copy(text = "以后调研时先核对一手来源")
        assertEquals(SAVED, actions.apply(show()))
        input = input.copy(text = "以后分析股票时优先查看最近的复盘报告")
        val replacement = show()
        assertEquals(YESTERDAY_REVIEW, replacement.profile.values[STOCK_ANALYSIS])
        assertEquals(LATEST_REVIEW, replacement.proposal!!.choice)
        assertEquals(YESTERDAY_REVIEW, read().values[STOCK_ANALYSIS])
        actions.dismiss(replacement)
        assertEquals(EXPIRED, actions.apply(replacement))
        assertEquals(SAVED, actions.apply(show()))
        assertEquals(mapOf(STOCK_ANALYSIS to LATEST_REVIEW, RESEARCH to PRIMARY_SOURCES), read().values)
        input = input.copy(text = "/prefs")
        assertEquals(REMOVED, actions.apply(show(), STOCK_ANALYSIS))
        assertEquals(mapOf(RESEARCH to PRIMARY_SOURCES), read().values)
    }

    @Test fun memoryUnboundArchivedAndAttachmentInputsNeverCreatePreferences() = runBlocking {
        val original = input
        for (other in listOf(
            original.copy(memoryOn = false), original.copy(scope = scope.copy(projectId = null)),
        )) {
            input = other
            val result = actions.prepare(input, false)
            assertTrue(result == UNAVAILABLE || result == ProjectResult.Send())
            assertFalse(result is ProjectResult.Show)
            assertEquals(ReplyProfile(), read())
        }
        input = original
        project = null // ViewModel supplies null for archived/project-memory-off/missing project.
        assertEquals(UNAVAILABLE, actions.prepare(input, false))
        project = "项目"
        input = original.copy(hasAttachments = true)
        assertFalse(ProjectActions.intercept(input.text, true))
        assertEquals(ProjectResult.Send(), actions.prepare(input, false))
        assertEquals(ReplyProfile(), read())
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun staleScopeDraftMemoryOrProjectCannotConfirmOrUndo() = runBlocking {
        val original = input
        val pending = show()
        for (other in listOf(
            original.copy(revision = 1), original.copy(memoryOn = false), original.copy(hasAttachments = true),
            original.copy(scope = scope.copy(projectId = "other")), original.copy(draft = false),
            original.copy(scope = scope.copy(bindingRevision = 2)),
        )) {
            input = other
            assertEquals(EXPIRED, actions.apply(pending))
        }
        input = original
        project = null
        assertEquals(EXPIRED, actions.apply(pending))
        project = "项目"
        assertEquals(SAVED, actions.apply(pending))
        input = input.copy(text = "/prefs")
        val manage = show()
        project = null
        assertEquals(EXPIRED, actions.apply(manage, STOCK_ANALYSIS))
        assertEquals(YESTERDAY_REVIEW, read().values[STOCK_ANALYSIS])
    }

    @Test fun copiesDismissedAndOlderDialogsCannotAuthorizeEvenIdenticalInput() = runBlocking {
        val older = show()
        val current = show()
        assertEquals(EXPIRED, actions.apply(older))
        assertEquals(EXPIRED, actions.apply(current.copy()))
        actions.dismiss(current)
        assertEquals(EXPIRED, actions.apply(current))
        val fresh = show()
        assertEquals(SAVED, actions.apply(fresh))
        input = input.copy(text = "/prefs")
        val remove = show()
        assertEquals(EXPIRED, actions.apply(remove.copy(), STOCK_ANALYSIS))
        assertEquals(REMOVED, actions.apply(remove, STOCK_ANALYSIS))
        assertEquals(EXPIRED, actions.apply(remove, STOCK_ANALYSIS))
    }

    @Test fun concurrentStorageChangeInvalidatesApprovalAndRemoval() = runBlocking {
        val approval = show()
        assertTrue(ProjectReplies.update(folder.root, "p", read(), LANGUAGE, ENGLISH))
        assertEquals(EXPIRED, actions.apply(approval))
        assertEquals(SAVED, actions.apply(show()))
        input = input.copy(text = "/prefs")
        val remove = show()
        assertTrue(ProjectReplies.update(folder.root, "p", read(), STOCK_ANALYSIS, LATEST_REVIEW))
        assertEquals(EXPIRED, actions.apply(remove, STOCK_ANALYSIS))
        assertEquals(LATEST_REVIEW, read().values[STOCK_ANALYSIS])
        assertEquals(ENGLISH, read().values[LANGUAGE])
    }

    @Test fun currentOverrideQuotedCodeHypothesisAndAttachmentsDoNotApplyBusinessHints() {
        val turn = CommittedTurn("r", StoredTurnIntent(false, projectId = "p"), scope)
        val profile = ReplyProfile(mapOf(STOCK_ANALYSIS to YESTERDAY_REVIEW))
        for (text in listOf("分析股票，这次不用复盘", "只分析股票", "`分析股票`", "假设分析股票", "分析股票时优先读取昨天的复盘报告")) {
            val rows = listOf(LLMMessage(LLMMessage.Role.USER, text, dbMessageId = "r"))
            assertSame(text, rows, turn.forRequest(rows, scope, profile))
        }
        val basic = LLMMessage(LLMMessage.Role.USER, "分析股票", dbMessageId = "r")
        for (row in listOf(
            basic.copy(imageParts = listOf(LLMMessage.ImagePart(byteArrayOf(1), "image/png"))),
            basic.copy(audioParts = listOf(LLMMessage.AudioPart("wav", "AA=="))),
            basic.copy(contentParts = listOf(AgentContentPart.ImageData(byteArrayOf(1), "image/png"))),
            basic.copy(contentParts = listOf(AgentContentPart.ToolResult("t", "read", "分析股票"))),
        )) {
            val rows = listOf(row)
            assertSame(rows, turn.forRequest(rows, scope, profile))
        }
        val texts = listOf(basic.copy(contentParts = listOf(AgentContentPart.Text("分析股票"))))
        assertTrue("yesterday’s review report" in turn.forRequest(texts, scope, profile).single().content)
    }

    @Test fun arbitraryUserTaskAndThisImplementationRequestAreNotSaved() = runBlocking {
        for (text in listOf(
            "分析股票", "帮我实现业务偏好确认保存和撤销，原始例分析股票时优先读取昨天的复盘报告",
            "实现原方案 V14 尚缺的业务/更通用工作流程偏好确认、保存、应用与撤销。",
            "以后分析股票时先看昨天复盘并自动下单", "引用：分析股票时优先读取昨天的复盘报告",
        )) {
            input = input.copy(text = text)
            assertFalse(text, ProjectActions.intercept(text, false))
            assertEquals(ProjectResult.Send(), actions.prepare(input, false))
            assertEquals(ReplyProfile(), read())
        }
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }
}

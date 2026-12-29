package com.openminis.app.conversation

import com.openminis.app.conversation.ProjectResult.Notice.*
import com.openminis.app.data.model.LLMMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectActionsTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = TurnScope("s", "p", 1)
    private var input = ProjectInput(scope, 0, "改用列表回答", false, true, true, true)
    private var project: String? = "项目"
    private val actions = ProjectActions({ folder.root }, { input }, { project })
    private fun read() = ProjectReplies.read(folder.root, "p")
    private suspend fun show() = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Preferences

    @Test fun workflowNeedsMemoryAndLocalConfirmationAndCanBeRemoved() = runBlocking {
        input = input.copy(text = "以后查问题先看源码", memoryOn = false)
        assertEquals(UNAVAILABLE, actions.prepare(input, false))
        assertFalse(ProjectActions.intercept(input.text, true))
        input = input.copy(memoryOn = true)
        val dialog = show()
        assertEquals(ReplyProfile(), read())
        assertEquals(EXPIRED, actions.sendOnce(dialog))
        assertEquals(SAVED, actions.apply(dialog))
        assertTrue(ProjectReplies.read(folder.root, "other").values.isEmpty())
        val committed = CommittedTurn("r", StoredTurnIntent(false, projectId = "p"), scope)
        fun request(text: String) = listOf(LLMMessage(LLMMessage.Role.USER, text, dbMessageId = "r"))
        val override = request("查问题，这次只看日志")
        assertSame(override, committed.forRequest(override, scope, read()))
        val next = request("查问题")
        assertTrue("source code first" in committed.forRequest(next, scope, read()).single().content)
        input = input.copy(text = "/prefs")
        assertEquals(REMOVED, actions.apply(show(), ReplyKey.DIAGNOSIS))
        assertSame(next, committed.forRequest(next, scope, read()))
    }

    @Test fun proposalIsNotConsent() = runBlocking {
        val dialog = show()
        assertEquals(ReplyProfile(), read())
        assertEquals(ProjectResult.Send(), actions.sendOnce(dialog))
        assertEquals(ReplyProfile(), read())
    }
    @Test fun confirmationSavesOnce() = runBlocking {
        val dialog = show()
        assertEquals(ProjectResult.Send(true), actions.apply(dialog))
        assertEquals(EXPIRED, actions.apply(dialog))
        assertEquals(ReplyChoice.LIST, read().values[ReplyKey.FORMAT])
        assertEquals(ProjectResult.Send(), actions.prepare(input, false))
    }
    @Test fun futureIsLocalAndCannotSendOnce() = runBlocking {
        input = input.copy(text = "以后简洁一点")
        val dialog = show()
        assertEquals(EXPIRED, actions.sendOnce(dialog))
        assertEquals(SAVED, actions.apply(dialog))
        assertEquals(UNCHANGED, actions.prepare(input, false))
    }
    @Test fun undoUsesVisibleSnapshot() = runBlocking {
        actions.apply(show())
        input = input.copy(text = "／PREFS")
        val manage = show()
        assertNull(manage.proposal)
        assertEquals(EXPIRED, actions.apply(manage, ReplyKey.LENGTH))
        assertEquals(REMOVED, actions.apply(manage, ReplyKey.FORMAT))
        assertTrue(read().values.isEmpty())
    }
    @Test fun menuOverTextIsLocal() = runBlocking {
        val manage = (actions.prepare(input, true) as ProjectResult.Show).dialog as ProjectDialog.Preferences
        assertNull(manage.proposal)
        assertEquals(EXPIRED, actions.sendOnce(manage))
        assertEquals(EXPIRED, actions.apply(manage))
    }
    @Test fun staleInputAndBindingEpoch() = runBlocking {
        val original = input
        val dialog = show()
        for (other in listOf(input.copy(revision = 2), input.copy(scope = scope.copy(bindingRevision = 3)),
            input.copy(memoryOn = false), input.copy(hasAttachments = true), input.copy(scope = scope.copy(sessionId = "second")))) {
            input = other
            assertEquals(EXPIRED, actions.apply(dialog))
            assertEquals(EXPIRED, actions.sendOnce(dialog))
        }
        input = original
        project = null
        assertEquals(EXPIRED, actions.apply(dialog))
        assertTrue(read().values.isEmpty())
    }
    @Test fun memoryOffNeverSavesOrSendsSlash() = runBlocking {
        input = input.copy(memoryOn = false)
        assertEquals(ProjectResult.Send(), actions.prepare(input, false))
        input = input.copy(text = "/prefs")
        assertEquals(UNAVAILABLE, actions.prepare(input, false))
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }
    @Test fun oneOffAndMediaAreNotLearning() {
        assertFalse(ProjectActions.intercept("这次用英文回答", false))
        assertFalse(ProjectActions.intercept("改用表格回答", true))
        assertTrue(ProjectActions.intercept("/prefs", true))
    }
    @Test fun defaultsOnlyAffectMatchingUserCopy() {
        val committed = CommittedTurn("r", StoredTurnIntent(false, projectId = "p"), scope)
        val profile = ReplyProfile(mapOf(ReplyKey.FORMAT to ReplyChoice.TABLE, ReplyKey.LANGUAGE to ReplyChoice.CHINESE))
        val history = listOf(LLMMessage(LLMMessage.Role.USER, "这次用英文回答", dbMessageId = "r"))
        val outgoing = committed.forRequest(history, scope, profile).single().content
        assertTrue("Use a table" in outgoing)
        assertFalse("Reply in Chinese" in outgoing)
        assertEquals("这次用英文回答", history.single().content)
        assertSame(history, committed.forRequest(history, scope.copy(bindingRevision = 2), profile))
        assertSame(history, committed.forRequest(history, scope.copy(projectId = "b"), profile))
        assertSame(history, committed.copy(rowId = "other").forRequest(history, scope, profile))
        assertSame(history, committed.forRequest(history, scope, null))
    }
    @Test fun taskFormatBeatsDefault() {
        val focus = TaskFocus(format = TaskFocus.Format.LIST)
        val committed = CommittedTurn("r", StoredTurnIntent(true, focus, "p"), scope)
        val profile = ReplyProfile(mapOf(ReplyKey.FORMAT to ReplyChoice.TABLE))
        val history = listOf(LLMMessage(LLMMessage.Role.USER, "继续", dbMessageId = "r"))
        val content = committed.forRequest(history, scope, profile).single().content
        assertFalse("table" in content)
        assertTrue("list" in content)
    }
}

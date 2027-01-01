package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import com.openminis.app.conversation.ProjectResult.Notice.EXPIRED
import com.openminis.app.conversation.ResumeOrder.*
import com.openminis.app.data.db.ResumeRow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProjectResumeTest {
    private val scope = TurnScope("current", "p", 3)
    private var input = ProjectInput(scope, 5, "接着上次会话，开干", false, true, true, true)
    private val recent = ResumeRow("new", "p", "最近", 3, "t3")
    private val interrupted = ResumeRow("old", "p", "中断", 2, "t2")
    private var rows = listOf(recent, interrupted)
    private var busy = setOf<String>()
    private var project: String? = "项目"
    private var calls = 0
    private fun pick(order: ResumeOrder, s: TurnScope = scope) =
        ProjectResume.select(s, order, rows, { it in busy }, { it == "old" })
    private val actions = ProjectActions({ error("no file IO") }, { input }, { project }) { snap, order ->
        calls++
        pick(order, snap.scope)
    }
    private suspend fun show() = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Resume

    @Test fun exactPhrasesDistinguishLastFromUnfinished() {
        for (text in listOf("接着上次会话，开干", "接着上次会话开干", "接上上一轮的对话, 开干！", "继续上轮对话")) {
            assertEquals(text, RECENT, ProjectResume.parse(text))
            assertTrue(ProjectActions.intercept(text, false))
        }
        for (text in listOf("继续开干", "开干", "继续", "接着干", "Resume")) {
            assertEquals(text, INTERRUPTED_FIRST, ProjectResume.parse(text))
        }
    }
    @Test fun noSearchForNewInstructionsQuestionsOrQuotes() {
        for (text in listOf("接着上次会话，先别改", "继续？", "继续写那个文件", "不要继续", "“继续开干”", "继续\n开干", "继续" + " ".repeat(100000))) {
            assertNull(text.take(50), ProjectResume.parse(text))
        }
    }
    @Test fun noBusyCrossProjectUnsafeOrCurrentTarget() {
        rows = listOf(recent.copy(id = "current"), recent.copy(projectId = "else"), recent.copy(id = "__new__bad"),
            recent.copy(id = "bad/path"), recent.copy(id = "x?x"), recent.copy(tailId = ""), interrupted)
        busy = setOf("old")
        assertNull(pick(RECENT))
        assertNull(pick(INTERRUPTED_FIRST, scope.copy(projectId = null)))
    }
    @Test fun pausedPreferredUnlessLastRequested() {
        assertEquals("new", pick(RECENT)?.id)
        assertEquals("old", pick(INTERRUPTED_FIRST)?.id)
        busy = setOf("old")
        assertEquals("new", pick(INTERRUPTED_FIRST)?.id)
        busy = setOf("new")
        assertEquals("old", pick(RECENT)?.id)
    }
    @Test fun titleIsSanitizedBeforePreview() {
        rows = listOf(recent.copy(title = "\u202E对话\u0000"))
        assertEquals("对话", pick(RECENT)?.title)
    }
    @Test fun exactUserMessageOnlyOpensAfterSecondLookup() = runBlocking {
        val before = input
        val dialog = show()
        assertEquals(1, calls)
        assertEquals("new", dialog.target?.id)
        assertEquals(ProjectResult.Open("new"), actions.resume(dialog, here = false))
        assertEquals(2, calls)
        assertEquals(before, input)
    }
    @Test fun newTaskMediaOrUnboundNeverReadsHistory() = runBlocking {
        val original = input
        for (other in listOf(input.copy(empty = false), input.copy(hasAttachments = true), input.copy(memoryOn = false),
            input.copy(scope = scope.copy(projectId = null)), input.copy(text = "继续改一下引导页"))) {
            input = other
            assertEquals(ProjectResult.Send(), actions.prepare(input, false))
        }
        input = original
        project = null
        assertEquals(ProjectResult.Notice.UNAVAILABLE, actions.prepare(input, false))
        assertEquals(0, calls)
    }
    @Test fun missingTargetNeedsExplicitSendHere() = runBlocking {
        rows = emptyList()
        val dialog = show()
        assertNull(dialog.target)
        assertEquals(EXPIRED, actions.resume(dialog, here = false))
        assertEquals(ProjectResult.Send(), actions.resume(dialog, here = true))
        assertEquals(1, calls)
    }
    @Test fun targetMustRemainIdenticalAndAvailable() = runBlocking {
        val dialog = show()
        for (replacement in listOf(recent.copy(updatedAt = 4), recent.copy(tailId = "edit"),
            recent.copy(title = "changed"), recent.copy(projectId = "other"), interrupted)) {
            rows = listOf(replacement)
            assertEquals(EXPIRED, actions.resume(dialog, here = false))
        }
        rows = listOf(recent, interrupted)
        busy = setOf("new")
        assertEquals(EXPIRED, actions.resume(dialog, here = false))
        rows = emptyList()
        assertEquals(EXPIRED, actions.resume(dialog, here = false))
    }
    @Test fun staleScopeMemoryOrComposerRejectBothActions() = runBlocking {
        val start = input
        val dialog = show()
        for (other in listOf(input.copy(empty = false), input.copy(revision = 6), input.copy(memoryOn = false),
            input.copy(scope = scope.copy(bindingRevision = 5)), input.copy(hasAttachments = true))) {
            input = other
            assertEquals(EXPIRED, actions.resume(dialog, here = false))
            assertEquals(EXPIRED, actions.resume(dialog, here = true))
        }
        input = start
        project = null
        assertEquals(EXPIRED, actions.resume(dialog, here = false))
        assertEquals(1, calls)
    }
    @Test fun changedWhileLookingUpNeverShowsOldProject() = runBlocking {
        val raced = ProjectActions({ error("no file") }, { input }, { project }) { _, _ ->
            input = input.copy(revision = 9)
            pick(RECENT)
        }
        assertEquals(EXPIRED, raced.prepare(input, false))
    }
    @Test fun productionRoutesAllManualSendsAndKeepsOpenSeparate() {
        val screen = ProductionSources.read("ui/chat/ChatScreen.kt").substringAfter("private fun ChatInputArea(")
        assertTrue(screen.contains("rememberProjectSubmit(viewModel, sendNow, onMoveToSession)"))
        assertEquals(1, screen.split("viewModel.sendMessage(").size - 1)
        assertTrue(screen.contains("val performSendOrEnqueue: () -> Unit"))
        assertTrue(screen.contains("submit(viewModel.inputText.value, null)"))
        assertEquals(3, screen.split("performSendOrEnqueue()").size - 1)
        assertFalse("manual gestures may not carry a captured draft", "performSendOrEnqueue(inputText)" in screen)
        val source = ProductionSources.read("ui/chat/ProjectActionDialogs.kt")
        val open = source.substringAfter("is ProjectResult.Open ->").substringBefore("is ProjectResult.Send ->")
        assertTrue(open.contains("openNow(result.sessionId)"))
        for (s in listOf("sendNow(", "sendMessage(", "stashPendingTransfer(", "resumeStream(")) assertFalse(s in open)
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        assertTrue("resumeRows(id, scope.sessionId, input.draft)" in vm)
        assertTrue("SessionActivityTracker.activeSessions.value" in vm)
        assertTrue("ChatViewModelStore.hasActiveWorkProvider(sid)" in vm)
        assertTrue("SessionBadgeStore.SessionBadgeState.PAUSED" in vm)
    }
}

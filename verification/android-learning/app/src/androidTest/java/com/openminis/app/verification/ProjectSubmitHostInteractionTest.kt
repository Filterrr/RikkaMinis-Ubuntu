package com.openminis.app.verification

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.R
import com.openminis.app.conversation.*
import com.openminis.app.ui.chat.ProjectOptionChoices
import com.openminis.app.ui.chat.ProjectSubmitPort
import com.openminis.app.ui.chat.rememberProjectSubmit
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Shared production rememberProjectSubmit/runAction + real ProjectActions/Room.
 * Not a full ChatViewModel, ChatScreen, provider, or whole-app test. The narrow
 * owner supplies real StateFlows and a real Compose editor; only send/open are captured.
 */
@RunWith(AndroidJUnit4::class)
class ProjectSubmitHostInteractionTest {
    @get:Rule val rule = createAndroidComposeRule<LearningHostActivity>()
    private lateinit var fixture: LearningFixture
    private lateinit var port: HostPort
    private val sends = CopyOnWriteArrayList<Pair<String, LessonTrace?>>()
    private val opens = CopyOnWriteArrayList<String>()
    private var mounted by mutableStateOf(true)
    private lateinit var displayContext: android.content.Context

    @Before fun prepare() {
        fixture = LearningFixture(InstrumentationRegistry.getInstrumentation().targetContext)
        fixture.seedFiles()
        port = HostPort(fixture)
    }
    @After fun cleanup() {
        // Dispose first, then close Room; no pending coroutine may race directory removal.
        rule.runOnIdle { mounted = false }
        rule.waitForIdle()
        fixture.delete()
    }

    private fun mount() {
        val config = Configuration(rule.activity.resources.configuration)
        config.setLocale(Locale.ENGLISH)
        displayContext = rule.activity.createConfigurationContext(config)
        rule.setContent {
            CompositionLocalProvider(LocalContext provides displayContext,
                LocalConfiguration provides displayContext.resources.configuration,
                LocalResources provides displayContext.resources) {
                MaterialTheme {
                    if (mounted) {
                        val text by port.inputText.collectAsState()
                        val submit = rememberProjectSubmit(port,
                            send = { raw, trace, _, _, _ ->
                                assertSame("dispatch after suspension must run on Android Main",
                                    android.os.Looper.getMainLooper(), android.os.Looper.myLooper())
                                sends += raw to trace
                            },
                            open = {
                                assertSame("navigation must run on Android Main",
                                    android.os.Looper.getMainLooper(), android.os.Looper.myLooper())
                                opens += it
                            })
                        Column {
                            BasicTextField(text, { port.setInputText(it) }, Modifier.testTag("composer"))
                            Button(onClick = { submit(port.inputText.value, null) }, modifier = Modifier.testTag("submit")) { Text("Submit") }
                            Button(onClick = { submit(port.inputText.value, "prefs") }, modifier = Modifier.testTag("prefs")) { Text("Preferences") }
                            Button(onClick = port::switchProject, modifier = Modifier.testTag("project")) { Text("Project B") }
                            Button(onClick = port::disableMemory, modifier = Modifier.testTag("memory")) { Text("Memory off") }
                            Button(onClick = port::attach, modifier = Modifier.testTag("attachment")) { Text("Attach") }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }
    private fun text(raw: String) = rule.onNodeWithTag("composer").performTextReplacement(raw)
    private fun submit(raw: String) { text(raw); rule.onNodeWithTag("submit").performClick() }
    private fun label(id: Int) = displayContext.getString(id)
    private fun click(id: Int) = rule.onNodeWithText(label(id)).performClick()
    // Only content-area controls have a scroll ancestor. Footer buttons do not.
    private fun scrollClick(id: Int) = rule.onNodeWithText(label(id)).performScrollTo().performClick()
    private fun awaitDialog() {
        rule.waitUntil(15_000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
    }
    private fun noDialog() { rule.waitForIdle(); rule.onNode(isDialog()).assertDoesNotExist() }
    private fun emptyBoth() {
        assertTrue(fixture.read("A").history.isEmpty())
        assertTrue(fixture.read("B").history.isEmpty())
        assertTrue(fixture.replies("A").values.isEmpty())
        assertTrue(fixture.replies("B").values.isEmpty())
        assertTrue(sends.isEmpty()); assertTrue(opens.isEmpty())
    }
    private fun select() {
        rule.onNodeWithText("recordId=${fixture.record().record.id}", substring = true).performScrollTo().performClick()
    }
    private fun captureClick(id: Int): () -> Boolean = checkNotNull(
        rule.onNodeWithText(label(id)).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
    private fun captureSubmit(): () -> Boolean = checkNotNull(
        rule.onNodeWithTag("submit").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
    private fun gate(): Gate = Gate().also { gate -> fixture.beforeActiveProject = { gate.pass() } }
    private fun awaitEntered(gate: Gate) { rule.waitUntil(15_000) { gate.entered.isCompleted } }
    private fun awaitCancelled(gate: Gate) { rule.waitUntil(15_000) { gate.cancelled.isCompleted } }
    private fun pause() { rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED) }
    private fun resume() { rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED); rule.waitForIdle() }

    @Test fun productionEntryOpensLessonDialogAndCancelNeverWrites() {
        mount(); submit("/learn alias 设计思路 = 原始方案"); awaitDialog()
        rule.onNodeWithText("recordId=${fixture.record().record.id}", substring = true).assertExists()
        select(); click(R.string.reply_cancel); noDialog(); emptyBoth()
    }

    @Test fun naturalCorrectionSendOnceDoesNotLearn() {
        val raw = "我说的设计思路是指原始方案"
        mount(); submit(raw); awaitDialog(); scrollClick(R.string.reply_once)
        rule.waitUntil(15_000) { sends.size == 1 }; noDialog()
        assertEquals(raw to null, sends.single())
        fixture.reopen(); assertTrue(fixture.read().history.isEmpty()); assertTrue(fixture.read("B").history.isEmpty())
    }

    @Test fun confirmSavesSelectedRecordAndDispatchesExactlyOneTrace() {
        val raw = "我说的设计思路是指原始方案"
        mount(); submit(raw); awaitDialog(); select()
        val confirm = captureClick(R.string.link_and_send)
        rule.runOnIdle { confirm(); confirm() }
        rule.waitUntil(15_000) { sends.size == 1 }; noDialog()
        fixture.reopen()
        val approval = fixture.read().approvals.single()!!
        assertEquals(raw, sends.single().first)
        assertEquals(approval.trace, sends.single().second)
        assertNotNull(approval.trace)
        assertEquals(fixture.record().record.id, approval.binding!!.recordId)
        assertTrue(fixture.read("B").history.isEmpty())
        rule.runOnIdle { confirm() }; assertEquals(1, sends.size)
    }

    @Test fun composerEditAutomaticallyClosesPendingApproval() {
        mount(); submit("/learn alias 设计思路 = 原始方案"); awaitDialog(); select()
        val stale = captureClick(R.string.learn_bind_only)
        text("replacement draft"); noDialog()
        rule.runOnIdle { stale() }
        assertEquals("replacement draft", port.inputText.value); emptyBoth()
    }

    @Test fun composerAbaInOneUiTurnAutomaticallyClosesPendingApproval() {
        val raw = "/learn alias 设计思路 = 原始方案"
        mount(); submit(raw); awaitDialog(); select()
        val stale = captureClick(R.string.learn_bind_only)
        val edit = checkNotNull(rule.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsActions.SetText].action)
        val before = port.projectInput().revision
        // Two genuine editor onValueChange events before flow collectors can run.
        rule.runOnIdle { edit(AnnotatedString("temporary")); edit(AnnotatedString(raw)) }
        noDialog(); assertEquals(raw, port.inputText.value)
        assertEquals(before + 2, port.projectInput().revision)
        rule.runOnIdle { stale() }; emptyBoth()
    }

    @Test fun projectSwitchAutomaticallyClosesAndStaleCallbackCannotWriteEitherProject() {
        mount(); submit("/learn alias 设计思路 = 原始方案"); awaitDialog(); select()
        val stale = captureClick(R.string.learn_bind_only)
        rule.onNodeWithTag("project").performClick(); noDialog()
        rule.runOnIdle { stale() }; assertEquals("B", port.projectInput().scope.projectId); emptyBoth()
    }

    @Test fun memoryOffAutomaticallyClosesPendingApproval() {
        mount(); submit("/learn alias 设计思路 = 原始方案"); awaitDialog(); select()
        val stale = captureClick(R.string.learn_bind_only)
        rule.onNodeWithTag("memory").performClick(); noDialog()
        rule.runOnIdle { stale() }; assertFalse(port.memoryEnabled.value); emptyBoth()
    }

    @Test fun attachmentChangeAutomaticallyClosesPendingApproval() {
        mount(); submit("/learn alias 设计思路 = 原始方案"); awaitDialog(); select()
        val stale = captureClick(R.string.learn_bind_only)
        rule.onNodeWithTag("attachment").performClick(); noDialog()
        rule.runOnIdle { stale() }; assertTrue(port.projectInput().hasAttachments); emptyBoth()
    }

    @Test fun attachmentAbaInOneUiTurnInvalidatesOldApproval() {
        mount(); submit("/learn alias 设计思路 = 原始方案"); awaitDialog(); select()
        val stale = captureClick(R.string.learn_bind_only)
        val before = port.projectInput().revision
        rule.runOnIdle { port.attach(); port.removeAttachment(); stale() }
        noDialog(); assertFalse(port.projectInput().hasAttachments)
        assertEquals(before + 2, port.projectInput().revision); emptyBoth()
    }

    @Test fun memoryAbaInOneUiTurnInvalidatesOldApproval() {
        mount(); submit("/learn alias 设计思路 = 原始方案"); awaitDialog(); select()
        val stale = captureClick(R.string.learn_bind_only)
        val before = port.projectInput().revision
        rule.runOnIdle { port.disableMemory(); port.enableMemory(); stale() }
        noDialog(); assertTrue(port.memoryEnabled.value)
        assertEquals(before + 2, port.projectInput().revision); emptyBoth()
    }

    @Test fun busyRepeatedEntryStartsOnlyOneProductionPreparation() {
        val gate = gate()
        mount(); text("我说的设计思路是指原始方案")
        val entry = captureSubmit()
        rule.runOnIdle { entry(); entry(); entry() }; awaitEntered(gate)
        assertEquals(1, gate.calls.get())
        rule.runOnIdle { gate.release.complete(Unit) }; awaitDialog()
        rule.runOnIdle { entry() }; rule.onNode(isDialog()).assertExists()
        scrollClick(R.string.reply_once); rule.waitUntil(15_000) { sends.size == 1 }
        noDialog(); assertEquals(1, sends.size)
        assertTrue(fixture.read().history.isEmpty())
    }

    @Test fun pauseBeforeEntryRejectsGestureAndResumeDoesNotReplay() {
        mount(); text("我说的设计思路是指原始方案"); val entry = captureSubmit()
        pause(); InstrumentationRegistry.getInstrumentation().runOnMainSync { entry() }
        resume(); noDialog(); emptyBoth()
    }

    @Test fun pauseDuringSessionLoadCancelsAndNeverStartsPreparationAfterResume() {
        val gate = gate(); port.sessionLoaded.value = false
        mount(); submit("我说的设计思路是指原始方案")
        pause(); port.sessionLoaded.value = true; resume()
        assertEquals(0, gate.calls.get()); noDialog(); emptyBoth()
        // Cancellation must release busy, even when it precedes preparation.
        submit("我说的设计思路是指原始方案"); awaitEntered(gate)
        rule.runOnIdle { gate.release.complete(Unit) }; awaitDialog()
        click(R.string.reply_cancel); noDialog(); emptyBoth()
    }

    @Test fun pauseDuringPreparationCancelsWithoutDispatchOrReplay() {
        val gate = gate()
        mount(); submit("我说的设计思路是指原始方案"); awaitEntered(gate)
        pause(); awaitCancelled(gate); gate.release.complete(Unit); resume()
        noDialog(); emptyBoth()
    }

    @Test fun pauseDuringConfirmationCancelsBeforePersistenceAndNeverReplays() {
        mount(); submit("我说的设计思路是指原始方案"); awaitDialog(); select()
        val gate = gate(); val confirm = captureClick(R.string.link_and_send)
        rule.runOnIdle { confirm() }; awaitEntered(gate)
        pause(); awaitCancelled(gate); gate.release.complete(Unit); resume()
        rule.runOnIdle { confirm() }; noDialog(); emptyBoth()
    }

    @Test fun leavingCompositionCancelsSuspendedPreparation() {
        val gate = gate()
        mount(); submit("我说的设计思路是指原始方案"); awaitEntered(gate)
        rule.runOnIdle { mounted = false }; awaitCancelled(gate)
        gate.release.complete(Unit); noDialog(); emptyBoth()
        rule.runOnIdle { mounted = true }; noDialog(); emptyBoth()
    }

    @Test fun preferencesUseProductionEntryOnceSaveAndCancelPaths() {
        mount(); submit("改用表格回答"); awaitDialog(); scrollClick(R.string.reply_once)
        rule.waitUntil(15_000) { sends.size == 1 }
        assertTrue(fixture.replies().values.isEmpty())
        submit("改用表格回答"); awaitDialog(); click(R.string.reply_save_send)
        rule.waitUntil(15_000) { sends.size == 2 }; noDialog()
        fixture.reopen(); assertEquals(ReplyChoice.TABLE, fixture.replies().values[ReplyKey.FORMAT])
        submit("以后用英文回答"); awaitDialog(); click(R.string.reply_cancel); noDialog()
        assertNull(fixture.replies().values[ReplyKey.LANGUAGE])
        // Menu entry goes through the same host, not a directly constructed dialog.
        text("/prefs"); rule.onNodeWithTag("prefs").performClick(); awaitDialog()
        rule.onNodeWithText(label(R.string.reply_table)).assertExists()
        click(R.string.reply_close); noDialog()
    }

    @Test fun resumeDialogOpensOnlyCapturedTargetAndNeverSends() {
        fixture.resumeTarget = ResumeTarget("older-session", "Earlier project work", 1000L, "tail-1", true)
        port.empty = true
        fixture.input = fixture.input.copy(empty = true)
        mount(); submit("继续"); awaitDialog()
        val open = captureClick(R.string.reply_resume_open)
        rule.runOnIdle { open(); open() }
        rule.waitUntil(15_000) { opens.size == 1 }; noDialog()
        assertEquals(listOf("older-session"), opens.toList()); assertTrue(sends.isEmpty())
        assertEquals("", port.inputText.value)
        assertTrue(fixture.read().history.isEmpty()); assertTrue(fixture.replies().values.isEmpty())
    }

    private class Gate {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        suspend fun pass() {
            calls.incrementAndGet(); entered.complete(Unit)
            try { release.await() }
            catch (e: CancellationException) { cancelled.complete(Unit); throw e }
        }
    }

    /** UI-owned state holder, not a fake ChatViewModel. Every edit goes through BasicTextField.
     * Match production's separate revision flow so equal final text cannot hide ABA. */
    private class HostPort(private val fixture: LearningFixture) : ProjectSubmitPort {
        override val projectChoiceRevision = MutableStateFlow(1L)
        override val projectComposerRevision = MutableStateFlow(fixture.input.revision)
        override val inputText = MutableStateFlow("")
        override val memoryEnabled = MutableStateFlow(true)
        override val attachments = MutableStateFlow<List<String>>(emptyList())
        override val sessionLoaded = MutableStateFlow(true)
        override val projectTrial = ProjectTrial { android.os.SystemClock.elapsedRealtime() }
        var empty = false
        override fun projectInput(): ProjectInput = fixture.input.copy(text = inputText.value,
            hasAttachments = attachments.value.isNotEmpty(), memoryOn = memoryEnabled.value, empty = empty)
        private fun sync() { fixture.input = projectInput() }
        override fun setInputText(value: String, caretOverride: Int?) {
            fixture.input = fixture.input.copy(text = value, revision = fixture.input.revision + 1)
            projectComposerRevision.value = fixture.input.revision
            inputText.value = value
        }
        fun switchProject() {
            fixture.input = fixture.input.copy(scope = TurnScope("session-B", "B", fixture.input.scope.bindingRevision + 1))
            projectChoiceRevision.value++; sync()
        }
        private fun revise() {
            fixture.input = fixture.input.copy(revision = fixture.input.revision + 1)
            projectComposerRevision.value = fixture.input.revision
        }
        fun disableMemory() { revise(); memoryEnabled.value = false; sync() }
        fun enableMemory() { revise(); memoryEnabled.value = true; sync() }
        fun attach() { revise(); attachments.value = listOf("synthetic-attachment"); sync() }
        fun removeAttachment() { revise(); attachments.value = emptyList(); sync() }
        override fun newProjectActions() = fixture.actions
        override suspend fun resolvePlan(input: ProjectInput): TaskPlan.Decision? = null
        override fun optionChoices(text: String): ProjectOptionChoices? = null
        override fun localTrial(raw: String, at: Long, ticket: ProjectTrial.Ticket?) = Unit
    }
}

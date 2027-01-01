package com.openminis.app.verification.fullchat

import android.graphics.Bitmap
import android.os.Process
import android.os.Looper
import kotlinx.coroutines.test.StandardTestDispatcher
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.Lifecycle
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import java.util.UUID
import org.junit.rules.TestName
import com.openminis.app.R
import com.openminis.app.conversation.*
import com.openminis.app.data.db.*
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.ui.chat.ChatViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Full CHAT path, not whole-app startup / native / Android system-service acceptance. */
@OptIn(ExperimentalTestApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class FullChatOfflineTest {
    // Queue Default/IO round trips onto the clock drained by Compose on Main.
    // Inline resumption races real layout; never disable those thread checks.
    @get:Rule val rule = createAndroidComposeRule<FullChatVerificationActivity>(
        effectContext = StandardTestDispatcher(),
    )
    @get:Rule val testName = TestName()
    private val activity get() = rule.activity
    private lateinit var vm: ChatViewModel

    @Before fun loaded() {
        rule.runOnIdle { vm = activity.owner }
        rule.waitUntil(20_000) { activity.effectResumeThreadId != 0L && vm.sessionLoaded.value && vm.messages.value.size == 2 && vm.currentProjectId() == activity.projectId }
        assertTrue(activity.effectWorkerThreadId > 0L)
        assertEquals(Looper.getMainLooper().thread.id, activity.effectResumeThreadId)
        assertNotEquals(activity.effectResumeThreadId, activity.effectWorkerThreadId)
        rule.onNodeWithTag("chat-composer").assertExists()
        assertTrue(activity.providers.config.value.instances.isEmpty())
    }

    @After fun dispose() {
        try {
            rule.waitForIdle()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val args = InstrumentationRegistry.getArguments()
            val runId = checkNotNull(args.getString("verificationRunId"))
            val nonce = checkNotNull(args.getString("verificationNonce"))
            check(UUID.fromString(runId).toString() == runId && UUID.fromString(nonce).toString() == nonce)
            val folder = File(activity.getExternalFilesDir(null), "fullchat-evidence").apply { mkdirs() }
            val name = testName.methodName
            val png = File(folder, "$name.png")
            check(!png.exists())
            png.outputStream().use { output ->
                check(checkNotNull(instrumentation.uiAutomation.takeScreenshot()).compress(Bitmap.CompressFormat.PNG, 100, output))
            }
            val record = JSONObject().put("runId", runId).put("nonce", nonce)
                .put("test", name).put("pid", Process.myPid()).put("fixtureId", activity.fixtureId)
                .put("projectId", activity.projectId).put("sessionId", activity.sessionId)
                .put("ownerText", vm.inputText.value).put("revision", vm.projectInput().revision)
                .put("effectWorkerThreadId", activity.effectWorkerThreadId)
                .put("effectResumeThreadId", activity.effectResumeThreadId)
                .put("mainThreadId", Looper.getMainLooper().thread.id)
            val witness = File(folder, "$name.json")
            check(!witness.exists())
            witness.writeText(record.toString(2))
        } finally {
            rule.runOnIdle { activity.mounted.value = false }
            rule.waitForIdle()
            rule.runOnIdle { activity.releaseOwner() }
        }
    }

    private fun editor() = rule.onNodeWithTag("chat-composer")
    private fun mark(stage: String) {
        android.util.Log.i("FullChatVerification", "${testName.methodName}: $stage")
    }
    private fun <T : Function<Boolean>> uiAction(
        node: SemanticsNodeInteraction,
        key: androidx.compose.ui.semantics.SemanticsPropertyKey<androidx.compose.ui.semantics.AccessibilityAction<T>>,
        block: (T) -> Unit,
    ) {
        mark("fetch ${key.name}")
        val semantics = node.fetchSemanticsNode()
        mark("idle ${key.name}")
        rule.runOnIdle {
            // Even performSemanticsAction's requireSemantics reads live config on
            // the test thread in Compose 1.9.1. Keep ALL config reads on Main.
            mark("invoke ${key.name}")
            block(checkNotNull(semantics.config[key].action))
            mark("invoked ${key.name}")
        }
        mark("returned ${key.name}")
    }
    private fun editInOneUiTurn(block: ((AnnotatedString) -> Boolean) -> Unit) =
        uiAction(editor(), SemanticsActions.SetText, block)
    private fun text(value: String) { editor().performTextReplacement(value); rule.waitForIdle() }
    private fun send(value: String) {
        text(value)
        rule.onNodeWithTag("chat-send").performClick()
    }
    private fun dialog() {
        rule.waitUntil(15_000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun noDialog() { rule.onNode(isDialog()).assertDoesNotExist() }
    private fun click(id: Int) = rule.onNodeWithText(activity.getString(id)).performClick()
    private fun <T> io(block: suspend () -> T): T = runBlocking(Dispatchers.IO) { block() }
    private fun afterDebounce() {
        // Wall time as well as Compose virtual time: owner uses coroutine delay(150).
        val deadline = SystemClock.uptimeMillis() + 350
        rule.waitUntil(2_000) { SystemClock.uptimeMillis() >= deadline }
        rule.waitForIdle()
    }
    private inline fun <D : androidx.room.RoomDatabase, T> D.withClose(block: (D) -> T): T =
        try { block(this) } finally { close() }
    private fun lessonBook(): LessonBook = io {
        ProjectLessonDatabase.open(activity, File(activity.noBackupFilesDir, "project-lessons.db")).withClose { db ->
            ProjectLessons.read(activity.noBackupFilesDir, activity.projectId, RoomLessonStorage(db))
        }
    }
    private fun replyProfile(): ReplyProfile = io {
        ProjectReplyDatabase.open(activity, File(activity.noBackupFilesDir, "project-replies.db")).withClose { db ->
            ProjectReplies.read(activity.noBackupFilesDir, activity.projectId, RoomReplyStorage(db))
        }
    }
    private fun assertNoWrites() {
        assertTrue(lessonBook().history.isEmpty())
        assertTrue(replyProfile().values.isEmpty())
        assertEquals(2, io { activity.database.chatDao().loadMessages(activity.sessionId).size })
    }
    private fun selectRecord(): String {
        val recordId = io {
            ProjectMemorySpace.access(activity.noBackupFilesDir, activity.projectId) {
                MemoryRepository(it).listMemoryRecords().single().record.id
            }
        }
        rule.onNodeWithText("recordId=$recordId", substring = true).performScrollTo().performClick()
        return recordId
    }

    @Test fun actualEditableUpdatesRealOwnerAndRevision() {
        val revision = vm.projectInput().revision
        text("ordinary synthetic draft")
        assertEquals("ordinary synthetic draft", vm.inputText.value)
        assertEquals("ordinary synthetic draft", vm.projectInput().text)
        assertTrue(vm.projectInput().revision > revision)
        assertNoWrites()
    }

    @Test fun sameTurnImeBurstThenShortEditCannotBeOverwrittenByDelayedEffects() {
        val before = vm.projectInput().revision
        editInOneUiTurn { edit ->
            assertTrue(edit(AnnotatedString("synthetic long composing text ".repeat(20))))
            assertTrue(edit(AnnotatedString("short")))
            assertEquals("short", vm.inputText.value)
            assertTrue(vm.projectInput().revision >= before + 2)
        }
        afterDebounce()
        editor().assertTextEquals("short")
        assertEquals("short", vm.projectInput().text)
        assertNoWrites()
    }

    @Test fun sameTurnImeBurstThenClearCannotResurrectDraft() {
        // TextFieldValue's framework callback drops values equal to its captured
        // frame input. Start nonempty so the clear is actually delivered; the
        // original delayed-long-edit bug still resurrects text after this clear.
        text("existing synthetic draft")
        val before = vm.projectInput().revision
        editInOneUiTurn { edit ->
            assertTrue(edit(AnnotatedString("synthetic long composing text ".repeat(20))))
            assertTrue(edit(AnnotatedString("")))
            assertEquals("", vm.inputText.value)
            assertTrue(vm.projectInput().revision >= before + 2)
        }
        afterDebounce()
        editor().assertTextEquals("")
        assertEquals("", vm.projectInput().text)
        assertNoWrites()
    }

    @Test fun approvalEditorRevisionInvalidatesCapturedSave() {
        send("/learn alias 设计思路 = 原始方案"); dialog(); selectRecord()
        var stale: (() -> Boolean)? = null
        uiAction(rule.onNodeWithText(activity.getString(R.string.learn_bind_only)),
            SemanticsActions.OnClick) { stale = it }
        // Dialog overlays the editor: invoke the actual editor SetText semantic action,
        // not vm.setInputText or a fake port. Read config and invoke only on the UI thread.
        val before = vm.projectInput().revision
        editInOneUiTurn { edit ->
            assertTrue(edit(AnnotatedString("replacement")))
        }
        rule.waitForIdle(); noDialog()
        assertTrue(vm.projectInput().revision > before)
        rule.runOnIdle { checkNotNull(stale)() }
        afterDebounce()
        assertEquals("replacement", vm.inputText.value)
        assertNoWrites()
    }

    @Test fun lessonSaveThroughComposerAndProductionActionsSurvivesIndependentRoomReopen() {
        send("/learn alias 设计思路 = 原始方案"); dialog()
        val recordId = selectRecord()
        click(R.string.learn_bind_only)
        rule.waitUntil(15_000) { vm.inputText.value.isEmpty() }
        noDialog()
        val first = lessonBook()
        assertEquals(1, first.history.size)
        assertEquals(recordId, first.approvals.single()!!.binding!!.recordId)
        assertEquals(activity.projectId, first.projectId)
        assertEquals(first, lessonBook()) // independent Room handle, no in-memory store
        Room.databaseBuilder(activity, AppDatabase::class.java, "minis.db").build().withClose { db ->
            assertEquals(activity.projectId, io { db.chatDao().getSession(activity.sessionId) }!!.projectId)
            assertNotNull(io { db.projectDao().get(activity.projectId) })
        }
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle(); afterDebounce(); noDialog()
        assertEquals(first, lessonBook())
        assertEquals(2, io { activity.database.chatDao().loadMessages(activity.sessionId).size })
    }

    @Test fun localPreferenceSaveUsesProductionReplyRoomWithoutProvider() {
        send("以后在这个项目里用中文回答"); dialog(); click(R.string.reply_save)
        rule.waitUntil(15_000) { vm.inputText.value.isEmpty() }
        noDialog()
        val first = replyProfile()
        assertEquals(1, first.values.size)
        assertEquals(first, replyProfile())
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle(); noDialog()
        assertEquals(first, replyProfile())
    }

    @Test fun ordinarySendStopsAtRealNoProviderGateBeforePersistenceAndReturnsIdle() {
        val raw = "ordinary synthetic offline send"
        send(raw)
        rule.waitUntil(15_000) { vm.error.value == "No provider configured" && !vm.isStreaming.value }
        assertEquals(raw, vm.inputText.value)
        assertFalse(vm.isStreaming.value)
        assertTrue(activity.providers.config.value.instances.isEmpty())
        assertNoWrites()
    }

    @Test fun approvalDoesNotReplayOnLifecycleResume() {
        send("/learn alias 设计思路 = 原始方案"); dialog()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle(); afterDebounce(); noDialog()
        assertNoWrites()
    }
}

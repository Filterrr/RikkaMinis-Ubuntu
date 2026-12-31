package com.openminis.app.verification

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.R
import com.openminis.app.conversation.*
import com.openminis.app.ui.chat.LessonsDialog
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual Android gestures/rendering, production LessonsDialog/actions/Room. No transport exists. */
@RunWith(AndroidJUnit4::class)
class LearningDialogInteractionTest {
    @get:Rule val rule = createAndroidComposeRule<LearningHostActivity>()
    private lateinit var fixture: LearningFixture
    private lateinit var displayContext: Context
    private var visible by mutableStateOf<ProjectDialog.Lessons?>(null)
    private var enabled by mutableStateOf(true)
    private val result = AtomicReference<ProjectResult?>(null)
    private val dismissCalls = AtomicInteger()
    private val onceCalls = AtomicInteger()
    private val applyCalls = AtomicInteger()

    @Before fun prepare() {
        fixture = LearningFixture(InstrumentationRegistry.getInstrumentation().targetContext)
        fixture.seedFiles()
    }
    @After fun cleanup() { fixture.delete() }
    private fun label(id: Int) = displayContext.getString(id)
    private fun mount(dialog: ProjectDialog.Lessons, locale: String = "en") {
        val config = Configuration(rule.activity.resources.configuration)
        config.setLocale(Locale.forLanguageTag(locale))
        displayContext = rule.activity.createConfigurationContext(config)
        visible = dialog
        rule.setContent {
            // Compose 1.9 stringResource reads LocalResources, not LocalContext.
            CompositionLocalProvider(LocalContext provides displayContext,
                LocalConfiguration provides displayContext.resources.configuration,
                LocalResources provides displayContext.resources) {
                MaterialTheme {
                    val pending = visible
                    val scope = rememberCoroutineScope()
                    if (pending != null) LessonsDialog(
                        pending, enabled,
                        dismiss = { dismissCalls.incrementAndGet(); fixture.actions.dismiss(pending); visible = null },
                        once = { onceCalls.incrementAndGet(); scope.launch {
                            result.set(fixture.actions.once(pending)); visible = null
                        } },
                        apply = { change, id -> applyCalls.incrementAndGet(); scope.launch {
                            result.set(fixture.actions.learn(pending, change, id)); visible = null
                        } },
                        trialPanel = {},
                    )
                }
            }
        }
        rule.waitForIdle()
    }
    private fun select(marker: String = "AMBER-41") {
        val id = fixture.record(marker).record.id
        rule.onNodeWithText("recordId=$id", substring = true).performScrollTo().performClick()
        rule.onNodeWithText(displayContext.getString(R.string.link_original, fixture.record(marker).original))
            .performScrollTo().assertIsDisplayed()
    }
    private fun click(id: Int) = rule.onNodeWithText(label(id)).performClick()
    private fun awaitResult(): ProjectResult {
        rule.waitUntil(15_000) { result.get() != null }
        rule.waitForIdle()
        return checkNotNull(result.get())
    }
    private fun screenshot(name: String) {
        rule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "verification-screenshots/$name.png")
        check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
        // Capture the dialog-owned Compose root, never UiAutomation's full display.
        val bitmap = rule.onNode(isDialog()).captureToImage().asAndroidBitmap()
        try { file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
    }

    @Test fun localAliasSavesOnlyTheExplicitlySelectedRecord() {
        val dialog = fixture.dialog("/learn alias 设计思路 = 原始方案")
        mount(dialog)
        assertTrue(fixture.read().history.isEmpty())
        select()
        screenshot("english-selected-record")
        assertTrue(fixture.read().history.isEmpty())
        rule.onNodeWithText(label(R.string.reply_once)).assertDoesNotExist()
        click(R.string.learn_bind_only)
        assertEquals(ProjectResult.Notice.LEARNED, awaitResult())
        fixture.reopen()
        val approval = fixture.read().approvals.single()!!
        assertEquals(fixture.record().record.id, approval.binding!!.recordId)
        assertEquals(dialog.input.text, approval.binding!!.correction)
        assertNull(approval.trace)
        for (manual in listOf(false, true)) {
            assertTrue(fixture.recall(manual), "AMBER-41" in fixture.recall(manual))
            assertFalse("BLUE-72" in fixture.recall(manual))
        }
        assertTrue(fixture.read("B").history.isEmpty())
    }

    @Test fun naturalCorrectionSendOnceNeverWritesTheLessonBook() {
        val dialog = fixture.dialog("我说的设计思路是指原始方案")
        val before = fixture.read()
        mount(dialog)
        rule.onNodeWithText(label(R.string.reply_once)).performScrollTo().performClick()
        assertEquals(ProjectResult.Send(), awaitResult())
        fixture.reopen()
        assertEquals(before, fixture.read())
        assertEquals(ProjectResult.Notice.EXPIRED, fixture.learn(dialog,
            ProjectLessons.Change.Add(dialog.proposal!!.lesson), fixture.record().record.id))
    }

    @Test fun saveAndSendReturnsOnlyACapturedSendEventWithTheOriginalTrace() {
        val dialog = fixture.dialog("我说的设计思路是指原始方案")
        mount(dialog)
        select("BLUE-72")
        click(R.string.link_and_send)
        val sent = awaitResult() as ProjectResult.Send
        assertTrue(sent.learned)
        assertFalse(sent.saved)
        assertEquals(dialog.confirmationId, sent.lessonTrace!!.confirmationId)
        fixture.reopen()
        val approval = fixture.read().approvals.single()!!
        assertEquals(sent.lessonTrace, approval.trace)
        assertEquals(dialog.input.text, approval.binding!!.correction)
        assertEquals(fixture.record("BLUE-72").record.id, approval.binding!!.recordId)
        assertEquals(ProjectResult.Notice.EXPIRED, fixture.once(dialog))
    }

    @Test fun withdrawnTopicCannotSaveALabelAndCancelDoesNotLearn() {
        fixture.seedBinding(); val before = fixture.withdraw()
        val dialog = fixture.dialog("/learn alias 设计思路 = 双轨方案")
        mount(dialog)
        rule.onNodeWithText(label(R.string.learn_bind_only)).assertIsNotEnabled()
        rule.onNodeWithText(label(R.string.link_label_only), substring = true).assertDoesNotExist()
        select("BLUE-72")
        rule.onNodeWithText(label(R.string.learn_bind_only)).assertIsEnabled()
        click(R.string.reply_cancel)
        rule.waitForIdle()
        assertNull(result.get())
        assertEquals(before, fixture.read())
        assertEquals(ProjectResult.Notice.EXPIRED, fixture.learn(dialog,
            ProjectLessons.Change.Add(dialog.proposal!!.lesson), fixture.record("BLUE-72").record.id))
    }

    @Test fun freshReapprovalUsesANewRecordAndKeepsTheRevokedAudit() {
        val original = fixture.seedBinding(); val revoked = fixture.withdraw()
        val dialog = fixture.dialog("/learn alias 设计思路 = 双轨方案", "session-two")
        mount(dialog)
        rule.onNodeWithText(label(R.string.learn_bind_only)).assertIsNotEnabled()
        select("BLUE-72")
        click(R.string.learn_bind_only)
        assertEquals(ProjectResult.Notice.LEARNED, awaitResult())
        fixture.reopen()
        val current = fixture.read()
        assertEquals(revoked.revokedBindings, current.revokedBindings)
        assertNotEquals(original.approvals.single()!!.binding!!.recordId, current.approvals.single()!!.binding!!.recordId)
        assertEquals(fixture.record("BLUE-72").record.id, current.approvals.single()!!.binding!!.recordId)
        for (manual in listOf(false, true)) {
            val body = fixture.recall(manual)
            assertTrue(body, "BLUE-72" in body); assertFalse(body, "AMBER-41" in body)
        }
    }

    @Test fun changedRecordBetweenPreviewAndConfirmCannotCommit() {
        val dialog = fixture.dialog("/learn alias 设计思路 = 原始方案")
        mount(dialog); select()
        val before = fixture.read()
        val record = fixture.record()
        ProjectMemorySpace.access(fixture.root, "A") { directory ->
            File(directory, record.record.file).writeText("<!-- 2020-01-01 10:00:00 -->\nCHANGED-19 新的原文。\n\n")
        }
        click(R.string.learn_bind_only)
        assertEquals(ProjectResult.Notice.EXPIRED, awaitResult())
        assertEquals(before, fixture.read())
    }

    @Test fun editingComposerExpiresTheVisibleApproval() {
        val dialog = fixture.dialog("我说的设计思路是指原始方案")
        mount(dialog); select()
        fixture.input = fixture.input.copy(revision = fixture.input.revision + 1)
        click(R.string.link_and_send)
        assertEquals(ProjectResult.Notice.EXPIRED, awaitResult())
        assertTrue(fixture.read().history.isEmpty())
    }

    @Test fun switchingProjectsExpiresTheVisibleApprovalWithoutWritingEitherProject() {
        val dialog = fixture.dialog("/learn alias 设计思路 = 原始方案")
        mount(dialog); select()
        fixture.input = fixture.input.copy(scope = TurnScope("session-B", "B", 99), revision = 99)
        click(R.string.learn_bind_only)
        assertEquals(ProjectResult.Notice.EXPIRED, awaitResult())
        assertTrue(fixture.read().history.isEmpty()); assertTrue(fixture.read("B").history.isEmpty())
    }

    @Test fun disabledDialogCannotConfirmSelectOrCancel() {
        val dialog = fixture.dialog("/learn alias 设计思路 = 原始方案")
        enabled = false
        mount(dialog)
        val save = rule.onNodeWithText(label(R.string.reply_save)).assertIsNotEnabled()
        val cancel = rule.onNodeWithText(label(R.string.reply_cancel)).assertIsNotEnabled()
        val record = rule.onNodeWithText("recordId=${fixture.record().record.id}", substring = true)
            .performScrollTo().assertIsNotEnabled()
        // Raw pointer input exercises disabled handlers rather than semantic performClick.
        record.performTouchInput { click() }
        save.performTouchInput { click() }
        cancel.performTouchInput { click() }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rule.waitForIdle()
        rule.onNode(isDialog()).assertExists()
        rule.onNodeWithText("recordId=${fixture.record().record.id}", substring = true)
            .assert(hasText("✓", substring = true).not())
        rule.runOnIdle {
            assertSame(dialog, visible)
            assertEquals(0, dismissCalls.get()); assertEquals(0, onceCalls.get()); assertEquals(0, applyCalls.get())
        }
        val correction = fixture.dialog("我说的设计思路是指原始方案")
        rule.runOnIdle { visible = correction }
        rule.onNodeWithText(label(R.string.reply_once)).performScrollTo().assertIsNotEnabled()
            .performTouchInput { click() }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rule.waitForIdle()
        rule.onNode(isDialog()).assertExists()
        rule.runOnIdle {
            assertSame(correction, visible)
            assertEquals(0, dismissCalls.get()); assertEquals(0, onceCalls.get()); assertEquals(0, applyCalls.get())
        }
        assertNull(result.get()); assertTrue(fixture.read().history.isEmpty())
    }

    @Test fun englishWithdrawalAuditAndTwoStepForgetAreRendered() {
        val before = fixture.seedBinding()
        mount(fixture.dialog("/learn"), "en")
        rule.onNodeWithText(label(R.string.learn_forget)).performScrollTo().performClick()
        click(R.string.reply_cancel)
        assertEquals(before, fixture.read())
        rule.onNodeWithText(label(R.string.learn_forget)).performScrollTo().performClick()
        click(R.string.learn_confirm)
        assertEquals(ProjectResult.Notice.LEARNED, awaitResult())
        val menu = fixture.dialog("/learn", "session-two")
        rule.runOnIdle { visible = menu }
        rule.onNodeWithText(label(R.string.link_audit)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(displayContext.getString(R.string.link_revoked, "设计思路", "原始方案")).performScrollTo().assertIsDisplayed()
        screenshot("english-revoked-audit")
        assertEquals(1, fixture.read().revokedBindings.size)
    }

    @Test fun chineseRequiredRecordExplanationAndConfirmAreLocalized() {
        fixture.seedBinding(); fixture.withdraw()
        mount(fixture.dialog("/learn alias 设计思路 = 双轨方案"), "zh")
        rule.onNodeWithText(label(R.string.learn_bind_only)).assertIsNotEnabled()
        rule.onNodeWithText(displayContext.getString(R.string.learn_pick_record, 2)).performScrollTo().assertIsDisplayed()
        select("BLUE-72")
        screenshot("chinese-required-record")
        rule.onNodeWithText(label(R.string.learn_bind_only)).assertIsEnabled()
        click(R.string.learn_bind_only)
        assertEquals(ProjectResult.Notice.LEARNED, awaitResult())
    }

    @Test fun reapprovalSendOnceStillWorksWithoutSelectingAndCannotReplay() {
        fixture.seedBinding(); val before = fixture.withdraw()
        val dialog = fixture.dialog("我说的设计思路是指双轨方案")
        mount(dialog)
        rule.onNodeWithText(label(R.string.reply_save_send)).assertIsNotEnabled()
        rule.onNodeWithText(label(R.string.reply_once)).performScrollTo().performClick()
        assertEquals(ProjectResult.Send(), awaitResult())
        assertEquals(before, fixture.read())
        assertEquals(ProjectResult.Notice.EXPIRED, fixture.once(dialog))
        for (manual in listOf(false, true)) assertTrue(fixture.recall(manual).startsWith("Bound memory unavailable:"))
    }
}

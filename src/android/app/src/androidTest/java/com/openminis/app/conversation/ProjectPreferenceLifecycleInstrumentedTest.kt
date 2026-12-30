package com.openminis.app.conversation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.data.db.ProjectLessonDatabase
import com.openminis.app.data.db.RoomLessonStorage
import com.openminis.app.data.db.ProjectReplyDatabase
import com.openminis.app.data.db.RoomReplyStorage
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real composer actions and generated Room/SQLite, not a physical Compose UI claim. */
@RunWith(AndroidJUnit4::class)
class ProjectPreferenceLifecycleInstrumentedTest {
    private lateinit var scratch: File
    private lateinit var root: File
    private lateinit var database: ProjectReplyDatabase
    private lateinit var feedback: ProjectLessonDatabase
    private lateinit var storage: RoomReplyStorage
    private lateinit var actions: ProjectActions
    private var reads = 0
    private var activeCalls = 0
    private var input = ProjectInput(TurnScope("draft-a", "A", 1), 1,
        "以后用列表", false, true, true, true)

    private val counted: ReplyStorage = object : ReplyStorage {
        override fun snapshot(projectId: String, legacy: () -> PreferenceBook,
                              update: (PreferenceBook) -> PreferenceBook?): PreferenceBook {
            reads++
            return storage.snapshot(projectId, legacy, update)
        }
    }

    @Before fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scratch = Files.createTempDirectory(context.cacheDir.toPath(), "preference-actions-").toFile()
        root = File(scratch, "memory").apply { check(mkdir()) }
        reopen()
    }

    @After fun teardown() {
        try {
            if (::feedback.isInitialized) feedback.close()
            if (::database.isInitialized) database.close()
        }
        finally { if (::scratch.isInitialized) scratch.deleteRecursively() }
    }

    private fun reopen() {
        if (::database.isInitialized) database.close()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        if (::feedback.isInitialized) feedback.close()
        feedback = ProjectLessonDatabase.open(context, File(scratch, "feedback.db"))
        database = ProjectReplyDatabase.open(context, File(scratch, "actions.db"))
        storage = RoomReplyStorage(database)
        actions = newActions()
    }

    private fun newActions() = ProjectActions({ root }, { input }, {
        activeCalls++
        it.scope.projectId?.let { id -> "Project $id" }
    }, lessonStorage = RoomLessonStorage(feedback), replyStorage = counted)

    private fun next(text: String, project: String = "A", session: String = "draft-a") {
        input = input.copy(scope = TurnScope(session, project, input.scope.bindingRevision + 1),
            revision = input.revision + 1, text = text)
    }

    private suspend fun dialog(owner: ProjectActions = actions): ProjectDialog.Preferences =
        ((owner.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Preferences)

    private fun profile(project: String = "A") = ProjectReplies.read(root, project, counted)

    @Test fun derivedOrderNeedsLiveEvidenceAndNewConsentAcrossBothDatabases() = runBlocking(Dispatchers.IO) {
        val order = "先检查历史版本再判断问题最后提供最小修改方案"
        suspend fun add(task: Int) {
            next("/learn ok 分析项目 t$task = $order")
            val pending = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
            val item = checkNotNull(pending.proposal).lesson
            assertEquals(ProjectResult.Notice.LEARNED, actions.learn(pending, ProjectLessons.Change.Add(item)))
        }
        suspend fun preview(): ProjectDialog.Preferences {
            val manage = dialog()
            val suggestion = (actions.suggest(manage) as ProjectResult.Show).dialog as ProjectDialog.Preferences
            assertEquals(ProjectResult.Notice.EXPIRED, actions.suggest(manage))
            assertEquals(3, suggestion.suggestion!!.approvals)
            assertEquals(2, suggestion.suggestion!!.tasks)
            assertTrue(profile().values.isEmpty())
            return suggestion
        }
        add(1); add(1); add(2)
        reopen()
        next("/prefs", "B")
        assertEquals(ProjectResult.Notice.NO_SUGGESTION, actions.suggest(dialog()))
        next("/prefs")
        val withdrawn = preview()
        val lessons = RoomLessonStorage(feedback)
        val snapshot = ProjectLessons.read(root, "A", lessons)
        assertEquals(RankingPolicy.BASELINE, snapshot.ranking)
        assertTrue(ProjectLessons.change(root, "A", snapshot, ProjectLessons.Change.Undo, storage = lessons))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.apply(withdrawn))
        assertEquals(ProjectResult.Notice.NO_SUGGESTION, actions.suggest(dialog()))
        add(2); next("/prefs")
        val cancelled = preview()
        actions.dismiss(cancelled)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.apply(cancelled))
        val old = preview()
        next("/prefs", "B"); next("/prefs")
        assertEquals(ProjectResult.Notice.EXPIRED, actions.apply(old))
        val accepted = preview()
        assertEquals(ProjectResult.Notice.EXPIRED, actions.sendOnce(accepted))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.apply(accepted.copy()))
        assertEquals(ProjectResult.Notice.SAVED, actions.apply(accepted))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.apply(accepted))
        reopen()
        next("/prefs", session = "second-chat")
        assertEquals(ReplyChoice.HISTORY_ASSESS_MINIMAL, profile().values[ReplyKey.RESEARCH])
        assertEquals(accepted.confirmationId, profile().provenance.getValue(ReplyKey.RESEARCH).approval!!.confirmationId)
        assertTrue(profile("B").values.isEmpty())
        assertEquals(ProjectResult.Notice.REMOVED, actions.apply(dialog(), ReplyKey.RESEARCH))
        reopen()
        assertEquals(ProjectResult.Notice.NO_SUGGESTION, actions.suggest(dialog()))
        assertTrue(profile().values.isEmpty())
        assertEquals(listOf("LEGACY_IMPORT", "SET", "REMOVE"), database.replies().events("A").map { it.action })
    }

    @Test fun userApprovedAnalysisOrderSurvivesReopenAndIsRevocable() = runBlocking(Dispatchers.IO) {
        next("以后分析项目时，先检查历史版本，再判断问题，最后提供最小修改方案")
        val once = dialog()
        assertEquals(ProjectResult.Send(), actions.sendOnce(once))
        reopen()
        assertTrue(profile().values.isEmpty())
        val accepted = dialog()
        assertEquals(ProjectResult.Notice.SAVED, actions.apply(accepted))
        reopen()
        next("/prefs", session = "other-chat")
        val stored = dialog()
        assertEquals(ReplyChoice.HISTORY_ASSESS_MINIMAL, stored.profile.values[ReplyKey.RESEARCH])
        assertEquals(accepted.confirmationId, stored.profile.provenance.getValue(ReplyKey.RESEARCH).approval!!.confirmationId)
        assertTrue(profile("B").values.isEmpty())
        assertEquals(ProjectResult.Notice.REMOVED, actions.apply(stored, ReplyKey.RESEARCH))
        reopen()
        assertTrue(profile().values.isEmpty())
        assertNull(profile().forTurn("分析项目", TaskFocus()).hint())
    }

    @Test fun actualApprovalSurvivesRestartWithHonestProvenanceAndExplicitRemoval() = runBlocking(Dispatchers.IO) {
        val pending = dialog()
        assertEquals(ProjectResult.Notice.SAVED, actions.apply(pending))
        val saved = profile()
        assertEquals(ReplyChoice.LIST, saved.values[ReplyKey.FORMAT])
        val event = saved.provenance.getValue(ReplyKey.FORMAT)
        assertEquals(PreferenceProvenance.LOCAL_COMPOSER_APPROVAL, event.provenance)
        assertEquals(pending.confirmationId, event.approval!!.confirmationId)
        assertEquals(pending.input.scope, event.approval!!.scope)
        assertEquals(pending.input.revision, event.approval!!.composerRevision)
        assertTrue(event.approval!!.draft)
        assertEquals(1, database.replies().events("A").count { it.action == "SET" })
        val hint = checkNotNull(saved.hint())
        assertFalse(hint, pending.confirmationId in hint)
        assertFalse(hint, "LOCAL_COMPOSER_APPROVAL" in hint)
        assertFalse(hint, "draft-a" in hint)
        reopen()
        next("/prefs", session = "another-session")
        val manage = dialog()
        assertEquals(saved, manage.profile)
        assertTrue(profile("B").values.isEmpty())
        assertEquals(ProjectResult.Notice.REMOVED, actions.apply(manage, ReplyKey.FORMAT))
        reopen()
        assertTrue(profile().values.isEmpty())
        assertEquals(listOf("LEGACY_IMPORT", "SET", "REMOVE"), database.replies().events("A").map { it.action })
        assertTrue(database.replies().active("A").isEmpty())
    }

    @Test fun copiedDoubleCancelledAndScopeAbaApprovalsCannotCreateEvents() = runBlocking(Dispatchers.IO) {
        val pending = dialog()
        assertEquals(ProjectResult.Notice.EXPIRED, actions.apply(pending.copy()))
        assertEquals(ProjectResult.Notice.SAVED, actions.apply(pending))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.apply(pending))
        next("以后用表格")
        val cancelled = dialog()
        actions.dismiss(cancelled)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.apply(cancelled))
        val stale = dialog()
        next("以后用表格", project = "B")
        next("以后用表格")
        assertEquals(ProjectResult.Notice.EXPIRED, actions.apply(stale))
        next("以后用表格")
        val other = newActions()
        val first = dialog()
        val competing = dialog(other)
        assertEquals(ProjectResult.Notice.SAVED, actions.apply(first))
        assertEquals(ProjectResult.Notice.EXPIRED, other.apply(competing))
        assertEquals(2, database.replies().events("A").count { it.action == "SET" })
        assertEquals(ReplyChoice.TABLE, profile().values[ReplyKey.FORMAT])
        assertTrue(database.replies().events("B").isEmpty())
    }

    @Test fun memoryOffAndOnceNeverReadOrCreatePersistentApproval() = runBlocking(Dispatchers.IO) {
        input = input.copy(memoryOn = false, text = "/prefs")
        val beforeReads = reads
        val beforeActive = activeCalls
        assertEquals(ProjectResult.Notice.UNAVAILABLE, actions.prepare(input, false))
        assertEquals(beforeReads, reads)
        assertEquals(beforeActive, activeCalls)
        assertNull(database.replies().head("A"))
        input = input.copy(memoryOn = true, text = "改用列表", revision = input.revision + 1)
        val pending = dialog()
        assertEquals(ProjectResult.Send(), actions.sendOnce(pending))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.apply(pending))
        assertTrue(profile().values.isEmpty())
        assertEquals(listOf("LEGACY_IMPORT"), database.replies().events("A").map { it.action })
    }
}

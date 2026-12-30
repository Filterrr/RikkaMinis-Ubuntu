package com.openminis.app.conversation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
        try { if (::database.isInitialized) database.close() }
        finally { if (::scratch.isInitialized) scratch.deleteRecursively() }
    }

    private fun reopen() {
        if (::database.isInitialized) database.close()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = ProjectReplyDatabase.open(context, File(scratch, "actions.db"))
        storage = RoomReplyStorage(database)
        actions = newActions()
    }

    private fun newActions() = ProjectActions({ root }, { input }, {
        activeCalls++
        it.scope.projectId?.let { id -> "Project $id" }
    }, replyStorage = counted)

    private fun next(text: String, project: String = "A", session: String = "draft-a") {
        input = input.copy(scope = TurnScope(session, project, input.scope.bindingRevision + 1),
            revision = input.revision + 1, text = text)
    }

    private suspend fun dialog(owner: ProjectActions = actions): ProjectDialog.Preferences =
        ((owner.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Preferences)

    private fun profile(project: String = "A") = ProjectReplies.read(root, project, counted)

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

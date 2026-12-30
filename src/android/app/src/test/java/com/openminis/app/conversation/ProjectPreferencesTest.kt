package com.openminis.app.conversation

import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Host contract tests; real SQLite/Room transactions are covered by the instrumented suite. */
class ProjectPreferencesTest {
    @get:Rule val folder = TemporaryFolder()
    private class Store : ReplyStorage {
        var reads = 0
        val books = mutableMapOf<String, PreferenceBook>()
        @Synchronized override fun snapshot(projectId: String, legacy: () -> PreferenceBook,
                                             update: (PreferenceBook) -> PreferenceBook?): PreferenceBook {
            reads++
            val before = books[projectId] ?: legacy()
            books[projectId] = update(before) ?: before
            return before
        }
    }
    private val store = Store()
    private var input = ProjectInput(TurnScope("draft", "p", 8), 1, "以后用列表", false, true, true, true)
    private fun actions() = ProjectActions({ folder.root }, { input }, { "project" }, replyStorage = store)
    private suspend fun show(a: ProjectActions): ProjectDialog.Preferences =
        (a.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Preferences
    private fun profile() = ProjectReplies.read(folder.root, "p", store)
    private fun approval() = PreferenceApproval(UUID.randomUUID().toString(), input.scope, input.revision, true)

    @Test fun savesHonestComposerSourceSingleUseAndRemoveAudit() = runBlocking {
        val a = actions()
        val d = show(a)
        assertEquals(ProjectResult.Notice.EXPIRED, a.apply(d.copy()))
        assertEquals(ProjectResult.Notice.SAVED, a.apply(d))
        assertEquals(ProjectResult.Notice.EXPIRED, a.apply(d))
        val event = profile().provenance.getValue(ReplyKey.FORMAT)
        assertEquals(PreferenceProvenance.LOCAL_COMPOSER_APPROVAL, event.provenance)
        assertEquals(PreferenceApproval(d.confirmationId, input.scope, input.revision, true), event.approval)
        assertFalse(profile().hint()!!.contains(d.confirmationId))
        input = input.copy(text = "/prefs", revision = 2)
        assertEquals(ProjectResult.Notice.REMOVED, a.apply(show(a), ReplyKey.FORMAT))
        assertTrue(profile().values.isEmpty())
        assertEquals(listOf(PreferenceAction.LEGACY_IMPORT, PreferenceAction.SET, PreferenceAction.REMOVE),
            store.books.getValue("p").events.map { it.action })
    }

    @Test fun draftScopeAbaAndMemoryOffRejectWithoutRead() = runBlocking {
        val a = actions()
        val d = show(a)
        input = input.copy(revision = 3) // includes edit A -> B -> A
        assertEquals(ProjectResult.Notice.EXPIRED, a.apply(d))
        val d2 = show(a)
        input = input.copy(scope = input.scope.copy(bindingRevision = 10))
        assertEquals(ProjectResult.Notice.EXPIRED, a.apply(d2))
        input = input.copy(memoryOn = false, text = "/prefs")
        val count = store.reads
        assertEquals(ProjectResult.Notice.UNAVAILABLE, a.prepare(input, false))
        assertEquals(count, store.reads)
    }

    @Test fun independentApprovalsCompeteByRevisionAndCannotReplayAfterClear() = runBlocking {
        val a = actions(); val b = actions()
        val da = show(a); val db = show(b)
        assertEquals(ProjectResult.Notice.SAVED, a.apply(da))
        assertEquals(ProjectResult.Notice.EXPIRED, b.apply(db))
        val before = profile()
        val clear = approval()
        ProjectReplies.clear(folder.root, "p", store, clear)
        assertTrue(profile().values.isEmpty())
        assertNotEquals(before.version, profile().version)
        assertFalse(ProjectReplies.update(folder.root, "p", before, ReplyKey.FORMAT, ReplyChoice.TABLE, store, approval()))
        assertThrows(IllegalArgumentException::class.java) { ProjectReplies.clear(folder.root, "p", store, clear) }
        Unit
    }

    @Test fun legacyImportIsNotConfirmationAndCannotResurrect() {
        val empty = ProjectReplies.read(folder.root, "p")
        assertTrue(ProjectReplies.update(folder.root, "p", empty, ReplyKey.LANGUAGE, ReplyChoice.CHINESE))
        val imported = profile()
        assertEquals(PreferenceProvenance.LEGACY_IMPORT, imported.provenance.getValue(ReplyKey.LANGUAGE).provenance)
        assertNull(imported.provenance.getValue(ReplyKey.LANGUAGE).approval)
        ProjectReplies.clear(folder.root, "p", store, approval())
        val legacy = ProjectReplies.read(folder.root, "p")
        assertTrue(ProjectReplies.update(folder.root, "p", legacy, ReplyKey.LANGUAGE, ReplyChoice.ENGLISH))
        assertTrue(profile().values.isEmpty())
    }

    @Test fun corruptLegacyAndStoreNeverOverwriteOrFallback() {
        val file = folder.root.resolve("project-replies-p.v1").apply { writeText("R99|broken") }
        val bytes = file.readBytes()
        assertThrows(Exception::class.java) { profile() }
        assertArrayEquals(bytes, file.readBytes())
        assertTrue(store.books.isEmpty())
        val broken = object : ReplyStorage {
            override fun snapshot(projectId: String, legacy: () -> PreferenceBook, update: (PreferenceBook) -> PreferenceBook?): PreferenceBook = error("broken Room")
        }
        assertThrows(IllegalStateException::class.java) { ProjectReplies.read(folder.root, "p", broken) }
        assertArrayEquals(bytes, file.readBytes())
    }
}

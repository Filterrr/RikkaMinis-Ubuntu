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

    @Test fun styleNeedsAnIndependentConfirmationAndTheSameLiveRowsAcrossRoomReopens() = runBlocking(Dispatchers.IO) {
        val sources = mutableListOf<OrderSourceRow>()
        fun owner() = ProjectActions({ root }, { input }, { it.scope.projectId },
            lessonStorage = RoomLessonStorage(feedback), replyStorage = counted,
            orderLookup = { id, ids -> sources.filter { id == "A" && it.messageId in ids } })
        var controller = owner()
        suspend fun add(scene: String, chat: String, reply: String = "用列表回答") {
            next("纠正一下，${scene}时$reply", session = chat)
            input = input.copy(draft = false, empty = false)
            val evidence = (controller.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
            val row = checkNotNull(evidence.proposal).lesson
            val send = controller.learn(evidence, ProjectLessons.Change.Add(row)) as ProjectResult.Send
            assertTrue(send.learned)
            assertTrue(profile().values.isEmpty())
            val link = LessonSource(chat, java.util.UUID.randomUUID().toString())
            assertTrue(ProjectLessons.linkSource(root, checkNotNull(send.lessonTrace), link, storage = RoomLessonStorage(feedback)))
            val parts = com.openminis.app.ui.chat.buildUserPartsJson(input.text, emptyList(), storedTurnIntent =
                StoredTurnIntent(false, projectId = "A", binding = StoredTurnIntent.INITIAL))
            sources += OrderSourceRow(chat, link.messageId, parts, null)
        }
        suspend fun propose(key: ReplyKey = ReplyKey.FORMAT) = controller.suggest(dialog(controller), key)
        suspend fun preview(): ProjectDialog.Preferences {
            val pending = (propose() as ProjectResult.Show).dialog as ProjectDialog.Preferences
            assertEquals(ReplyChoice.LIST, pending.style!!.choice)
            assertNull(pending.suggestion)
            assertTrue(pending.proposal!!.localOnly)
            assertTrue(profile().values.isEmpty())
            return pending
        }
        add("分析项目", "one"); add("调研", "two"); add("制定方案", "three"); add("排查问题", "four")
        reopen(); controller = owner()
        next("/prefs", "B", "other")
        assertEquals(ProjectResult.Notice.NO_SUGGESTION, propose())
        next("/prefs", session = "five")
        assertEquals(ProjectResult.Notice.NO_SUGGESTION, propose(ReplyKey.LENGTH))
        assertEquals(ProjectResult.Notice.NO_SUGGESTION, propose(ReplyKey.RESEARCH))
        val hidden = sources.removeAt(0)
        val old = preview()
        assertEquals(3, old.style!!.approvals)
        sources.removeAt(0); sources += hidden // Same version, same number of votes, different rows
        assertEquals(ProjectResult.Notice.EXPIRED, controller.apply(old))
        val stale = preview()
        val store = RoomLessonStorage(feedback)
        val book = ProjectLessons.read(root, "A", store)
        assertTrue(ProjectLessons.change(root, "A", book, ProjectLessons.Change.Undo, storage = store))
        assertEquals(ProjectResult.Notice.EXPIRED, controller.apply(stale))
        assertEquals(ProjectResult.Notice.NO_SUGGESTION, propose())
        add("编译 APK", "six")
        next("/prefs", session = "five")
        val cancelled = preview(); controller.dismiss(cancelled)
        assertEquals(ProjectResult.Notice.EXPIRED, controller.apply(cancelled))
        val pending = preview()
        assertEquals(ProjectResult.Notice.EXPIRED, controller.sendOnce(pending))
        assertEquals(ProjectResult.Notice.EXPIRED, controller.apply(pending.copy()))
        assertEquals(ProjectResult.Notice.SAVED, controller.apply(pending))
        assertEquals(ProjectResult.Notice.EXPIRED, controller.apply(pending))
        reopen(); controller = owner()
        val result = profile()
        assertEquals(mapOf(ReplyKey.FORMAT to ReplyChoice.LIST), result.values)
        assertEquals(pending.confirmationId, result.provenance.getValue(ReplyKey.FORMAT).approval!!.confirmationId)
        assertNull(result.forTurn("这次只输出 JSON", TaskFocus()).hint())
        assertTrue("Use a list." in result.forTurn("评估项目", TaskFocus()).hint()!!)
        assertTrue(profile("B").values.isEmpty())
        assertEquals(ProjectResult.Notice.REMOVED, controller.apply(dialog(controller), ReplyKey.FORMAT))
        reopen(); controller = owner()
        assertEquals(ProjectResult.Notice.NO_SUGGESTION, propose())
        assertTrue(profile().values.isEmpty())
        assertEquals(listOf("LEGACY_IMPORT", "SET", "REMOVE"), database.replies().events("A").map { it.action })
    }

    @Test fun partialUserCorrectionsNeedLiveDistinctMessagesAndAnIndependentApproval() = runBlocking(Dispatchers.IO) {
        // Two generated Room databases and a controlled chat projection. The SQL itself
        // is executed against a separate SQLite fixture in AnalysisOrderTest.
        val sources = mutableListOf<OrderSourceRow>()
        fun owner() = ProjectActions({ root }, { input }, { it.scope.projectId },
            lessonStorage = RoomLessonStorage(feedback), replyStorage = counted,
            orderLookup = { id, ids -> sources.filter { id == "A" && it.messageId in ids } })
        var controller = owner()
        val corrections = listOf("先检查历史版本，再看源码", "先查看源码，再判断问题", "先定位问题，再给出最小改动方案")
        suspend fun add(session: String, step: String, draft: Boolean = false, link: Boolean = true) {
            next("纠正一下，分析项目时$step", session = if (draft) "draft-$session" else session)
            input = input.copy(draft = draft, empty = draft)
            val d = (controller.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
            val change = ProjectLessons.Change.Add(d.proposal!!.lesson)
            val send = controller.learn(d, change) as ProjectResult.Send
            assertEquals(ProjectResult.Notice.EXPIRED, controller.learn(d, change))
            assertTrue(send.learned)
            if (!link) return
            val trace = checkNotNull(send.lessonTrace)
            val source = LessonSource(session, java.util.UUID.randomUUID().toString())
            val lessonStore = RoomLessonStorage(feedback)
            val from = if (draft) input.scope.sessionId else null
            assertTrue(ProjectLessons.linkSource(root, trace, source, from, lessonStore))
            assertTrue(ProjectLessons.linkSource(root, trace, source, from, lessonStore)) // idempotent retry
            assertFalse(ProjectLessons.linkSource(root, trace, source.copy(messageId = "duplicate"), from, lessonStore))
            val parts = com.openminis.app.ui.chat.buildUserPartsJson(input.text, emptyList(), storedTurnIntent =
                StoredTurnIntent(false, projectId = "A", binding = StoredTurnIntent.INITIAL))
            sources += OrderSourceRow(session, source.messageId, parts, null)
        }
        suspend fun preview(): ProjectDialog.Preferences {
            val manage = dialog(controller)
            val candidate = (controller.suggest(manage) as ProjectResult.Show).dialog as ProjectDialog.Preferences
            assertTrue(candidate.suggestion!!.fromCorrections)
            assertEquals("order1:HSAM", candidate.proposal!!.choice.wireName)
            assertTrue(profile().values.isEmpty())
            return candidate
        }
        add("cancelled", "先看源码再看历史版本", link = false)
        for (session in listOf("one", "two", "three")) corrections.forEachIndexed { i, step -> add(session, step, draft = i == 0) }
        reopen(); controller = owner()
        next("/prefs", "B", "other")
        assertEquals(ProjectResult.Notice.NO_SUGGESTION, controller.suggest(dialog(controller)))
        next("/prefs", session = "four")
        val removed = sources.removeAt(0)
        val obsolete = preview()
        assertEquals(8, obsolete.suggestion!!.approvals)
        sources.removeAt(2); sources.add(removed) // Same result, same counts, different active approvals.
        assertEquals(ProjectResult.Notice.EXPIRED, controller.apply(obsolete))
        val stale = preview()
        val lessons = RoomLessonStorage(feedback)
        val before = ProjectLessons.read(root, "A", lessons)
        assertTrue(ProjectLessons.change(root, "A", before, ProjectLessons.Change.Undo, storage = lessons))
        assertEquals(ProjectResult.Notice.EXPIRED, controller.apply(stale))
        val cancelled = preview()
        controller.dismiss(cancelled)
        assertEquals(ProjectResult.Notice.EXPIRED, controller.apply(cancelled))
        val accepted = preview()
        assertEquals(ProjectResult.Notice.EXPIRED, controller.sendOnce(accepted))
        assertEquals(ProjectResult.Notice.EXPIRED, controller.apply(accepted.copy()))
        assertEquals(ProjectResult.Notice.SAVED, controller.apply(accepted))
        assertEquals(ProjectResult.Notice.EXPIRED, controller.apply(accepted))
        reopen(); controller = owner()
        assertEquals("order1:HSAM", database.replies().events("A").last().choice)
        assertEquals("order1:HSAM", database.replies().active("A").single().choice)
        val stored = profile()
        assertEquals(accepted.confirmationId, stored.provenance.getValue(ReplyKey.RESEARCH).approval!!.confirmationId)
        assertEquals(accepted.proposal!!.choice, stored.values[ReplyKey.RESEARCH])
        assertTrue("check version history then inspect source code then assess the problem then suggest a minimal change" in
            stored.forTurn("分析项目", TaskFocus()).hint()!!)
        assertNull(stored.forTurn("分析其他项目", TaskFocus()).hint())
        assertTrue(profile("B").values.isEmpty())
        assertEquals(ProjectResult.Notice.REMOVED, controller.apply(dialog(controller), ReplyKey.RESEARCH))
        reopen(); controller = owner()
        assertTrue(profile().values.isEmpty())
        assertEquals(ProjectResult.Notice.NO_SUGGESTION, controller.suggest(dialog(controller)))
        assertEquals(listOf("LEGACY_IMPORT", "SET", "REMOVE"), database.replies().events("A").map { it.action })
    }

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

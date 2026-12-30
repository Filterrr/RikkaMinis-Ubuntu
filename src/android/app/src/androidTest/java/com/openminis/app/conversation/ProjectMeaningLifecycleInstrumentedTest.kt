package com.openminis.app.conversation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.data.db.ProjectLessonDatabase
import com.openminis.app.data.db.RoomLessonStorage
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.tools.MemoryTools
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real composer-confirmation actions, Room transactions and both actual memory read paths.
 * This class can run on a device; host API35 execution is not a physical UI claim.
 */
@RunWith(AndroidJUnit4::class)
class ProjectMeaningLifecycleInstrumentedTest {
    private lateinit var scratch: File
    private lateinit var root: File
    private var database: ProjectLessonDatabase? = null
    private lateinit var storage: RoomLessonStorage
    private var counter = 0L
    private var input = ProjectInput(TurnScope("session-a", "A", 1), 1, "", false, true, false, false)
    private lateinit var actions: ProjectActions
    private val start = "工单查阅"
    private val middle = "项目索引"
    private val terminal = "资料目录"
    private val replacement = "交接总表"

    @Before fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scratch = Files.createTempDirectory(context.cacheDir.toPath(), "meaning-lifecycle-").toFile()
        root = File(scratch, "memory").apply { check(mkdir()) }
        reopen()
        actions = ProjectActions({ root }, { input }, { it.scope.projectId }, lessonStorage = storage)
        for (id in listOf("A", "B")) ProjectMemorySpace.access(root, id) { dir ->
            dir.resolve("2026-12-30.md").writeText(
                "<!-- 2026-12-30 09:00:00 -->\n$terminal 文档编号 ${if (id == "A") "AXP-42" else "BXP-73"}\n\n" +
                    "<!-- 2026-12-30 10:00:00 -->\n$replacement 文档编号 CXP-65\n\n",
            )
        }
        root.resolve("2026-12-30.md").writeText("<!-- 2026-12-30 11:00:00 -->\n$terminal UNBOUND-91\n\n")
        MemoryRepository(root).saveGlobalMd("$terminal GLOBAL-84")
    }

    @After fun tearDown() {
        try { database?.close() } finally { if (::scratch.isInitialized) scratch.deleteRecursively() }
    }

    private fun reopen() {
        database?.close()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = ProjectLessonDatabase.open(context, File(scratch, "meanings.db"))
        storage = RoomLessonStorage(checkNotNull(database))
    }

    private fun refreshActions() {
        actions = ProjectActions({ root }, { input }, { it.scope.projectId }, lessonStorage = storage)
    }

    private fun text(value: String, project: String = "A", session: String = "session-a") {
        counter++
        input = input.copy(scope = TurnScope(session, project, counter), revision = counter, text = value)
    }

    private suspend fun dialog(value: String, project: String = "A", session: String = "session-a"): ProjectDialog.Lessons {
        text(value, project, session)
        return (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
    }

    private fun read(id: String = "A") = ProjectLessons.read(root, id, storage)

    private suspend fun confirm(from: String, to: String, project: String = "A"): Pair<Lesson, LessonSource> {
        val pending = dialog("我说的${from}是指${to}", project)
        val proposal = checkNotNull(pending.proposal)
        val sent = actions.learn(pending, ProjectLessons.Change.Add(proposal.lesson)) as ProjectResult.Send
        assertTrue(sent.learned)
        val source = LessonSource(pending.input.scope.sessionId, "saved-$counter")
        assertTrue(ProjectLessons.linkSource(root, checkNotNull(sent.lessonTrace), source, storage = storage))
        return proposal.lesson to source
    }

    private fun canonical(id: String = "A", request: String = start): String? =
        ProjectMemorySpace.access(root, id) { dir -> ProjectLessons.recallPolicy(dir, id, storage).canonical(request) }

    private fun recall(id: String = "A", manual: Boolean = false): String? =
        ProjectMemorySpace.access(root, id) { dir ->
            val policy = ProjectLessons.recallPolicy(dir, id, storage)
            val repository = MemoryRepository(root).inProject(dir)
            val request = "请帮我$start。"
            if (manual) MemoryTools.executeMemoryGet(
                JSONObject().put("keywords", request).put("scope", "daily").toString(),
                repository, policy::excludes, policy::canonical,
            ).output else repository.loadTaskDailyMemoryFragment(
                request, excludeDaily = policy::excludes, canonical = policy.canonical(request),
            )
        }

    @Test fun onlyARealIndependentConfirmationCanCreateTheComposedPath() = runBlocking(Dispatchers.IO) {
        confirm(start, middle)
        val once = dialog("我说的${middle}是指${terminal}")
        assertEquals(middle, canonical())
        assertEquals(ProjectResult.Send(), actions.once(once))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(once, ProjectLessons.Change.Add(once.proposal!!.lesson)))
        assertEquals(middle, canonical())
        val cancelled = dialog("我说的${middle}是指${terminal}")
        actions.dismiss(cancelled)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(cancelled, ProjectLessons.Change.Add(cancelled.proposal!!.lesson)))
        assertEquals(middle, canonical())
        val stale = dialog("我说的${middle}是指${terminal}")
        text("我说的${middle}是指${terminal}", project = "B")
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(stale, ProjectLessons.Change.Add(stale.proposal!!.lesson)))
        assertEquals(middle, canonical())
        assertNull(canonical("B"))
        confirm(middle, terminal)
        assertEquals(terminal, canonical())
        assertEquals(2, read().history.size)
        assertEquals(2, read().approvals.map { it!!.confirmationId }.distinct().size)
    }

    @Test fun freshDatabaseAndSessionUseTheSameTerminalOnManualAutomaticAndHintPaths() = runBlocking(Dispatchers.IO) {
        confirm(start, middle)
        confirm(middle, terminal)
        val approved = read()
        reopen(); refreshActions()
        text(start, session = "fresh-session")
        assertEquals(approved, read())
        assertEquals(terminal, canonical(request = "请帮我$start。"))
        for (manual in listOf(false, true)) {
            val output = checkNotNull(recall(manual = manual))
            assertTrue(output, "AXP-42" in output)
            for (forbidden in listOf("BXP-73", "GLOBAL-84", "UNBOUND-91", "CXP-65")) assertFalse(output, forbidden in output)
            assertFalse(recall("B", manual).orEmpty().contains("AXP-42"))
        }
        for (mode in RankingPolicy.entries) {
            val hint = checkNotNull(read().copy(ranking = mode).hint(start, emptySet()))
            assertTrue(hint, terminal in hint)
            assertFalse(hint, "Prior feedback on" in hint)
            assertFalse(hint, "Similar " in hint)
        }
    }

    @Test fun confirmedTerminalReplacementAndUndoAreDurableWithoutRevivingRevokedSources() = runBlocking(Dispatchers.IO) {
        confirm(start, middle)
        val (_, oldSource) = confirm(middle, terminal)
        val (_, replacementSource) = confirm(middle, replacement)
        assertEquals(replacement, canonical())
        assertTrue(recall().orEmpty().contains("CXP-65"))
        val manage = dialog("/learn")
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(manage, ProjectLessons.Change.Undo))
        reopen(); refreshActions()
        assertEquals(terminal, canonical())
        assertEquals(LessonState.CONFIRMED, read().state(oldSource))
        assertEquals(LessonState.REVOKED, read().state(replacementSource))
        assertTrue(recall().orEmpty().contains("AXP-42"))
        assertFalse(recall().orEmpty().contains("CXP-65"))
        val rootRow = read().history.first()
        assertFalse(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(rootRow),
            LessonApproval(read().revokedIds.first()), storage))
        assertEquals(terminal, canonical())
    }

    @Test fun intermediateWithdrawalStopsDerivedRecallAndLeavesTheOtherProjectIndependent() = runBlocking(Dispatchers.IO) {
        confirm(start, middle)
        val (intermediateRow, intermediateSource) = confirm(middle, terminal)
        confirm(start, middle, "B")
        confirm(middle, terminal, "B")
        assertTrue(recall().orEmpty().contains("AXP-42"))
        val manage = dialog("/learn")
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(manage, ProjectLessons.Change.Forget(intermediateRow)))
        reopen(); refreshActions()
        assertNotEquals(terminal, canonical())
        assertEquals(LessonState.REVOKED, read().state(intermediateSource))
        for (manual in listOf(false, true)) {
            assertFalse(recall(manual = manual).orEmpty().contains("AXP-42"))
            val other = checkNotNull(recall("B", manual))
            assertTrue(other, "BXP-73" in other)
            assertFalse(other, "AXP-42" in other)
        }
        assertEquals(terminal, canonical("B"))
    }

    @Test fun unrelatedMethodFeedbackPreservesUndoTerminalAcrossRoomReopenAndRecall() = runBlocking(Dispatchers.IO) {
        var case = 0
        for (kind in listOf(LessonKind.OK, LessonKind.FAIL)) {
            for (feedbackFirst in listOf(false, true)) {
                val id = "feedback${case++}"
                ProjectMemorySpace.access(root, id) { dir ->
                    dir.resolve("2026-12-30.md").writeText(
                        "<!-- 2026-12-30 09:00:00 -->\n$middle 文档编号 MIDDLE-52\n\n" +
                            "<!-- 2026-12-30 10:00:00 -->\n$terminal 文档编号 TERMINAL-63\n\n",
                    )
                }
                val feedback = Lesson(kind, middle, "Branch route")
                suspend fun feedback() {
                    val pending = dialog("/learn ${kind.name.lowercase()} $middle = Branch route", id)
                    assertEquals(ProjectResult.Notice.LEARNED, actions.learn(pending, ProjectLessons.Change.Add(feedback)))
                }
                if (feedbackFirst) feedback()
                confirm(start, middle, id)
                confirm(middle, terminal, id)
                val undo = dialog("/learn", id)
                assertEquals(ProjectResult.Notice.LEARNED, actions.learn(undo, ProjectLessons.Change.Undo))
                val restored = read(id).restoredTerminalTopics
                assertTrue(middle in restored)
                if (!feedbackFirst) feedback()
                reopen(); refreshActions()
                assertEquals(restored, read(id).restoredTerminalTopics)
                assertEquals(middle, canonical(id))
                val forget = dialog("/learn", id)
                assertEquals(ProjectResult.Notice.LEARNED, actions.learn(forget, ProjectLessons.Change.Forget(feedback)))
                reopen(); refreshActions()
                assertEquals(restored, read(id).restoredTerminalTopics)
                assertEquals(middle, canonical(id))
                assertTrue(checkNotNull(read(id).hint(start, emptySet())).contains(middle))
                for (manual in listOf(false, true)) {
                    val output = checkNotNull(recall(id, manual))
                    assertTrue(output, "MIDDLE-52" in output)
                    assertFalse(output, "TERMINAL-63" in output)
                }
            }
        }
    }

    @Test fun aRolledBackRoomWriteCannotLeaveAComposedMeaningOrConsumeItsApproval() = runBlocking(Dispatchers.IO) {
        confirm(start, middle)
        val before = read()
        val row = Lesson(LessonKind.ALIAS, middle, terminal)
        val approval = LessonApproval(java.util.UUID.randomUUID().toString())
        val failure = IllegalStateException("synthetic abort after the actual Room write")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            checkNotNull(database).runInTransaction(Runnable {
                assertTrue(ProjectLessons.change(root, "A", before, ProjectLessons.Change.Add(row), approval, storage))
                assertEquals(terminal, canonical())
                throw failure
            })
        })
        reopen(); refreshActions()
        assertEquals(before, read())
        assertEquals(middle, canonical())
        assertFalse(recall().orEmpty().contains("AXP-42"))
        assertTrue(ProjectLessons.change(root, "A", before, ProjectLessons.Change.Add(row), approval, storage))
        reopen(); refreshActions()
        assertEquals(terminal, canonical())
        assertTrue(recall().orEmpty().contains("AXP-42"))
    }
}

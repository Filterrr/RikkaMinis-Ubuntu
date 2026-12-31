package com.openminis.app.conversation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.data.db.ProjectLessonDatabase
import com.openminis.app.data.db.RoomLessonStorage
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.data.repository.MemoryChange
import com.openminis.app.data.repository.MemoryApprovalResult
import com.openminis.app.data.repository.MemoryConfirmation
import com.openminis.app.tools.MemoryTools
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual RoomProcessor-generated DAO/SQLite; no UI or device-launch assertion. */
@RunWith(AndroidJUnit4::class)
class ProjectRecordBindingInstrumentedTest {
    private lateinit var root: File
    private var db: ProjectLessonDatabase? = null
    private lateinit var storage: RoomLessonStorage
    private var input = ProjectInput(TurnScope("first-session", "A", 1), 1, "我说的设计思路是指初始方案", false, true, false, false)
    private fun repo(id: String = "A") = ProjectMemorySpace.access(root, id) { MemoryRepository(it) }
    private fun actions() = ProjectActions({ root }, { input }, { it.scope.projectId }, lessonStorage = storage,
        bindingRecords = { repo(checkNotNull(it.scope.projectId)).listMemoryRecords() })
    private fun reopen() {
        db?.close()
        db = ProjectLessonDatabase.open(InstrumentationRegistry.getInstrumentation().targetContext, File(root, "bindings.db"))
        storage = RoomLessonStorage(db!!)
    }
    @Before fun setup() {
        root = Files.createTempDirectory(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(), "record-binding-room-").toFile()
        reopen()
        ProjectMemorySpace.access(root, "A") { dir ->
            File(dir, "2020-01-01.md").writeText("<!-- 2020-01-01 10:00:00 -->\n完整初始记录，不含别名标签。\n\n")
            repeat(9) { File(dir, "2026-12-${it + 10}.md").writeText("初始方案 DECOY-$it") }
        }
    }
    @After fun cleanup() { try { db?.close() } finally { if (::root.isInitialized) root.deleteRecursively() } }
    private fun read() = ProjectLessons.read(root, "A", storage)
    private fun recall(manual: Boolean): String? = ProjectMemorySpace.access(root, "A") { dir ->
        val policy = ProjectLessons.recallPolicy(dir, "A", storage)
        if (manual) MemoryTools.executeMemoryGet("{\"keywords\":\"设计思路\"}", MemoryRepository(dir), policy::excludes, policy::canonical, policy::resolution).output
        else MemoryRepository(dir).loadTaskDailyMemoryFragment("设计思路", resolution = policy.resolution("设计思路"), excludeDaily = policy::excludes)
    }
    private suspend fun save(): Pair<LessonTrace, LessonSource> {
        val a = actions(); val d = (a.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
        val target = d.records.single { it.record.file == "2020-01-01.md" }
        val result = a.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), target.record.id) as ProjectResult.Send
        val source = LessonSource(input.scope.sessionId, "original-correction")
        assertTrue(ProjectLessons.linkSource(root, result.lessonTrace!!, source, storage = storage))
        assertEquals(MemoryConfirmation.UNCONFIRMED, repo().listMemoryRecords().first().record.confirmation)
        return result.lessonTrace to source
    }
    @Test fun followUpSavesOriginalSourceAndIdentityTogetherAndCannotReviveAfterUndo() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        val text = "你找错了，我说的设计思路是上次那份方案"
        val state = TurnIntent.advance(null, listOf(TurnInput(text)), "A")!!.copy(binding = StoredTurnIntent.INITIAL)
        val turn = CommittedTurn("source", state, input.scope, text)
        val source = LessonSource(input.scope.sessionId, turn.rowId)
        val raw = com.openminis.app.ui.chat.buildUserPartsJson(text, emptyList(), storedTurnIntent = state)
        val row = CorrectionRow(source.messageId, source.sessionId, "user", raw, null)
        input = input.copy(text = "以后这个项目就这么找", revision = 2)
        fun composer() = ProjectActions({ root }, { input }, { "A" }, lessonStorage = storage,
            bindingRecords = { repo().listMemoryRecords() }, correctionOwner = { turn },
            correctionLookup = { _, _, _ -> listOf(row) })
        val a = composer()
        val d = (a.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
        val target = d.records.single { it.record.file == "2020-01-01.md" }
        assertTrue(read().history.isEmpty())
        assertEquals(ProjectResult.Notice.LEARNED, a.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), target.record.id))
        reopen()
        val saved = read(); val token = saved.approvals.single()!!
        assertEquals(text, token.binding!!.correction); assertEquals(source, token.source)
        assertEquals(d.confirmationId, token.confirmationId); assertTrue(token.binding!!.matches(target))
        assertEquals(LessonState.CONFIRMED, saved.state(source))
        input = input.copy(scope = TurnScope("another", "A", 2), revision = 3)
        for (manual in listOf(false, true)) {
            val body = recall(manual)!!
            assertTrue(body, "完整初始记录" in body); assertFalse(body, "DECOY" in body)
        }
        assertTrue(ProjectLessons.change(root, "A", saved, ProjectLessons.Change.Undo, storage = storage))
        reopen()
        input = input.copy(scope = turn.scope, revision = 4)
        assertEquals(LessonState.REVOKED, read().state(source))
        assertEquals(token, read().revokedBindings.single().approval)
        assertEquals(ProjectResult.Notice.NO_CORRECTION, composer().prepare(input, false))
        for (manual in listOf(false, true)) assertTrue(recall(manual)!!.startsWith("Bound memory unavailable:"))
    }

    @Test fun roomReopenBothReadPathsUseExactOldRecordAndWithdrawalRemainsUnavailable() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        val (trace, source) = save(); val saved = read()
        assertTrue(db!!.lessons().get("A").isNotEmpty()); assertEquals(source, saved.approvals.single()!!.source)
        reopen(); input = input.copy(scope = TurnScope("second-session", "A", 2), revision = 2)
        assertEquals(saved, read())
        for (manual in listOf(false, true)) {
            val out = recall(manual)!!; assertTrue(out, "完整初始记录" in out); assertFalse(out, "DECOY" in out)
        }
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Forget(saved.history.single()), storage = storage))
        reopen()
        val revoked = read()
        assertEquals(listOf(RevokedRecordBinding(saved.history.single(), saved.approvals.single()!!)), revoked.revokedBindings)
        assertEquals(saved.approvals.single()!!.binding!!.correction, revoked.revokedBindings.single().approval.binding!!.correction)
        val payload = db!!.lessons().get("A").flatMap { it.payload.asIterable() }.toByteArray()
        assertEquals("L9", java.io.DataInputStream(payload.inputStream()).readUTF())
        assertFalse(ProjectLessons.change(root, "A", revoked, ProjectLessons.Change.Undo, storage = storage))
        for (manual in listOf(false, true)) assertTrue(recall(manual)!!.startsWith("Bound memory unavailable:"))
        assertTrue(source in read().revokedSources)
        assertFalse(ProjectLessons.linkSource(root, trace, source, storage = storage))
        assertTrue(ProjectLessons.read(root, "B", storage).history.isEmpty())
    }
    @Test fun outerRoomRollbackDoesNotCreateAnIdentityApprovalAndRevocationAfterReopenNeverFallsBack() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        save(); val before = read(); val target = before.approvals.single()!!.binding!!
        try {
            db!!.runInTransaction(Runnable {
                check(ProjectLessons.change(root, "A", before, ProjectLessons.Change.Undo, storage = storage))
                throw IllegalStateException("injected rollback")
            })
            fail("rollback expected")
        } catch (_: IllegalStateException) { }
        reopen(); assertEquals(before, read())
        val r = repo(); assertEquals(MemoryApprovalResult.Applied, r.applyMemoryApproval(r.prepareMemoryChange(MemoryChange.Revoke(target.recordId))))
        reopen()
        for (manual in listOf(false, true)) assertTrue(recall(manual)!!.startsWith("Bound memory unavailable:"))
    }
    @Test fun wrongScopeRoomPayloadIsRejectedWithoutDestroyingChunks() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        save()
        val before = read()
        val forged = before.copy(approvals = before.approvals.map { it!!.copy(binding = it.binding!!.copy(scope = "0".repeat(64))) })
        val bytes = ProjectLessons.encode(forged)
        db!!.runInTransaction(Runnable {
            db!!.lessons().delete("A")
            db!!.lessons().put(listOf(com.openminis.app.data.db.ProjectLessonChunk("A", 0, bytes)))
        })
        reopen()
        assertThrows(IllegalStateException::class.java) { read() }
        assertArrayEquals(bytes, db!!.lessons().get("A").single().payload)
        for (manual in listOf(false, true)) assertTrue(recall(manual)!!.startsWith("Bound memory unavailable:"))
    }

    @Test fun rolledBackNewBindingLeavesOnlyConservativeSelectedFilePinNotApproval() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        val before = read() // Establish the empty import outside the outer transaction.
        val target = repo().listMemoryRecords().single { it.record.file == "2020-01-01.md" }
        val lesson = ProjectLessons.parse(input.text)!!.lesson
        val binding = RecordBinding("A", target.record.id, target.record.scope, target.record.fingerprint, input.text)
        val token = java.util.UUID.randomUUID().toString()
        val approval = LessonApproval(token, LessonTrace(input.scope, false, token), binding = binding)
        try {
            db!!.runInTransaction(Runnable {
                check(ProjectLessons.change(root, "A", before, ProjectLessons.Change.Add(lesson), approval, storage))
                throw IllegalStateException("injected outer rollback")
            })
            fail("rollback expected")
        } catch (_: IllegalStateException) { }
        reopen()
        assertEquals(before, read())
        val r = repo()
        val current = r.listMemoryRecords().single { it.record.id == target.record.id }
        assertEquals(target.record.state, current.record.state)
        assertEquals(MemoryConfirmation.UNCONFIRMED, current.record.confirmation)
        assertFalse(r.saveIfUnchanged(target.record.file, target.original, "cannot erase conservative pin"))
        val unrelated = "2026-12-10.md"
        assertTrue(r.saveIfUnchanged(unrelated, r.readFile(unrelated), "unrelated file stays editable"))
        ProjectMemorySpace.access(root, "A") { dir ->
            assertEquals(ProjectMemoryResolution.Unbound, ProjectLessons.recallPolicy(dir, "A", storage).resolution("设计思路"))
        }
    }

    @Test fun unicodeLiteralNamesAndTheirRevokedAuditSurviveRealRoomReopen() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        for ((index, name) in listOf("가", "ﷺ".repeat(4), "ﷺ".repeat(16), "ﷺ".repeat(32),
            "\u037Aa", "\uFE70a", "\uFC5E甲", "\uFC5E\uFC5E").withIndex()) {
            input = input.copy(revision = input.revision + 1, text = "我说的${name}是指初始方案")
            val a = actions()
            val dialog = (a.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
            val target = dialog.records.single { it.record.file == "2020-01-01.md" }
            val sent = a.learn(dialog, ProjectLessons.Change.Add(dialog.proposal!!.lesson), target.record.id) as ProjectResult.Send
            assertTrue(ProjectLessons.linkSource(root, sent.lessonTrace!!, LessonSource(input.scope.sessionId, "unicode-correction-$index"), storage = storage))
            val saved = read()
            reopen()
            assertEquals(saved, read())
            fun query(manual: Boolean): String = ProjectMemorySpace.access(root, "A") { dir ->
                val policy = ProjectLessons.recallPolicy(dir, "A", storage)
                if (manual) MemoryTools.executeMemoryGet(org.json.JSONObject().put("keywords", name).toString(),
                    MemoryRepository(dir), policy::excludes, policy::canonical, policy::resolution).output
                else MemoryRepository(dir).loadTaskDailyMemoryFragment(name, resolution = policy.resolution(name), excludeDaily = policy::excludes).orEmpty()
            }
            for (manual in listOf(false, true)) assertTrue(name, target.original in query(manual))
            assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Forget(saved.history.last()), storage = storage))
            val revoked = read()
            reopen()
            assertEquals(revoked, read())
            assertEquals(saved.approvals.last()!!.binding!!.correction, read().revokedBindings.last().approval.binding!!.correction)
            for (manual in listOf(false, true)) assertTrue(query(manual).startsWith("Bound memory unavailable:"))
        }
    }

    @Test fun identityReapprovalCannotBecomeALabelAfterReopenAndFreshSelectionRestoresIt() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        save(); val saved = read()
        assertTrue(ProjectLessons.change(root, "A", saved, ProjectLessons.Change.Forget(saved.history.single()), storage = storage))
        reopen()
        val withdrawn = read()
        val item = Lesson(LessonKind.ALIAS, "设计思路", "双轨方案")
        assertFalse(ProjectLessons.change(root, "A", withdrawn, ProjectLessons.Change.Add(item), storage = storage))
        assertEquals(withdrawn, read())
        input = input.copy(text = "/learn alias 设计思路 = 双轨方案", revision = input.revision + 1)
        val a = actions(); val first = (a.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
        assertTrue(ProjectRecordBindings.requiresRecord(first.book, first.proposal!!.lesson))
        assertEquals(ProjectResult.Notice.EXPIRED, a.learn(first, ProjectLessons.Change.Add(item)))
        assertEquals(withdrawn, read())
        val next = (a.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
        val target = next.records.single { it.record.file == "2020-01-01.md" }
        assertEquals(ProjectResult.Notice.LEARNED, a.learn(next, ProjectLessons.Change.Add(item), target.record.id))
        reopen()
        val rebound = read()
        assertEquals(withdrawn.revokedBindings, rebound.revokedBindings)
        assertEquals(target.record.id, (ProjectRecordBindings.resolve(rebound, "设计思路") as ProjectMemoryResolution.Bound).binding.recordId)
        for (manual in listOf(false, true)) assertTrue(target.original in recall(manual).orEmpty())
    }

    @Test fun everyModeRechecksTheRoomSnapshotIncludingVirginNullVersion() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        val virgin = read()
        assertNull(virgin.version)
        reopen()
        assertTrue(ProjectRanking.stillCurrent(virgin, "A") { read() })
        save()
        val initial = read()
        for (mode in RankingPolicy.entries) {
            assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Rank(mode), storage = storage))
            val before = read()
            assertTrue(ProjectRanking.stillCurrent(before, "A") { read() })
            assertTrue(ProjectLessons.change(root, "A", before, ProjectLessons.Change.Forget(before.history.single()), storage = storage))
            reopen()
            assertFalse(ProjectRanking.stillCurrent(before, "A") { read() })
            assertTrue(ProjectRanking.stillCurrent(read(), "A") { read() })
            val text = "我说的设计思路是指初始方案"
            input = input.copy(text = text, revision = input.revision + 1)
            val a = actions(); val d = (a.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
            val target = d.records.single { it.record.file == "2020-01-01.md" }
            assertTrue(a.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), target.record.id) is ProjectResult.Send)
        }
        assertEquals(initial.bindingTopics, read().bindingTopics)
    }

    @Test fun revokedAuditWrongScopeAndCorruptionStayStoredButFailClosed() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        save(); val saved = read()
        assertTrue(ProjectLessons.change(root, "A", saved, ProjectLessons.Change.Clear, storage = storage))
        reopen()
        val before = read()
        val row = before.revokedBindings.single()
        assertEquals(saved.approvals.single(), row.approval)
        val forged = before.copy(revokedBindings = listOf(row.copy(approval = row.approval.copy(
            binding = row.approval.binding!!.copy(scope = "0".repeat(64))))))
        val bytes = ProjectLessons.encode(forged)
        db!!.runInTransaction(Runnable {
            db!!.lessons().delete("A")
            db!!.lessons().put(listOf(com.openminis.app.data.db.ProjectLessonChunk("A", 0, bytes)))
        })
        reopen()
        assertThrows(IllegalStateException::class.java) { read() }
        assertArrayEquals(bytes, db!!.lessons().get("A").single().payload)
        for (manual in listOf(false, true)) assertTrue(recall(manual)!!.startsWith("Bound memory unavailable:"))
        val damaged = ProjectLessons.encode(before).also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        db!!.runInTransaction(Runnable {
            db!!.lessons().delete("A")
            db!!.lessons().put(listOf(com.openminis.app.data.db.ProjectLessonChunk("A", 0, damaged)))
        })
        reopen()
        assertThrows(IllegalStateException::class.java) { read() }
        assertArrayEquals(damaged, db!!.lessons().get("A").single().payload)
        for (manual in listOf(false, true)) assertTrue(recall(manual)!!.startsWith("Bound memory unavailable:"))
    }
}

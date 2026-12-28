package com.openminis.app.conversation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.data.db.ProjectLessonDatabase
import com.openminis.app.data.db.RoomLessonStorage
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real L2 file written by the #776 release sources. Never touches the user's lesson DB. */
@RunWith(AndroidJUnit4::class)
class ProjectUpgrade776Test {
    private val id = "upgrade-a"
    private val alias = Lesson(LessonKind.ALIAS, "设计思路", "架构蓝图")
    private val obsolete = Lesson(LessonKind.ALIAS, "旧代号", "旧入口")
    private val ok = Lesson(LessonKind.OK, alias.value, "AX91")
    private val fail = Lesson(LessonKind.FAIL, alias.value, "ZY55")
    private val token = "00000000-0000-4000-8000-000000000776"
    private val source = LessonSource("active", "msg")
    private lateinit var root: File
    private lateinit var original: ByteArray
    private lateinit var legacy: File
    private lateinit var db: ProjectLessonDatabase
    private lateinit var store: RoomLessonStorage

    @Before fun setUp() {
        val inst = InstrumentationRegistry.getInstrumentation()
        root = Files.createTempDirectory(inst.targetContext.cacheDir.toPath(), "upgrade-776-").toFile()
        // Android instrumentation uses test APK assets; the host runner puts that directory on the classpath.
        val stream = javaClass.getResourceAsStream("/lessons-776.b64") ?: inst.context.assets.open("lessons-776.b64")
        original = Base64.getDecoder().decode(stream.bufferedReader().use { it.readText() }.trim())
        legacy = file(id).apply { writeBytes(original) }
        reopen()
    }

    @After fun tearDown() {
        try { if (::db.isInitialized) db.close() } finally { if (::root.isInitialized) root.deleteRecursively() }
    }

    private fun reopen() {
        if (::db.isInitialized) db.close()
        db = ProjectLessonDatabase.open(InstrumentationRegistry.getInstrumentation().targetContext, File(root, "test.db"))
        store = RoomLessonStorage(db)
    }

    private fun file(project: String) = ProjectMemorySpace.access(root, project) { File(it, "lessons.v1") }
    private fun read(project: String = id) = ProjectLessons.read(root, project, store)
    private fun policy(project: String = id) = ProjectMemorySpace.access(root, project) {
        ProjectLessons.recallPolicy(it, project, store)
    }
    private fun change(before: LessonBook, change: ProjectLessons.Change) =
        ProjectLessons.change(root, id, before, change, storage = store)

    @Test fun productionL2RoundTripsExactlyAfterReopen() = runBlocking(Dispatchers.IO) {
        val book = read()
        assertFalse(legacy.exists())
        assertEquals(listOf(alias) + List(3) { listOf(ok, fail) }.flatten(), book.history)
        assertEquals(LessonApproval(token, LessonTrace(TurnScope("active", id, 11), false, token), source), book.approvals.first())
        assertEquals(7, book.approvals.map { it!!.confirmationId }.distinct().size)
        assertEquals(setOf(obsolete), book.withdrawn)
        assertEquals(setOf(LessonSource("old", "msg")), book.revokedSources)
        assertEquals(List(3) { listOf(WebSample("web_fetch", true), WebSample("http_request", false)) }.flatten(), book.samples)
        assertEquals(RankingPolicy.FEEDBACK, book.ranking)
        assertEquals(alias.value, policy().canonical(alias.topic))
        assertTrue(policy().excludes("旧代号 = 旧入口"))
        reopen()
        assertEquals(book, read())
        assertArrayEquals(original, ProjectLessons.encode(read(), room = false))
    }

    @Test fun freshObservationsSurviveManualChangeButRevokedConsentDoesNot() = runBlocking(Dispatchers.IO) {
        val before = read()
        val consent = checkNotNull(before.consent)
        assertTrue(ProjectLessons.observe(root, id, consent, "web_fetch", false, store))
        assertTrue(change(before, ProjectLessons.Change.Add(ok)))
        assertFalse(change(before, ProjectLessons.Change.Clear))
        reopen()
        val after = read()
        assertEquals(before.samples + WebSample("web_fetch", false), after.samples)
        assertEquals(before.history + ok, after.history)
        assertTrue(change(after, ProjectLessons.Change.Stats(false)))
        reopen()
        assertFalse(ProjectLessons.observe(root, id, consent, "web_fetch", true, store))
        assertNull(read().consent)
        assertTrue(read().samples.isEmpty())
    }

    @Test fun policyRollbackPreservesKnowledgeAndRestoresOrderAcrossRestart() = runBlocking(Dispatchers.IO) {
        val order = listOf(fail.value, ok.value)
        fun visible() = ProjectRanking.reorder(order, read(), alias.topic, { it }).visible
        val before = read()
        assertEquals(order.reversed(), visible())
        assertTrue(change(before, ProjectLessons.Change.Rank(RankingPolicy.BASELINE)))
        reopen()
        val rolled = read()
        assertEquals(order, visible())
        assertEquals(before.copy(version = rolled.version, ranking = RankingPolicy.BASELINE), rolled)
        assertEquals(alias.value, policy().canonical(alias.topic))
    }

    @Test fun staleFileAndConfirmationCannotRestoreWithdrawnMapping() = runBlocking(Dispatchers.IO) {
        val before = read()
        assertTrue(change(before, ProjectLessons.Change.Forget(alias)))
        legacy.writeBytes(original)
        reopen()
        val after = read()
        assertFalse(legacy.exists())
        assertEquals(LessonState.REVOKED, after.state(source))
        assertTrue(token in after.revokedIds)
        assertNull(policy().canonical(alias.topic))
        assertTrue(policy().excludes("设计思路 ＝ 架构蓝图"))
        assertFalse(policy().excludes("架构蓝图 AX91"))
        assertFalse(ProjectLessons.change(root, id, after, ProjectLessons.Change.Add(alias), LessonApproval(token), store))
        assertEquals(after, read())
    }

    @Test fun wrongProjectFailsClosedWithoutConsumingEitherLegacyFile() = runBlocking(Dispatchers.IO) {
        val other = "upgrade-b"
        val misplaced = file(other).apply { writeBytes(original) }
        assertThrows(IllegalStateException::class.java) { read(other) }
        assertTrue(policy(other).excludes("unrelated"))
        assertNull(policy(other).canonical(alias.topic))
        assertArrayEquals(original, misplaced.readBytes())
        assertArrayEquals(original, legacy.readBytes())
        assertTrue(misplaced.delete())
        assertEquals(LessonBook(other), read(other))
        assertEquals(alias.value, policy().canonical(alias.topic))
        reopen()
        assertEquals(LessonBook(other), read(other))
    }

    @Test fun firstImportRolledBackByCallerCanRetryFromOriginalBytes() = runBlocking(Dispatchers.IO) {
        val abort = IllegalStateException("roll back first migration")
        assertSame(abort, assertThrows(IllegalStateException::class.java) {
            db.runInTransaction(Runnable {
                assertEquals(alias.value, policy().canonical(alias.topic))
                assertTrue(change(read(), ProjectLessons.Change.Forget(alias)))
                assertNull(policy().canonical(alias.topic))
                throw abort
            })
        })
        assertTrue("Lost the only copy on outer rollback", legacy.isFile)
        assertArrayEquals(original, legacy.readBytes())
        reopen()
        assertArrayEquals(original, ProjectLessons.encode(read(), room = false))
        assertFalse(legacy.exists())
    }

    @Test fun nestedFirstWriteKeepsOldBytesUntilOutermostCommitIsKnown() = runBlocking(Dispatchers.IO) {
        db.runInTransaction(Runnable {
            assertTrue(change(read(), ProjectLessons.Change.Forget(alias)))
            assertTrue("Cleanup before outer commit", legacy.isFile)
            assertArrayEquals(original, legacy.readBytes())
        })
        reopen()
        assertEquals(LessonState.REVOKED, read().state(source))
        assertFalse("Cleanup must retry on the next committed access", legacy.exists())
        assertNull(policy().canonical(alias.topic))
    }
}

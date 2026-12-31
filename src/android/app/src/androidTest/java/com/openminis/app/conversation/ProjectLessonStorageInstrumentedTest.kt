package com.openminis.app.conversation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.data.db.ProjectLessonDatabase
import com.openminis.app.data.db.RoomLessonStorage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.CRC32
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

@RunWith(AndroidJUnit4::class)
class ProjectLessonStorageInstrumentedTest {
    private lateinit var scratch: File
    private lateinit var root: File
    private var database: ProjectLessonDatabase? = null
    private lateinit var storage: RoomLessonStorage

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        scratch = Files.createTempDirectory(context.cacheDir.toPath(), "lesson-storage-test-").toFile()
        root = File(scratch, "memory").apply { check(mkdir()) }
        reopen()
    }

    @After
    fun tearDown() {
        try {
            database?.close()
        } finally {
            if (::scratch.isInitialized) scratch.deleteRecursively()
        }
    }

    @Test
    fun importsL1HistoryAndAssignsStableConfirmationIds() = runBlocking(Dispatchers.IO) {
        val fixture = LessonBook(PROJECT, VERSION, listOf(alias, ok, failure, ok), CONSENT, samples)
        val legacy = legacyFile().apply { writeBytes(legacyBytes(fixture, "L1")) }

        val imported = read()
        assertEquals(fixture, imported.copy(approvals = fixture.approvals))
        assertEquals(RecordScore(2, 1), imported.count(ok))
        assertEquals(alias, imported.aliasFor("city map?"))
        assertEquals(fixture.history.indices.map { i ->
            LessonApproval(UUID.nameUUIDFromBytes("legacy:$PROJECT:$VERSION:$i".toByteArray(Charsets.UTF_8)).toString())
        }, imported.approvals)
        assertFalse("Committed import should remove the legacy file", legacy.exists())

        reopen()
        assertEquals(imported, read())
    }

    @Test fun pairedHistoryIsRecomputedFromRoomAfterReopenUndoAndRollback() = runBlocking(Dispatchers.IO) {
        val task = "Linux Python 报 ModuleNotFoundError"
        val tools = setOf("file_glob", "file_read")
        fun current(id: String = PROJECT) = read(id).hint(task, tools).orEmpty().contains("Paired project feedback")
        fun add(item: Lesson) = assertTrue(change(read(), ProjectLessons.Change.Add(item), LessonApproval(UUID.randomUUID().toString())))
        assertTrue(change(read(), ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK)))
        for (n in 1..3) {
            val topic = "python linux module-missing t$n"
            add(Lesson(LessonKind.FAIL, topic, "file_glob"))
            reopen()
            assertFalse(current())
            add(Lesson(LessonKind.OK, topic, "file_read"))
            reopen()
            assertEquals(n == 3, current())
        }
        assertFalse(current("B"))
        val last = read().history.last()
        val token = read().approvals.last()!!.confirmationId
        assertTrue(change(read(), ProjectLessons.Change.Undo))
        reopen()
        assertFalse(current())
        assertFalse(change(read(), ProjectLessons.Change.Add(last), LessonApproval(token)))
        add(last)
        reopen()
        assertTrue(current())
        for (mode in listOf(RankingPolicy.SHADOW, RankingPolicy.BASELINE, RankingPolicy.FEEDBACK)) {
            assertTrue(change(read(), ProjectLessons.Change.Rank(mode)))
            reopen()
            assertEquals(mode == RankingPolicy.FEEDBACK, current())
        }
        assertTrue(change(read(), ProjectLessons.Change.Forget(read().history.first())))
        reopen()
        assertFalse(current())
        assertTrue(change(read(), ProjectLessons.Change.Clear))
        reopen()
        assertTrue(read().history.isEmpty()); assertFalse(current())
    }

    @Test fun legacyMigrationIdentifiesRowsButDoesNotCreateUserVotes() = runBlocking(Dispatchers.IO) {
        val base = "apk arm64 host-arch"
        val rows = listOf(1, 1, 2).map { Lesson(LessonKind.OK, "$base t$it", "github-ops") }
        legacyFile().writeBytes(legacyBytes(LessonBook(PROJECT, VERSION, rows), "L1"))
        val imported = read()
        assertTrue(imported.approvals.all { UUID.fromString(it!!.confirmationId).version() == 3 })
        assertTrue(change(imported, ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK)))
        reopen()
        val query = "$base t9"
        assertEquals(rows, read().history)
        assertTrue(ProjectRanking.scores(read(), query).isEmpty())
        for ((i, row) in rows.withIndex()) {
            assertTrue(change(read(), ProjectLessons.Change.Add(row), LessonApproval(UUID.randomUUID().toString())))
            reopen()
            if (i < 2) {
                assertTrue(ProjectRanking.scores(read(), query).isEmpty())
                assertNull(read().hint(query, emptySet()))
            }
        }
        assertEquals(mapOf("github-ops" to 3), ProjectRanking.scores(read(), query))
        assertTrue(change(read(), ProjectLessons.Change.Undo))
        reopen()
        assertTrue(ProjectRanking.scores(read(), query).isEmpty())
    }

    @Test
    fun importsL2AndPreservesWithdrawalsAndSettingsThroughChangesAndReopen() = runBlocking(Dispatchers.IO) {
        val trace = LessonTrace(TurnScope("active-session", PROJECT, 7L), false, CONFIRMATION)
        val approval = LessonApproval(CONFIRMATION, trace, LessonSource("active-session", "active-message"))
        val oldWithdrawal = Lesson(LessonKind.ALIAS, "closed path", "orchard lane")
        val oldSource = LessonSource("old-session", "old-message")
        val fixture = LessonBook(
            PROJECT, VERSION, listOf(alias), CONSENT, samples, RankingPolicy.FEEDBACK,
            approvals = listOf(approval), withdrawn = setOf(oldWithdrawal), revokedSources = setOf(oldSource),
        )
        val legacy = legacyFile().apply { writeBytes(legacyBytes(fixture, "L2")) }

        val imported = read()
        assertEquals(fixture, imported)
        assertFalse(legacy.exists())
        assertTrue(recall().excludes("Closed path now means Orchard Lane"))
        assertEquals(LessonState.CONFIRMED, imported.state(checkNotNull(approval.source)))
        assertTrue(change(imported, ProjectLessons.Change.Forget(alias)))

        reopen()
        val reopened = read()
        assertTrue("Manual withdrawal must advance the version", imported.version != reopened.version)
        assertEquals(fixture.copy(
            version = reopened.version, history = emptyList(), approvals = emptyList(),
            withdrawn = setOf(oldWithdrawal, alias), revokedSources = setOf(oldSource, checkNotNull(approval.source)),
            revokedIds = setOf(CONFIRMATION),
        ), reopened)
        assertNull(recall().canonical("city map"))
        assertTrue(recall().excludes("City map was North Park"))
        assertTrue(recall().excludes("Closed path now means Orchard Lane"))
        val withdrawals = LessonWithdrawalFilter(reopened)
        assertTrue(withdrawals.suppresses("unrelated text", oldSource))
        assertTrue(withdrawals.suppresses("unrelated text", approval.source))
        assertFalse(withdrawals.suppresses("unrelated text"))
        assertFalse(change(reopened, ProjectLessons.Change.Add(alias), approval = LessonApproval(CONFIRMATION)))
        assertEquals(reopened, read())
    }

    @Test
    fun malformedLegacyFailsClosedAndCanBeRepaired() = runBlocking(Dispatchers.IO) {
        val fixture = LessonBook(PROJECT, VERSION, listOf(alias))
        val valid = legacyBytes(fixture, "L1")
        val malformed = valid.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        val legacy = legacyFile().apply { writeBytes(malformed) }

        assertThrows(IllegalStateException::class.java) { read() }
        val policy = recall()
        assertNull(policy.canonical("city map"))
        assertTrue("Unreadable withdrawal policy must not allow recall", policy.excludes("unrelated generated text"))
        assertThrows(IllegalStateException::class.java) {
            change(LessonBook(PROJECT), ProjectLessons.Change.Add(ok))
        }
        assertArrayEquals("A failed import must not delete or change the legacy file", malformed, legacy.readBytes())

        reopen()
        legacy.writeBytes(valid)
        assertEquals(fixture.history, read().history)
        assertFalse("Successful retry should finish the cutover", legacy.exists())
    }

    @Test
    fun rollsBackSuccessfulNestedWriteAndRetriesWithTheOriginalSnapshot() = runBlocking(Dispatchers.IO) {
        val fixture = LessonBook(PROJECT, VERSION, listOf(alias))
        legacyFile().writeBytes(legacyBytes(fixture, "L1"))
        val before = read()
        val rollback = IllegalStateException("Synthetic failure after the Room write")

        // Abort an outer Room transaction after the storage API has actually written.
        // No schema, DAO, or chunk-count assumptions, and no pending legacy file cleanup.
        assertSame(rollback, assertThrows(IllegalStateException::class.java) {
            checkNotNull(database).runInTransaction(Runnable {
                assertTrue(change(before, ProjectLessons.Change.Add(ok)))
                assertEquals(before.history + ok, read().history)
                throw rollback
            })
        })

        reopen()
        assertEquals(before, read())
        assertTrue(change(before, ProjectLessons.Change.Add(ok)))
        val committed = read()
        assertEquals(before.history + ok, committed.history)
        reopen()
        assertEquals(committed, read())
    }

    @Test
    fun reopenIgnoresAndRemovesRecreatedStaleLegacyFile() = runBlocking(Dispatchers.IO) {
        val fixture = LessonBook(PROJECT, VERSION, listOf(alias))
        val stale = legacyBytes(fixture, "L1")
        val legacy = legacyFile().apply { writeBytes(stale) }
        assertTrue(change(read(), ProjectLessons.Change.Forget(alias)))
        val committed = read()
        assertEquals(LessonState.REVOKED, committed.state(alias))
        assertFalse(legacy.exists())

        // A leftover V5 file would resurrect the withdrawn alias if imported again.
        legacy.writeBytes(stale)
        reopen()
        assertEquals(committed, read())
        assertFalse("Cutover should remove the stale file without importing it", legacy.exists())
    }

    @Test
    fun reopenDoesNotParseLegacyAfterAnEmptyFirstRead() = runBlocking(Dispatchers.IO) {
        assertEquals(LessonBook(PROJECT), read())
        reopen()
        // If an empty first read did not leave an import marker, this would fail to decode.
        val legacy = legacyFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertEquals(LessonBook(PROJECT), read())
        assertFalse(legacy.exists())
    }

    @Test
    fun twoProjectsShareADatabaseWithoutSharingImportOrWithdrawals() = runBlocking(Dispatchers.IO) {
        val firstLegacy = legacyFile().apply { writeBytes(legacyBytes(LessonBook(PROJECT, VERSION, listOf(alias)), "L1")) }
        val secondLegacy = legacyFile(OTHER).apply { writeBytes(legacyBytes(LessonBook(OTHER, VERSION, listOf(alias, ok)), "L1")) }
        val first = read()
        assertEquals(listOf(alias), first.history)
        assertFalse(firstLegacy.exists())
        assertTrue("Importing one project must not cut over another", secondLegacy.exists())
        val second = read(OTHER)
        assertEquals(listOf(alias, ok), second.history)
        assertFalse(secondLegacy.exists())

        assertTrue(change(first, ProjectLessons.Change.Forget(alias)))
        reopen()
        assertEquals(LessonState.REVOKED, read().state(alias))
        assertEquals(second, read(OTHER))
        assertTrue(recall().excludes("City map was North Park"))
        assertEquals(alias.value, recall(OTHER).canonical("city map"))
        assertFalse(recall(OTHER).excludes("City map was North Park"))
    }

    private fun reopen() {
        database?.close()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val opened = ProjectLessonDatabase.open(context, File(scratch, "lessons.db"))
        database = opened
        storage = RoomLessonStorage(opened)
    }

    private fun read(id: String = PROJECT) = ProjectLessons.read(root, id, storage)

    private fun change(expected: LessonBook, change: ProjectLessons.Change, approval: LessonApproval = LessonApproval(NEW_ID)) =
        ProjectLessons.change(root, expected.projectId, expected, change, approval, storage)

    private fun recall(id: String = PROJECT) = ProjectMemorySpace.access(root, id) { dir ->
        ProjectLessons.recallPolicy(dir, id, storage)
    }

    private fun legacyFile(id: String = PROJECT) = ProjectMemorySpace.access(root, id) { File(it, "lessons.v1") }

    // Write the old on-disk wire formats independently of the production encoder.
    private fun legacyBytes(book: LessonBook, format: String): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            fun lesson(value: Lesson) {
                out.writeByte(when (value.kind) {
                    LessonKind.ALIAS -> 0
                    LessonKind.OK -> 1
                    LessonKind.FAIL -> 2
                    LessonKind.ORDER, LessonKind.STYLE -> error("Legacy formats cannot encode corrections")
                })
                out.writeUTF(value.topic)
                out.writeUTF(value.value)
            }
            fun source(value: LessonSource) {
                out.writeUTF(value.sessionId)
                out.writeUTF(value.messageId)
            }
            out.writeUTF(format)
            out.writeUTF(book.projectId)
            out.writeUTF(checkNotNull(book.version))
            out.writeUTF(book.consent.orEmpty())
            out.writeByte(book.history.size)
            book.history.forEach(::lesson)
            out.writeByte(book.samples.size)
            book.samples.forEach { sample ->
                out.writeByte(when (sample.tool) {
                    "web_fetch" -> 0
                    "http_request" -> 1
                    else -> error("Unknown fixture tool")
                })
                out.writeBoolean(sample.success)
            }
            if (format == "L2") {
                out.writeUTF(book.ranking.name)
                for (approval in book.approvals) {
                    out.writeBoolean(approval != null)
                    if (approval == null) continue
                    out.writeUTF(approval.confirmationId)
                    val trace = approval.trace
                    out.writeBoolean(trace != null)
                    if (trace == null) continue
                    out.writeUTF(trace.origin.sessionId)
                    out.writeLong(trace.origin.bindingRevision)
                    out.writeBoolean(trace.draft)
                    out.writeBoolean(approval.source != null)
                    approval.source?.let(::source)
                }
                out.writeShort(book.withdrawn.size)
                book.withdrawn.forEach(::lesson)
                out.writeShort(book.revokedSources.size)
                book.revokedSources.forEach(::source)
            }
            out.writeLong(CRC32().apply { update(buffer.toByteArray()) }.value)
        }
        return buffer.toByteArray()
    }

    private companion object {
        const val PROJECT = "test-project-a"
        const val OTHER = "test-project-b"
        const val VERSION = "00000000-0000-4000-8000-000000000001"
        const val CONSENT = "00000000-0000-4000-8000-000000000002"
        const val CONFIRMATION = "00000000-0000-4000-8000-000000000003"
        const val NEW_ID = "00000000-0000-4000-8000-000000000004"
        val alias = Lesson(LessonKind.ALIAS, "city map", "north park")
        val ok = Lesson(LessonKind.OK, "north park", "bike route")
        val failure = ok.copy(kind = LessonKind.FAIL)
        val samples = listOf(WebSample("web_fetch", true), WebSample("http_request", false))
    }
}

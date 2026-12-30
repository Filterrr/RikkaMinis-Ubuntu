package com.openminis.app.conversation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.data.db.ProjectReplyDatabase
import com.openminis.app.data.db.RoomReplyStorage
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Runs production Room generated DAO + SQLite; host fake storage is not a substitute. */
@RunWith(AndroidJUnit4::class)
class ProjectReplyStorageInstrumentedTest {
    private lateinit var scratch: File
    private lateinit var root: File
    private lateinit var db: ProjectReplyDatabase
    private lateinit var store: RoomReplyStorage
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun setup() {
        scratch = Files.createTempDirectory(context.cacheDir.toPath(), "reply-room-").toFile()
        root = File(scratch, "memory").apply { check(mkdir()) }
        open()
    }
    @After fun close() { if (::db.isInitialized) db.close(); if (::scratch.isInitialized) scratch.deleteRecursively() }
    private fun open() { db = ProjectReplyDatabase.open(context, File(scratch, "replies.db")); store = RoomReplyStorage(db) }
    private fun reopen() { db.close(); open() }
    private fun read(id: String = "p") = ProjectReplies.read(root, id, store)
    private fun approval(id: String = "p") = PreferenceApproval(UUID.randomUUID().toString(), TurnScope("local-draft", id, 7), 3, true)
    private fun set(before: ReplyProfile, choice: ReplyChoice = ReplyChoice.LIST) =
        ProjectReplies.update(root, "p", before, choice.key, choice, store, approval())
    private fun legacy(schema: String, slots: String): ByteArray {
        val body = "$schema|${UUID.randomUUID()}|$slots"
        return "$body|${CRC32().apply { update(body.toByteArray(Charsets.US_ASCII)) }.value}\n".toByteArray(Charsets.US_ASCII)
    }

    @Test fun importsAllLegacySchemasOnceWithHonestSourceAndRestart() = runBlocking(Dispatchers.IO) {
        listOf("R1" to "LIST|-|-", "R2" to "LIST|-|-|OWN_BRANCH|-|-", "R3" to "L|-|-|-|-|-|Y|-|-").forEachIndexed { index, (schema, slots) ->
            val id = "project$index"
            val file = root.resolve("project-replies-$id.v1").apply { writeBytes(legacy(schema, slots)) }
            val bytes = file.readBytes()
            val before = read(id)
            assertEquals(ReplyChoice.LIST, before.values[ReplyKey.FORMAT])
            assertTrue(before.provenance.values.all { it.action == PreferenceAction.LEGACY_IMPORT && it.approval == null })
            assertArrayEquals(bytes, file.readBytes())
            file.writeText("R99|externally changed")
            reopen()
            assertEquals(before, read(id))
        }
        assertTrue(read("separate-project").values.isEmpty())
    }

    @Test fun removeClearAndReopenNeverResurrectLegacy() = runBlocking(Dispatchers.IO) {
        val file = root.resolve("project-replies-p.v1").apply { writeBytes(legacy("R1", "LIST|-|-")) }
        val initial = read()
        assertTrue(ProjectReplies.update(root, "p", initial, ReplyKey.FORMAT, null, store, approval()))
        assertTrue(read().values.isEmpty())
        assertTrue(set(read(), ReplyChoice.TABLE))
        ProjectReplies.clear(root, "p", store, approval())
        val tombstone = read()
        assertNotEquals(initial.version, tombstone.version)
        file.writeBytes(legacy("R1", "LIST|SHORT|ENGLISH"))
        reopen()
        assertEquals(tombstone, read())
        assertEquals(listOf("LEGACY_IMPORT", "REMOVE", "SET", "CLEAR"), db.replies().events("p").map { it.action })
        assertTrue(db.replies().active("p").isEmpty())
    }

    @Test fun nestedRoomSuccessThenOuterRollbackKeepsBytesAndHasNoAuditOrHead() = runBlocking(Dispatchers.IO) {
        val file = root.resolve("project-replies-p.v1").apply { writeBytes(legacy("R1", "LIST|-|-")) }
        val bytes = file.readBytes()
        assertThrows(IllegalStateException::class.java) {
            db.runInTransaction {
                val snapshot = read()
                assertTrue(set(snapshot, ReplyChoice.TABLE))
                error("outer rollback")
            }
        }
        assertNull(db.replies().head("p"))
        assertTrue(db.replies().events("p").isEmpty())
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(ReplyChoice.LIST, read().values[ReplyKey.FORMAT])
        Unit
    }

    @Test fun concurrentApprovalsOnlyOneWinsAndRetirementBlocksStaleReaders() = runBlocking(Dispatchers.IO) {
        val before = read()
        val gate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val jobs = listOf(ReplyChoice.LIST, ReplyChoice.TABLE).map { choice -> pool.submit(Callable {
                check(gate.await(10, TimeUnit.SECONDS)); set(before, choice)
            }) }
            gate.countDown()
            assertEquals(1, jobs.count { it.get(20, TimeUnit.SECONDS) })
            assertEquals(2, db.replies().events("p").size) // one import marker and one real approval
            ProjectMemorySpace.retire(root, "p", purgeLessons = {
                ProjectReplies.retireLegacy(root, "p")
                db.runInTransaction { db.replies().run { deleteActive("p"); deleteEvents("p"); deleteHead("p") } }
            }, prepare = {})
            assertThrows(IllegalStateException::class.java) { read() }
            assertNull(db.replies().head("p"))
        } finally { pool.shutdownNow() }
    }

    @Test fun retirementSucceedsAfterIgnoredLegacyBecomesCorrupt() = runBlocking(Dispatchers.IO) {
        val legacy = root.resolve("project-replies-p.v1").apply { writeBytes(legacy("R1", "LIST|-|-")) }
        read() // authoritative Room import committed
        legacy.writeText("R99|corrupt after import")
        assertEquals(ReplyChoice.LIST, read().values[ReplyKey.FORMAT])
        assertThrows(Exception::class.java) { ProjectReplies.clear(root, "p") }
        val corrupt = legacy.readBytes()
        assertThrows(IllegalStateException::class.java) { ProjectReplies.retireLegacy(root, "p") }
        assertArrayEquals(corrupt, legacy.readBytes())
        ProjectMemorySpace.retire(root, "p", purgeLessons = {
            ProjectReplies.retireLegacy(root, "p")
            db.runInTransaction { db.replies().run { deleteActive("p"); deleteEvents("p"); deleteHead("p") } }
        }, prepare = {})
        assertTrue(ProjectReplies.read(root, "p").values.isEmpty())
        assertNull(db.replies().head("p"))
        assertThrows(IllegalStateException::class.java) { read() }
        Unit
    }

    @Test fun malformedLegacyUnknownSchemaAndCrcFailClosedWithoutWrites() = runBlocking(Dispatchers.IO) {
        val file = root.resolve("project-replies-p.v1")
        listOf("R99|wrong".toByteArray(), legacy("R1", "LIST|-|-").also { it[it.lastIndex - 1] = 'x'.code.toByte() }).forEach { bytes ->
            file.writeBytes(bytes)
            assertThrows(Exception::class.java) { read() }
            assertArrayEquals(bytes, file.readBytes())
            assertNull(db.replies().head("p"))
        }
    }

    @Test fun unknownPersistedEnumsRefuseLegacyFallbackAndNeverRewriteAudit() = runBlocking(Dispatchers.IO) {
        assertTrue(set(read()))
        val file = root.resolve("project-replies-p.v1").apply { writeBytes(legacy("R1", "TABLE|-|-")) }
        val bytes = file.readBytes()
        val originalHead = db.replies().head("p")
        val originalEvents = db.replies().events("p")
        val originalActive = db.replies().active("p")
        val approvedEvent = originalEvents.last()
        val database = db.openHelper.writableDatabase
        for ((column, original) in listOf(
            "preferenceKey" to approvedEvent.preferenceKey,
            "choice" to approvedEvent.choice,
            "action" to approvedEvent.action,
            "provenance" to approvedEvent.provenance,
        )) {
            database.execSQL("UPDATE project_reply_events SET $column = ? WHERE eventId = ?", arrayOf("UNKNOWN_FUTURE_VALUE", approvedEvent.eventId))
            val damagedEvents = db.replies().events("p")
            try {
                assertThrows(IllegalStateException::class.java) { read() }
                assertEquals(originalHead, db.replies().head("p"))
                assertEquals(damagedEvents, db.replies().events("p"))
                assertEquals(originalActive, db.replies().active("p"))
                assertArrayEquals(bytes, file.readBytes())
            } finally {
                database.execSQL("UPDATE project_reply_events SET $column = ? WHERE eventId = ?", arrayOf(original, approvedEvent.eventId))
            }
        }
        reopen()
        assertEquals(ReplyChoice.LIST, read().values[ReplyKey.FORMAT])
        assertEquals(originalEvents, db.replies().events("p"))
    }

    @Test fun inconsistentMaterializedRowsAndBrokenDatabaseNeverFallBack() = runBlocking(Dispatchers.IO) {
        val before = read()
        assertTrue(set(before))
        val legacy = root.resolve("project-replies-p.v1").apply { writeBytes(legacy("R1", "TABLE|-|-")) }
        val bytes = legacy.readBytes()
        db.openHelper.writableDatabase.execSQL("DELETE FROM project_reply_active WHERE projectId = 'p'")
        assertThrows(IllegalStateException::class.java) { read() }
        assertArrayEquals(bytes, legacy.readBytes())
        db.close()
        File(scratch, "replies.db").writeBytes(ByteArray(4096) { 0x5a.toByte() })
        open()
        assertThrows(Exception::class.java) { read() }
        assertArrayEquals(bytes, legacy.readBytes())
    }
}

package com.openminis.app.tools

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FileTransactionsTest {
    private fun temp(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("file-transactions-test").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }

    private fun change(file: File, text: String) = FileTransactions.Change(file,
        FileTransactions.readExisting(file), text.toByteArray())

    private fun move(source: File, target: File, atomic: Boolean) {
        if (atomic) Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        else Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    @Test fun concurrentAppendHasNoLostUpdatesAcrossCanonicalAliases() = temp { dir ->
        val file = File(dir, "counter").apply { writeText("") }
        val sub = File(dir, "sub").apply { mkdir() }
        val alias = File(sub, "../counter")
        val pool = Executors.newFixedThreadPool(8)
        try {
            val start = CountDownLatch(1)
            val futures = (0 until 8).map { worker -> pool.submit {
                start.await()
                repeat(25) { n ->
                    FileTransactions.withLocks(listOf(if (worker % 2 == 0) alias else file)) { locked ->
                        val original = FileTransactions.readExisting(locked.single())!!
                        val next = original + "$worker:$n\n".toByteArray()
                        FileTransactions.commit(listOf(FileTransactions.Change(locked.single(), original, next)))
                    }
                }
            } }
            start.countDown()
            futures.forEach { it.get(30, TimeUnit.SECONDS) }
            val lines = file.readLines()
            assertEquals(200, lines.size)
            assertEquals(200, lines.toSet().size)
        } finally { pool.shutdownNow() }
    }

    @Test fun oppositeLockOrderDoesNotDeadlock() = temp { dir ->
        val a = File(dir, "a"); val b = File(dir, "b")
        val pool = Executors.newFixedThreadPool(2)
        val count = AtomicInteger()
        try {
            val start = CountDownLatch(1)
            val futures = listOf(listOf(a, b), listOf(b, a)).map { files -> pool.submit {
                start.await()
                repeat(1000) { FileTransactions.withLocks(files) { count.incrementAndGet() } }
            } }
            start.countDown()
            futures.forEach { it.get(10, TimeUnit.SECONDS) }
            assertEquals(2000, count.get())
        } finally { pool.shutdownNow() }
    }

    @Test fun staleHashRejectsWithoutWriting() = temp { dir ->
        val file = File(dir, "a").apply { writeText("before") }
        val hash = FileTransactions.sha256(file.readBytes())
        file.writeText("changed")
        FileTransactions.withLocks(listOf(file)) { locked ->
            try {
                FileTransactions.checkHash(locked.single(), file.readBytes(), hash)
                fail("expected conflict")
            } catch (e: IllegalStateException) { assertTrue(e.message!!.contains("Version conflict")) }
        }
        assertEquals("changed", file.readText())
    }

    @Test fun simultaneousCompareAndSwapHasOneWinner() = temp { dir ->
        val file = File(dir, "a").apply { writeText("original") }
        val hash = FileTransactions.sha256(file.readBytes())
        val pool = Executors.newFixedThreadPool(2)
        val wins = AtomicInteger(); val conflicts = AtomicInteger()
        try {
            val futures = (1..2).map { n -> pool.submit {
                FileTransactions.withLocks(listOf(file)) { locked ->
                    val original = FileTransactions.readExisting(locked.single())
                    try { FileTransactions.checkHash(file, original, hash) }
                    catch (e: IllegalStateException) { conflicts.incrementAndGet(); return@withLocks }
                    FileTransactions.commit(listOf(FileTransactions.Change(file, original, "$n".toByteArray())))
                    wins.incrementAndGet()
                }
            } }
            futures.forEach { it.get(10, TimeUnit.SECONDS) }
            assertEquals(1, wins.get()); assertEquals(1, conflicts.get())
        } finally { pool.shutdownNow() }
    }

    @Test fun rawHashIncludesCrLfBomAndBytesBeyondDisplayedContent() {
        val bytes = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + "hello\r\nworld\r\n".toByteArray()
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(expected, FileTransactions.sha256(bytes))
        assertNotEquals(FileTransactions.sha256("hello\nworld".toByteArray()), expected)
    }

    @Test fun invalidHashAndMissingOriginalAreRejected() = temp { dir ->
        val file = File(dir, "missing")
        try { FileTransactions.checkHash(file, null, "bad"); fail("invalid hash") }
        catch (_: IllegalArgumentException) { }
        try { FileTransactions.checkHash(file, null, "0".repeat(64)); fail("missing conflict") }
        catch (_: IllegalStateException) { }
        assertNull(FileTransactions.readExisting(file))
    }

    @Test fun directoryReadFailureIsNotAbsence() = temp { dir ->
        try { FileTransactions.readExisting(dir); fail("directory must fail") }
        catch (_: IOException) { }
    }

    @Test fun relativePathsRejected() {
        listOf("relative", "", "../a", "a/b").forEach {
            try { FileTransactions.requireAbsolute(it); fail("relative accepted") }
            catch (_: IllegalArgumentException) { }
        }
        FileTransactions.requireAbsolute("/absolute")
    }

    @Test fun preservesExecutablePermissionAndCleansTemps() = temp { dir ->
        val file = File(dir, "script").apply { writeText("old") }
        val mode = PosixFilePermissions.fromString("rwxr-x---")
        Files.setPosixFilePermissions(file.toPath(), mode)
        FileTransactions.commit(listOf(change(file, "new")))
        assertEquals(mode, Files.getPosixFilePermissions(file.toPath()))
        assertEquals("new", file.readText())
        assertEquals(listOf("script"), dir.list()!!.toList())
    }

    @Test fun unsupportedAtomicMoveFallsBackAndReportsIt() = temp { dir ->
        val file = File(dir, "a").apply { writeText("old") }
        val result = FileTransactions.commit(listOf(change(file, "new")), FileTransactions.Mover { source, target, atomic ->
            if (atomic) throw AtomicMoveNotSupportedException(source.path, target.path, "test")
            move(source, target, false)
        })
        assertEquals("new", file.readText())
        assertTrue(result.notice().contains("not guaranteed atomic"))
        assertEquals(listOf(file.path), result.nonAtomicPaths)
    }

    @Test fun failureOnSecondCommitRollsBackExistingAndNewTargets() = temp { dir ->
        val a = File(dir, "a").apply { writeText("original") }
        val b = File(dir, "b")
        val mode = PosixFilePermissions.fromString("rwx------")
        Files.setPosixFilePermissions(a.toPath(), mode)
        var calls = 0
        try {
            FileTransactions.commit(listOf(change(a, "new-a"), change(b, "new-b")), FileTransactions.Mover { source, target, atomic ->
                // Failure after the second move models an ambiguous partial commit.
                move(source, target, atomic)
                if (++calls == 2) throw IOException("injected second commit failure")
            })
            fail("commit should fail")
        } catch (e: IOException) { assertTrue(e.message!!.contains("rollback completed")) }
        assertEquals("original", a.readText()); assertFalse(b.exists())
        assertEquals(mode, Files.getPosixFilePermissions(a.toPath()))
        assertEquals(listOf("a"), dir.list()!!.toList())
    }

    @Test fun preparationFailureDoesNotWriteEarlierFiles() = temp { dir ->
        val a = File(dir, "a").apply { writeText("original") }
        val parentIsFile = File(dir, "parent").apply { writeText("not a directory") }
        try {
            FileTransactions.commit(listOf(change(a, "new"), FileTransactions.Change(File(parentIsFile, "b"), null, byteArrayOf(1))))
            fail("preparation should fail")
        } catch (e: IOException) { assertTrue(e.message!!.contains("no file contents changed")) }
        assertEquals("original", a.readText())
        assertFalse(dir.list()!!.any { it.startsWith(".minis-") })
    }

    @Test fun duplicateCanonicalTargetsFailBeforeWriting() = temp { dir ->
        val a = File(dir, "a").apply { writeText("original") }
        try { FileTransactions.commit(listOf(change(a, "one"), change(a, "two"))); fail("duplicate accepted") }
        catch (_: IllegalArgumentException) { }
        assertEquals("original", a.readText())
    }

    @Test fun rollbackFailureIsReportedExplicitly() = temp { dir ->
        val a = File(dir, "a").apply { writeText("original") }
        try {
            FileTransactions.commit(listOf(change(a, "new")), FileTransactions.Mover { _, _, _ -> throw IOException("blocked") })
            fail("commit should fail")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("ROLLBACK INCOMPLETE"))
            assertTrue(e.message!!.contains("recovery backup:"))
            val backup = dir.listFiles()!!.single { it.name.startsWith(".minis-") }
            assertEquals("original", backup.readText())
        }
    }
}

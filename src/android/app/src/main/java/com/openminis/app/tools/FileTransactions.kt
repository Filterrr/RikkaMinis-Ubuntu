package com.openminis.app.tools

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

// Process-wide coordination for these tools, not for shell/external writers or other processes.
// Keys are canonical HOST paths, never session-local Linux spellings. Locks are retained so
// a waiter can never race with removal/recreation of its lock. Symlink retargeting by external
// writers and hard-link aliases are outside this cooperative locking contract.
object FileTransactions {
    private val locks = ConcurrentHashMap<String, ReentrantLock>()

    fun requireAbsolute(path: String) {
        require(path.startsWith("/") && File(path).isAbsolute) { "Absolute Linux path required: $path" }
    }

    fun <T> withLocks(files: Collection<File>, block: (List<File>) -> T): T {
        val canonical = files.map { it.canonicalFile }
        val held = canonical.map { it.path }.distinct().sorted().map {
            locks.computeIfAbsent(it) { ReentrantLock() }
        }
        held.forEach { it.lock() }
        try { return block(canonical) } finally { held.asReversed().forEach { it.unlock() } }
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    // Only ENOENT means absent. Unreadable files/directories must not become new files.
    fun readExisting(file: File): ByteArray? = try {
        Files.readAllBytes(file.toPath())
    } catch (e: NoSuchFileException) {
        if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) throw e
        null
    }

    fun checkHash(file: File, original: ByteArray?, expected: String?) {
        if (expected == null) return
        require(expected.matches(Regex("[0-9a-fA-F]{64}"))) { "expected_hash must be a SHA-256 hex digest" }
        val actual = original?.let(::sha256)
        check(actual != null && actual.equals(expected, ignoreCase = true)) {
            "Version conflict for ${file.path}: expected_hash=$expected actual_sha256=${actual ?: "missing"}; nothing written"
        }
    }

    data class Change(val file: File, val before: ByteArray?, val after: ByteArray)
    data class CommitResult(val nonAtomicPaths: List<String>) {
        fun notice(): String = if (nonAtomicPaths.isEmpty()) "" else
            "\nWarning: atomic move unsupported for ${nonAtomicPaths.joinToString()}; used same-directory replacement move (not guaranteed atomic)."
    }

    // Injectable per operation for deterministic filesystem-failure tests; never a global hook.
    fun interface Mover { fun move(source: File, target: File, atomic: Boolean) }
    private val defaultMover = Mover { source, target, atomic ->
        if (atomic) Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        else Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        Unit
    }

    private fun permissions(file: File): Set<PosixFilePermission>? {
        val view = Files.getFileAttributeView(file.toPath(), PosixFileAttributeView::class.java)
        return view?.readAttributes()?.permissions()
    }

    private fun stage(file: File, bytes: ByteArray, mode: Set<PosixFilePermission>?): File {
        val parent = file.parentFile ?: throw IOException("No parent: $file")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create parent: $parent")
        val tmp = Files.createTempFile(parent.toPath(), ".minis-", ".tmp").toFile()
        try {
            tmp.outputStream().use { it.write(bytes); it.fd.sync() }
            if (mode != null) Files.setPosixFilePermissions(tmp.toPath(), mode)
            return tmp
        } catch (e: Exception) { tmp.delete(); throw e }
    }

    // Caller holds all canonical locks from before reading/checking through this commit.
    // Pre-stage every file; individual replacement is atomic where supported. This is NOT a
    // cross-file atomic transaction or a crash journal. External readers may see mixed versions.
    // On commit failure restore attempted targets, reporting rollback failures explicitly.
    fun commit(changes: List<Change>, mover: Mover = defaultMover): CommitResult {
        require(changes.map { it.file.canonicalPath }.distinct().size == changes.size) { "Duplicate canonical patch target" }
        val staged = mutableListOf<File>()
        val backups = mutableListOf<File?>()
        val fallback = mutableListOf<String>()
        val retainedBackups = mutableSetOf<File>()
        var attempted = -1
        fun replace(source: File, target: File) {
            try { mover.move(source, target, true) }
            catch (e: AtomicMoveNotSupportedException) {
                fallback += target.path
                mover.move(source, target, false)
            }
        }
        try {
            for (change in changes) {
                val mode = if (change.before != null) permissions(change.file) else null
                staged += stage(change.file, change.after, mode)
                backups += change.before?.let { stage(change.file, it, mode) }
            }
            for ((index, change) in changes.withIndex()) {
                attempted = index
                replace(staged[index], change.file)
            }
            return CommitResult(fallback.distinct())
        } catch (e: Exception) {
            val failed = mutableListOf<String>()
            for (index in attempted downTo 0) {
                try {
                    val backup = backups[index]
                    if (backup == null) Files.deleteIfExists(changes[index].file.toPath())
                    else replace(backup, changes[index].file)
                } catch (restore: Exception) {
                    val backup = backups[index]?.takeIf { it.exists() }
                    if (backup != null) retainedBackups += backup
                    failed += "${changes[index].file.path}: ${restore.message}" +
                        (backup?.let { "; recovery backup: ${it.path}" } ?: "")
                    e.addSuppressed(restore)
                }
            }
            val status = when {
                failed.isNotEmpty() -> "ROLLBACK INCOMPLETE: ${failed.joinToString("; ")}; manual recovery required"
                attempted >= 0 -> "rollback completed (original bytes and permissions restored)"
                else -> "preparation failed; no file contents changed"
            }
            throw IOException("${e.message}; $status", e)
        } finally {
            staged.forEach { it.delete() }
            backups.filterNotNull().filterNot { it in retainedBackups }.forEach { it.delete() }
        }
    }
}

package com.openminis.app.conversation

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** App-private partitions are not children of the user workspace or the legacy log. */
internal object ProjectMemorySpace {
    private val deletions = Mutex()

    // Hold a stable file lock only around synchronous work, never across a DAO suspension.
    @Synchronized
    private fun <T> locked(root: File, id: String, action: (File, File) -> T): T {
        require(id.length in 1..64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        require(Files.isDirectory(root.toPath(), NOFOLLOW_LINKS))
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(id.toByteArray(Charsets.UTF_16BE))
        val dir = File(root, "project-memory-$key")
        val retired = File(root, "project-memory-$key.retired")
        val lock = root.toPath().resolve("project-memory.lock")
        return FileChannel.open(lock, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            channel.lock().use { action(dir, retired) }
        }
    }

    // Refuse unexpected links and subdirectories. Never recursively follow an entry.
    private fun contents(dir: File): Array<File> {
        check(Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS))
        val files = checkNotNull(dir.listFiles())
        check(files.all { Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) })
        return files
    }

    fun <T> access(root: File, id: String, action: (File) -> T): T = locked(root, id) { dir, retired ->
        check(Files.notExists(retired.toPath(), NOFOLLOW_LINKS)) { "Project retired" }
        if (Files.notExists(dir.toPath(), NOFOLLOW_LINKS)) Files.createDirectory(dir.toPath())
        contents(dir)
        action(dir)
    }

    /** Block stale tools before unbinding. Keep the project's metadata until cleanup succeeds,
     * so a failure after prospective data removal is retryable without reviving the partition. */
    suspend fun retire(root: File, id: String, purgeLessons: () -> Unit = {},
                       finish: suspend () -> Unit = {}, prepare: suspend () -> Unit) = deletions.withLock {
        val markedHere = locked(root, id) { dir, marker ->
            if (!Files.notExists(dir.toPath(), NOFOLLOW_LINKS)) contents(dir)
            if (Files.notExists(marker.toPath(), NOFOLLOW_LINKS)) {
                Files.createFile(marker.toPath())
                true
            } else {
                check(Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS))
                false // retry of interrupted cleanup
            }
        }
        try {
            prepare()
        } catch (failure: Throwable) {
            if (markedHere) locked(root, id) { _, marker -> Files.deleteIfExists(marker.toPath()) }
            throw failure
        }
        locked(root, id) { dir, _ ->
            purgeLessons()
            if (!Files.notExists(dir.toPath(), NOFOLLOW_LINKS)) {
                contents(dir).forEach { Files.delete(it.toPath()) }
                Files.delete(dir.toPath())
            }
        }
        finish()
    }
}

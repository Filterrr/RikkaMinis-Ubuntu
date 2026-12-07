package com.openminis.app.tools

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ

/** Per-run identity storage, independent of a continuation's shared artifact workspace. */
internal class SubagentResumeArchiveStore(root: File) {
    // Pin the resolved root, so a later change to a root alias cannot redirect operations.
    private val root = root.canonicalFile
    companion object {
        const val MAX_ARCHIVE_BYTES = 1024 * 1024
        const val MAX_SCAN_FILES = 256
        private val SAFE_ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
    }

    private fun ownFile(runId: String): File? {
        if (!SAFE_ID.matches(runId) || root.canonicalFile != root) return null
        val dir = File(root, runId)
        val expectedDir = File(root, runId)
        if (Files.isSymbolicLink(dir.toPath()) || dir.canonicalFile != expectedDir) return null
        val file = File(dir, SubagentResumeArchive.FILE_NAME)
        if (Files.isSymbolicLink(file.toPath()) ||
            file.canonicalFile != File(expectedDir, SubagentResumeArchive.FILE_NAME)
        ) return null
        return file
    }

    private fun read(file: File, runId: String): SubagentResumeArchive.Snapshot? = runCatching {
        // Recheck immediately before opening; NOFOLLOW also rejects a replaced final symlink.
        if (ownFile(file.parentFile!!.name) != file ||
            !Files.isDirectory(file.parentFile!!.toPath(), NOFOLLOW_LINKS) ||
            !Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) ||
            file.length() > MAX_ARCHIVE_BYTES
        ) return@runCatching null
        val bytes = ByteArrayOutputStream()
        Files.newInputStream(file.toPath(), READ, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer, 0, minOf(buffer.size, MAX_ARCHIVE_BYTES + 1 - bytes.size()))
                if (n < 0) break
                bytes.write(buffer, 0, n)
                if (bytes.size() > MAX_ARCHIVE_BYTES) return@runCatching null
            }
        }
        SubagentResumeArchive.parse(bytes.toString("UTF-8"))?.takeIf { it.runId == runId }
    }.getOrNull()

    /** A mismatched/corrupt own file is NOT authoritative; try bounded legacy locations. */
    fun load(runId: String): SubagentResumeArchive.Snapshot? = runCatching {
        val own = ownFile(runId) ?: return@runCatching null
        read(own, runId)?.let { return@runCatching it }
        archiveFiles()
            .asSequence()
            .filter { it != own }
            .take(MAX_SCAN_FILES)
            .mapNotNull { read(it, runId) }
            .firstOrNull()
    }.getOrNull()

    /** Safe direct children only; directory streams and NOFOLLOW are available at minSdk 26. */
    private fun archiveFiles(): List<File> = runCatching {
        if (root.canonicalFile != root || !Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) {
            return@runCatching emptyList()
        }
        val files = mutableListOf<File>()
        Files.newDirectoryStream(root.toPath()).use { children ->
            for (child in children) {
                runCatching {
                    val file = ownFile(child.fileName.toString()) ?: return@runCatching
                    if (Files.isDirectory(child, NOFOLLOW_LINKS) &&
                        Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)
                    ) files += file
                }
            }
        }
        files.sortedByDescending { it.lastModified() }
    }.getOrDefault(emptyList())

    /** Never advertise a directory name unless its bounded, valid payload claims that identity. */
    fun recentIds(limit: Int): List<String> {
        if (limit <= 0) return emptyList()
        return archiveFiles().asSequence()
            .take(MAX_SCAN_FILES)
            .mapNotNull { file -> read(file, file.parentFile!!.name)?.runId }
            .take(limit)
            .toList()
    }

    /**
     * Delete only old safe archive files, never run directories or artifacts.
     * Revalidation reduces TOCTOU exposure, but cannot defeat malicious concurrent ancestor renames
     * without descriptor-relative secure directory operations (not guaranteed on Android).
     */
    fun prune(keep: Int) {
        if (keep <= 0) return
        archiveFiles().drop(keep).forEach { candidate ->
            runCatching {
                val checked = ownFile(candidate.parentFile!!.name) ?: return@runCatching
                if (checked != candidate ||
                    !Files.isDirectory(checked.parentFile!!.toPath(), NOFOLLOW_LINKS) ||
                    !Files.isRegularFile(checked.toPath(), NOFOLLOW_LINKS)
                ) return@runCatching
                // deleteIfExists unlinks a final component rather than following a file symlink.
                Files.deleteIfExists(checked.toPath())
            }
        }
    }

    /** Temp is in the same directory: rename replaces atomically, never truncating the old archive. */
    fun write(snapshot: SubagentResumeArchive.Snapshot) {
        val file = ownFile(snapshot.runId) ?: error("Unsafe resume run id or archive path")
        val bytes = SubagentResumeArchive.toJson(snapshot).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_ARCHIVE_BYTES) { "Resume archive exceeds size limit" }
        val dir = file.parentFile!!
        check(dir.isDirectory || dir.mkdirs()) { "Cannot create resume directory" }
        val temp = File.createTempFile(".resume-", ".tmp", dir)
        try {
            FileOutputStream(temp).use { out -> out.write(bytes); out.fd.sync() }
            check(temp.renameTo(file)) { "Cannot atomically replace resume archive" }
        } finally {
            temp.delete()
        }
    }
}

package com.openminis.app.artifacts

import java.io.File
import java.nio.file.Files

/** Bounded preview/apply for content-addressed artifact blobs. */
class ArtifactBlobGarbageCollector(
    private val root: File,
    private val minAgeMillis: Long = MIN_AGE_MILLIS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    data class Candidate(val path: File, val sha256: String, val bytes: Long, val modified: Long)
    data class Preview(
        val candidates: List<Candidate>,
        val partial: Boolean,
        val inspected: Int,
        val totalBytes: Long,
        val minAgeMillis: Long,
    )
    data class ApplyResult(val deleted: List<Candidate>, val skipped: List<Candidate>, val partial: Boolean)

    private val blobsRoot = File(root, "blobs")

    init {
        require(minAgeMillis >= MIN_AGE_MILLIS) { "minimum blob age must be at least 24 hours" }
        require(maxEntries in 1..MAX_ENTRIES_LIMIT) { "invalid scan budget" }
    }

    fun preview(referenced: Set<String>, nowMillis: Long = System.currentTimeMillis()): Preview {
        val candidates = ArrayList<Candidate>()
        var inspected = 0
        var total = 0L
        fun snapshot(partial: Boolean) = Preview(candidates, partial, inspected, total, minAgeMillis)
        if (Files.notExists(blobsRoot.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return snapshot(false)
        val base = canonicalRoot() ?: return snapshot(true)
        // DirectoryStream bounds memory even when a single prefix is enormous.
        // Never approve a partial inventory, including unreadable directories.
        Files.newDirectoryStream(base.toPath()).use { prefixes ->
            for (prefix in prefixes) {
                val dir = prefix.toFile()
                if (!isSafePrefix(dir, base)) continue
                Files.newDirectoryStream(prefix).use { files ->
                    for (path in files) {
                        if (inspected >= maxEntries) return snapshot(true)
                        inspected++
                        val file = path.toFile()
                        if (!isSafeBlob(file, dir, base)) continue
                        val bytes = file.length()
                        total += bytes
                        val modified = file.lastModified()
                        if (file.name !in referenced && modified > 0 && nowMillis - modified >= minAgeMillis) {
                            candidates += Candidate(file, file.name, bytes, modified)
                        }
                    }
                }
            }
        }
        return snapshot(false)
    }

    /** Caller supplies freshly queried references; each path and age is rechecked. */
    fun apply(preview: Preview, referenced: Set<String>, nowMillis: Long = System.currentTimeMillis()): ApplyResult {
        if (preview.partial || preview.minAgeMillis != minAgeMillis) return ApplyResult(emptyList(), preview.candidates, partial = true)
        val rootCanonical = canonicalRoot() ?: return ApplyResult(emptyList(), preview.candidates, partial = false)
        val deleted = ArrayList<Candidate>()
        val skipped = ArrayList<Candidate>()
        for (candidate in preview.candidates) {
            val file = candidate.path
            val unchanged = candidate.sha256 == file.name && isSafeBlob(file, file.parentFile, rootCanonical) &&
                file.length() == candidate.bytes && candidate.modified > 0 && file.lastModified() == candidate.modified &&
                nowMillis - candidate.modified >= minAgeMillis
            if (unchanged && candidate.sha256 !in referenced && file.delete()) deleted += candidate
            else skipped += candidate
        }
        return ApplyResult(deleted, skipped, partial = false)
    }

    private fun canonicalRoot(): File? {
        if (Files.isSymbolicLink(root.toPath()) || Files.isSymbolicLink(blobsRoot.toPath())) return null
        return blobsRoot.canonicalFile.takeIf { it.isDirectory && it.parentFile == root.canonicalFile }
    }

    private fun isSafePrefix(dir: File, root: File): Boolean =
        dir.name.matches(PREFIX) && !Files.isSymbolicLink(dir.toPath()) &&
            dir.isDirectory && runCatching { dir.canonicalFile.parentFile == root }.getOrDefault(false)

    private fun isSafeBlob(file: File, parent: File?, root: File): Boolean {
        if (parent == null || parent.parentFile != root || !isSafePrefix(parent, root)) return false
        if (!file.name.matches(SHA) || file.name.substring(0, 2) != parent.name) return false
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile) return false
        return runCatching {
            val canonical = file.canonicalFile
            canonical.parentFile == parent.canonicalFile && canonical.parentFile?.parentFile == root
        }.getOrDefault(false)
    }

    companion object {
        const val MIN_AGE_MILLIS = 24L * 60 * 60 * 1000
        const val DEFAULT_MAX_ENTRIES = 10_000
        const val MAX_ENTRIES_LIMIT = 100_000
        private val PREFIX = Regex("[0-9a-f]{2}")
        private val SHA = Regex("[0-9a-f]{64}")
    }
}

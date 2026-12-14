package com.openminis.app.artifacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ArtifactBlobGarbageCollectorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val now = 10_000_000_000L
    private val age = ArtifactBlobGarbageCollector.MIN_AGE_MILLIS

    private fun blob(root: File, text: String): Pair<File, String> {
        val bytes = text.toByteArray()
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val path = File(File(File(root, "blobs"), sha.take(2)), sha)
        path.parentFile!!.mkdirs()
        path.writeBytes(bytes)
        path.setLastModified(now - age - 1)
        return path to sha
    }

    @Test fun `preview only returns old unreferenced blobs from canonical layout`() {
        val root = tmp.newFolder("artifacts")
        val (orphan, orphanSha) = blob(root, "orphan")
        val (used, usedSha) = blob(root, "used")
        val preview = ArtifactBlobGarbageCollector(root).preview(setOf(usedSha), now)
        assertEquals(listOf(orphanSha), preview.candidates.map { it.sha256 })
        assertEquals(orphan.length() + used.length(), preview.totalBytes)
        assertTrue(used.exists())
    }

    @Test fun `apply rechecks references and preserves fresh blobs`() {
        val root = tmp.newFolder("artifacts")
        val (orphan, orphanSha) = blob(root, "orphan")
        val preview = ArtifactBlobGarbageCollector(root).preview(emptySet(), now)
        val skipped = ArtifactBlobGarbageCollector(root).apply(preview, setOf(orphanSha), now)
        assertTrue(orphan.exists())
        assertEquals(1, skipped.skipped.size)

        val (fresh, freshSha) = blob(root, "fresh")
        fresh.setLastModified(now)
        val freshPreview = ArtifactBlobGarbageCollector(root).preview(emptySet(), now)
        assertTrue(freshPreview.candidates.none { it.sha256 == freshSha })
        assertTrue(fresh.exists())
    }

    @Test fun `partial preview is never applied and malformed entries are ignored`() {
        val root = tmp.newFolder("artifacts")
        blob(root, "a"); blob(root, "b")
        val unsafeDir = File(File(root, "blobs"), "../escape")
        unsafeDir.mkdirs()
        val preview = ArtifactBlobGarbageCollector(root, maxEntries = 1).preview(emptySet(), now)
        assertTrue(preview.partial)
        val result = ArtifactBlobGarbageCollector(root, maxEntries = 1).apply(preview, emptySet(), now)
        assertTrue(result.deleted.isEmpty())
        assertTrue(result.skipped.isNotEmpty())
    }

    @Test fun `old orphan removal does not fool an existing dedup store`() {
        val root = tmp.newFolder("gc")
        val store = ArtifactBlobStore(root)
        val (file, sha) = blob(root, "aged")
        assertTrue(store.has(sha))
        val gc = ArtifactBlobGarbageCollector(root)
        assertTrue(ArtifactBlobGarbageCollector(root, age * 7).preview(emptySet(), now).candidates.isEmpty())
        assertEquals(1, gc.apply(gc.preview(emptySet(), now), emptySet(), now).deleted.size)
        assertFalse(file.exists())
        assertFalse(store.has(sha))
        assertTrue(store.store("aged".toByteArray()) is ArtifactBlobStore.Outcome.Stored)
    }

    @Test fun `modified old file and mismatched identity are skipped`() {
        val root = tmp.newFolder("change")
        val (file, _) = blob(root, "keep")
        val gc = ArtifactBlobGarbageCollector(root)
        val preview = gc.preview(emptySet(), now)
        val changed = preview.candidates.single().copy(sha256 = "0".repeat(64))
        assertEquals(1, gc.apply(preview.copy(candidates = listOf(changed)), emptySet(), now).skipped.size)
        file.setLastModified(now - age - 10_000)
        assertEquals(1, gc.apply(preview, emptySet(), now).skipped.size)
        assertTrue(file.exists())
    }

    @Test fun `symlinked blob root cannot redirect a pending cleanup`() {
        val root = tmp.newFolder("root")
        val (file, _) = blob(root, "keep")
        val gc = ArtifactBlobGarbageCollector(root)
        val preview = gc.preview(emptySet(), now)
        val blobs = File(root, "blobs")
        val other = File(tmp.root, "moved")
        assertTrue(blobs.renameTo(other))
        Files.createSymbolicLink(blobs.toPath(), other.toPath())
        assertTrue(gc.preview(emptySet(), now).partial)
        assertTrue(gc.apply(preview, emptySet(), now).deleted.isEmpty())
        assertTrue(file.exists())
    }

    @Test fun `symlink prefixes and files are never candidates`() {
        val root = tmp.newFolder("artifacts")
        val outside = tmp.newFolder("outside")
        val sha = "aa" + "0".repeat(62)
        val target = File(outside, sha).apply { writeText("keep") }
        Files.createSymbolicLink(File(File(root, "blobs"), "aa").apply { parentFile!!.mkdirs() }.toPath(), outside.toPath())
        val preview = ArtifactBlobGarbageCollector(root).preview(emptySet(), now)
        assertTrue(preview.candidates.isEmpty())
        assertTrue(target.exists())
    }
}

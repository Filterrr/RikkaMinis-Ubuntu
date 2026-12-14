package com.openminis.app.backup

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class RestoreInspectionTest {
    @Test fun legacyNestedManifestIsNotMistakenForAnUnlistedPayload() {
        val root = Files.createTempDirectory("nested").toFile()
        try {
            val data = File(root, "data/memory").apply { mkdirs() }
            val nested = File(data, "manifest.json").apply { writeText("legacy") }
            val payload = File(data, "known").apply { writeText("checked") }
            val declared = mapOf("data/memory/known" to BackupBlobStore.sha256OfFile(payload))
            val reader = BackupPackageReader(root)
            assertTrue(reader.verifyIntegrity(BackupManifest(integrity = declared)).isEmpty())
            val newManifest = BackupManifest(integrity = declared +
                ("data/memory/manifest.json" to BackupBlobStore.sha256OfFile(nested)))
            nested.writeText("changed")
            assertEquals(listOf("data/memory/manifest.json"), reader.verifyIntegrity(newManifest))
            File(data, "extra").writeText("not listed")
            assertEquals(listOf("data/memory/extra"), reader.verifyIntegrity(BackupManifest(integrity = declared)))
            assertTrue(reader.verifyIntegrity(BackupManifest()).isNotEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun sameFileMapperPreviewsWithoutWritesThenChecksRestoredContent() {
        val root = Files.createTempDirectory("restore").toFile()
        try {
            val dest = File(root, "out")
            val blob = File(root, "payload").apply { writeText("abc") }
            val sha = BackupBlobStore.sha256OfFile(blob)
            val stored = File(root, "blobs/${sha.take(2)}/$sha")
            blob.copyTo(stored)
            val cat = BackupCategory.SHARED_FILES
            val index = listOf(BackupFileIndexEntry.file("shared/a", 3, sha, cat),
                BackupFileIndexEntry.directory("shared/dir", cat),
                BackupFileIndexEntry.sizeSkipped("shared/large", 42, cat))
            fun run(section: RestoreReview.Section?) = BackupRestoreFiles.restore(root, index, cat, dest, section) {
                File(dest, it.removePrefix("shared/"))
            }
            val preview = RestoreReview.Section()
            assertEquals(0, run(preview).written)
            assertFalse(dest.exists())
            assertEquals(1, preview.count(RestoreReview.Action.ADD))
            assertEquals(1, preview.count(RestoreReview.Action.UNAVAILABLE))
            assertEquals(1, run(null).verified)
            val second = RestoreReview.Section()
            run(second)
            assertEquals(1, second.count(RestoreReview.Action.OVERWRITE))
            assertEquals("abc", File(dest, "a").readText())
            stored.writeText("bad")
            assertEquals(1, run(null).failed)
        } finally { root.deleteRecursively() }
    }
}

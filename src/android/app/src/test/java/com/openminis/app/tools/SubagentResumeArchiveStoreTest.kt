package com.openminis.app.tools

import com.openminis.app.ProductionSources
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class SubagentResumeArchiveStoreTest {
    private fun snapshot(id: String, workspace: String = "/shared/A") = SubagentResumeArchive.Snapshot(
        runId = id, skillId = "skill", skillName = "skill", status = "FAILED", error = "error-$id",
        turns = 2, maxTurns = 3, report = "partial-$id", artifacts = listOf("$workspace/$id.txt"), workspaceDir = workspace,
    )
    private fun withStore(block: (File, SubagentResumeArchiveStore) -> Unit) {
        val root = Files.createTempDirectory("resume-store-").toFile()
        try { block(root, SubagentResumeArchiveStore(root)) } finally { root.deleteRecursively() }
    }
    private fun archive(root: File, dir: String, snapshot: SubagentResumeArchive.Snapshot) {
        File(root, "$dir/resume.json").apply { parentFile!!.mkdirs(); writeText(SubagentResumeArchive.toJson(snapshot)) }
    }

    @Test fun `A B C and fork keep independent identities with shared artifact workspace`() = withStore { root, store ->
        for (id in listOf("A", "B", "C", "fork")) store.write(snapshot(id))
        for (id in listOf("A", "B", "C", "fork")) {
            assertEquals(snapshot(id), store.load(id))
            assertTrue(File(root, "$id/resume.json").isFile)
        }
        assertEquals(4, root.listFiles()!!.size)
    }

    @Test fun `mismatched own is rejected and valid legacy archive still found`() = withStore { root, store ->
        archive(root, "A", snapshot("B"))
        assertNull(store.load("A"))
        archive(root, "legacy", snapshot("A"))
        assertEquals(snapshot("A"), store.load("A"))
        // An identity-matching own record has priority over legacy.
        store.write(snapshot("A", "/new"))
        assertEquals("/new", store.load("A")!!.workspaceDir)
    }

    @Test fun `corrupt own and oversize legacy are absent without breaking valid fallback`() = withStore { root, store ->
        File(root, "A/resume.json").apply { parentFile!!.mkdirs(); writeText("{bad") }
        File(root, "big/resume.json").apply {
            parentFile!!.mkdirs()
            writeText(" ".repeat(SubagentResumeArchiveStore.MAX_ARCHIVE_BYTES + 1))
        }
        assertNull(store.load("A"))
        archive(root, "valid", snapshot("A"))
        assertEquals("A", store.load("A")!!.runId)
        archive(root, "valid", snapshot("other"))
        assertNull(store.load("A"))
    }

    @Test fun `unsafe ids and symlink aliases cannot read or overwrite other archives`() = withStore { root, store ->
        store.write(snapshot("B"))
        for (id in listOf("", "..", "../B", "/tmp/B", "A/B", "A\\B")) {
            assertNull(store.load(id))
            assertTrue(runCatching { store.write(snapshot(id)) }.isFailure)
        }
        Files.createSymbolicLink(File(root, "alias").toPath(), File(root, "B").toPath())
        assertNull(store.load("alias"))
        assertTrue(runCatching { store.write(snapshot("alias")) }.isFailure)
        File(root, "C").mkdirs()
        Files.createSymbolicLink(File(root, "C/resume.json").toPath(), File(root, "B/resume.json").toPath())
        assertTrue(runCatching { store.write(snapshot("C")) }.isFailure)
        assertEquals(snapshot("B"), store.load("B"))
    }

    @Test fun `atomic replacement leaves no temp and oversized write preserves prior archive`() = withStore { root, store ->
        store.write(snapshot("A"))
        store.write(snapshot("A", "/updated"))
        val previous = store.load("A")
        assertEquals("/updated", previous!!.workspaceDir)
        assertTrue(runCatching {
            store.write(snapshot("A").copy(error = "x".repeat(SubagentResumeArchiveStore.MAX_ARCHIVE_BYTES)))
        }.isFailure)
        assertEquals(previous, store.load("A"))
        assertEquals(listOf("resume.json"), File(root, "A").listFiles()!!.map { it.name })
    }

    @Test fun `prune ignores directory alias to outside even when outside archive is oldest`() = withStore { root, store ->
        val outside = Files.createTempDirectory("resume-outside-").toFile()
        try {
            val victim = File(outside, "resume.json").apply {
                writeText(SubagentResumeArchive.toJson(snapshot("alias")))
                setLastModified(1000L)
            }
            Files.createSymbolicLink(File(root, "alias").toPath(), outside.toPath())
            store.write(snapshot("valid"))
            File(root, "valid/resume.json").setLastModified(2000L)
            store.prune(keep = 1)
            assertTrue("must not delete outside resume.json through a directory alias", victim.isFile)
            assertTrue(File(root, "valid/resume.json").isFile)
            assertEquals(listOf("valid"), store.recentIds(10))
        } finally { outside.deleteRecursively() }
    }

    @Test fun `normal prune removes only old archives and preserves all artifact directories`() = withStore { root, store ->
        for ((index, id) in listOf("old", "middle", "newest").withIndex()) {
            store.write(snapshot(id))
            File(root, "$id/resume.json").setLastModified((index + 1) * 1000L)
            File(root, "$id/deliverable.txt").writeText("artifact-$id")
        }
        assertEquals(listOf("newest", "middle", "old"), store.recentIds(10))
        store.prune(keep = 1)
        assertFalse(File(root, "old/resume.json").exists())
        assertFalse(File(root, "middle/resume.json").exists())
        assertTrue(File(root, "newest/resume.json").isFile)
        for (id in listOf("old", "middle", "newest")) {
            assertTrue(File(root, id).isDirectory)
            assertEquals("artifact-$id", File(root, "$id/deliverable.txt").readText())
        }
        assertEquals(listOf("newest"), store.recentIds(10))
    }

    @Test fun `file symlink is excluded from pruning and recent ids without touching target`() = withStore { root, store ->
        val outside = Files.createTempDirectory("resume-file-outside-").toFile()
        try {
            val victim = File(outside, "resume.json").apply {
                writeText(SubagentResumeArchive.toJson(snapshot("linked")))
                setLastModified(1000L)
            }
            File(root, "linked").mkdirs()
            val link = File(root, "linked/resume.json").toPath()
            Files.createSymbolicLink(link, victim.toPath())
            store.write(snapshot("valid"))
            File(root, "valid/resume.json").setLastModified(2000L)
            store.prune(keep = 1)
            assertTrue(victim.isFile)
            assertTrue("excluded symlink must not itself be pruned", Files.isSymbolicLink(link))
            assertNull(store.load("linked"))
            assertEquals(listOf("valid"), store.recentIds(10))
        } finally { outside.deleteRecursively() }
    }

    @Test fun `recent ids skip aliases mismatches corrupt and oversized archives`() = withStore { root, store ->
        store.write(snapshot("valid"))
        store.write(snapshot("second"))
        File(root, "valid/resume.json").setLastModified(2000L)
        File(root, "second/resume.json").setLastModified(1000L)
        Files.createSymbolicLink(File(root, "alias").toPath(), File(root, "valid").toPath())
        archive(root, "wrong", snapshot("different"))
        File(root, "broken/resume.json").apply { parentFile!!.mkdirs(); writeText("{bad") }
        File(root, "big/resume.json").apply {
            parentFile!!.mkdirs()
            writeText(" ".repeat(SubagentResumeArchiveStore.MAX_ARCHIVE_BYTES + 1))
        }
        assertEquals(listOf("valid", "second"), store.recentIds(10))
        assertEquals(listOf("valid"), store.recentIds(1))
        assertTrue(store.recentIds(0).isEmpty())
        assertTrue(store.recentIds(-1).isEmpty())
    }

    @Test fun `runner persists identity store while retaining actual workspace and file-only pruning`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("resumeArchiveStore()?.load(runId)"))
        assertTrue(runner.contains("store.write(\n"))
        assertTrue(runner.contains("check(runId == s.id)"))
        assertTrue(runner.contains("workspaceDir = s.workspaceDir.ifBlank { SubagentSkill.artifactsDirFor(s.id) }"))
        assertFalse(runner.contains("resumeArchiveFile(runId, s.workspaceDir)"))
        assertTrue(runner.contains("resumeArchiveStore()?.recentIds(limit).orEmpty()"))
        assertTrue(runner.contains("resumeArchiveStore()?.prune(keep = SubagentResumeArchive.MAX_ARCHIVES)"))
        assertFalse(runner.contains("private fun pruneResumeArchives"))
        val store = ProductionSources.read("tools/SubagentResumeArchiveStore.kt")
        assertTrue(store.contains("Files.deleteIfExists(checked.toPath())"))
        assertFalse(store.contains("deleteRecursively"))
    }
}

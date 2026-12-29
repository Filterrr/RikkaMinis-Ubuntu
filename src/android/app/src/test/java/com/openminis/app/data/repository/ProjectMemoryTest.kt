package com.openminis.app.data.repository

import com.openminis.app.conversation.ProjectMemorySpace
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProjectMemoryTest {
    private val root = Files.createTempDirectory("scope-test").toFile()
    private val base = MemoryRepository(root.resolve("legacy"))
    private val day = "2026-12-27.md"
    private fun <T> project(id: String, action: (MemoryRepository) -> T) =
        ProjectMemorySpace.access(root, id) { action(base.inProject(it)) }
    @After fun cleanup() { root.deleteRecursively() }
    @Test fun sameProjectSharesButNeverFallsBack() {
        base.saveFile(day, "legacytext")
        project("A") { it.saveFile(day, "alphaentry") }
        assertEquals("alphaentry", project("A") { it.readFile(day) })
        assertFalse(project("B") { it.getMemory("", "all") }.contains("alphaentry"))
        assertFalse(project("A") { it.getMemory("", "all") }.contains("legacytext"))
        assertEquals("legacytext", base.readFile(day))
    }
    @Test fun sharedSettingsOnlyInAll() {
        base.saveFile("GLOBAL.md", "sharedconfig")
        assertTrue(project("A") { it.getMemory("", "all") }.contains("sharedconfig"))
        assertFalse(project("A") { it.getMemory("", "daily") }.contains("sharedconfig"))
    }
    @Test fun summaryIsLocalNotRawSearch() {
        project("A") { it.memoryDirectory().resolve("MEMORY-ROLLUP.md").writeText("summaryonly") }
        assertTrue(project("A") { it.loadRollupFragment() }.orEmpty().contains("summaryonly"))
        assertNull(project("B") { it.loadRollupFragment() })
        assertFalse(project("A") { it.getMemory("", "all") }.contains("summaryonly"))
    }
    @Test fun staleSheetCannotOverwriteAnotherAppend() {
        project("A") { repo ->
            repo.saveFile(day, "initial")
            assertTrue(repo.saveIfUnchanged(day, "initial", "later"))
            assertFalse(repo.saveIfUnchanged(day, "initial", "oops"))
            assertEquals("later", repo.readFile(day))
        }
    }
    @Test fun failedRetireReopensTheOldPartition() = runBlocking {
        project("甲") { it.saveFile(day, "kept") }
        val result = runCatching { ProjectMemorySpace.retire(root, "甲") { error("store failed") } }
        assertTrue(result.isFailure)
        assertEquals("kept", project("甲") { it.readFile(day) })
    }
    @Test fun retiredDirectoryRejectsLateWork() = runBlocking {
        val dir = project("A") { it.memoryDirectory() }
        project("B") { it.saveFile(day, "safe") }
        ProjectMemorySpace.retire(root, "A") { check(runCatching { project("A") { } }.isFailure) }
        assertFalse(dir.exists())
        assertTrue(runCatching { project("A") { } }.isFailure)
        assertEquals("safe", project("B") { it.readFile(day) })
    }
    @Test fun failedCleanupCanRetryWithoutReopeningThePartition() = runBlocking {
        val dir = project("A") { it.saveFile(day, "kept"); it.memoryDirectory() }
        var finishCalls = 0
        val result = runCatching {
            ProjectMemorySpace.retire(root, "A", purgeLessons = { error("Room temporarily unavailable") },
                finish = { finishCalls++ }) { }
        }
        assertTrue(result.isFailure)
        assertEquals(0, finishCalls)
        assertTrue(dir.exists())
        assertTrue(runCatching { project("A") { } }.isFailure)
        ProjectMemorySpace.retire(root, "A", finish = { finishCalls++ }) { }
        assertEquals(1, finishCalls)
        assertFalse(dir.exists())
        assertTrue(runCatching { project("A") { } }.isFailure)
    }
    @Test fun invalidIdsAndRelativeNamesAreNotPaths() {
        for (id in listOf("", "..", "../A", " A", "a".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) { project(id) { } }
        }
        assertThrows(IllegalArgumentException::class.java) { base.readFile("../GLOBAL.md") }
    }
}

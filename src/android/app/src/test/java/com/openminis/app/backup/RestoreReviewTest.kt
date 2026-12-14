package com.openminis.app.backup

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import com.openminis.app.backup.RestoreReview.Action

class RestoreReviewTest {
    @Test fun planMustMatchSelectionAndIntegrity() {
        val review = RestoreReview(mapOf("chats" to RestoreReview.Section()))
        assertTrue(RestoreReview.allowed(emptyList(), setOf("chats"), review))
        assertFalse(RestoreReview.allowed(listOf("missing"), setOf("chats"), review))
        assertFalse(RestoreReview.allowed(emptyList(), setOf("skills"), review))
        assertFalse(RestoreReview.allowed(emptyList(), emptySet(), RestoreReview(emptyMap())))
        assertFalse(RestoreReview.allowed(emptyList(), setOf("chats"), null))
    }

    @Test fun examplesStayBoundedEvenForLargeSections() {
        val section = RestoreReview.Section()
        repeat(1000) { section.applyRow(true, "$it\n" + "x".repeat(100)) }
        section.applyRow(false, "existing")
        section.record(Action.CONFLICT, "local")
        section.record(Action.UNAVAILABLE, amount = 2)
        section.record(Action.UNKNOWN, amount = 500)
        assertEquals(listOf(1000, 1, 1, 2, 500), Action.entries.map(section::count))
        assertEquals(3, section.samples(Action.ADD).size)
        assertTrue(section.samples(Action.ADD).all { it.length <= 64 && '\n' !in it })
    }

    @Test fun filePreviewDoesNotCreateOrOverwrite() {
        val dir = java.nio.file.Files.createTempDirectory("review").toFile()
        try {
            val section = RestoreReview.Section()
            val old = File(dir, "old").apply { writeText("before") }
            val missing = File(dir, "new")
            section.file(old, "old")
            section.file(missing, "new")
            section.file(dir, "directory")
            assertEquals(1, section.count(Action.ADD))
            assertEquals(1, section.count(Action.OVERWRITE))
            assertEquals(1, section.count(Action.UNAVAILABLE))
            assertFalse(missing.exists())
            assertTrue(RestoreReview.matches(old, "before") { it.readText() })
            assertFalse(RestoreReview.matches(old, "different") { it.readText() })
            assertFalse(RestoreReview.matches(old, "before") { error("unreadable") })
            assertFalse(RestoreReview.matches(missing, "before") { "before" })
        } finally { dir.deleteRecursively() }
    }

    @Test fun freeTextIsNotAPortableProviderId() {
        val id = "714c407e-dc67-4031-9736-fffe86905cca"
        assertEquals(id, RestoreReview.providerId(id) { error("unexpected") })
        assertEquals(id, RestoreReview.providerId("not a portable id") { id })
    }
}

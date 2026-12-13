package com.openminis.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerProjectFilterTest {
    private data class Session(val id: String, val projectId: String?, val messages: Int = 0)
    private val projects = listOf(
        DrawerProjectRow("p-empty", "New project", "No conversations yet", 0),
        DrawerProjectRow("p-work", "Work", "Android releases", 2),
        DrawerProjectRow("p-same-name", "Work", null, 1),
    )

    @Test fun `empty projects remain visible even when no sessions exist`() {
        assertSame(projects, DrawerProjectFilter.apply(projects, ""))
        assertEquals(listOf("p-empty", "p-work", "p-same-name"),
            DrawerProjectFilter.apply(projects, " ").map { it.id })
    }

    @Test fun `counts include filed empty sessions but exclude null and blank project ids`() {
        val sessions = listOf(
            Session("empty-member", "p-work"),
            Session("member", "p-work", 10),
            Session("other", "p-same-name"),
            Session("loose", null, 5),
            Session("invalid", "  "),
        )
        assertEquals(mapOf("p-work" to 2, "p-same-name" to 1),
            DrawerProjectFilter.sessionCounts(sessions) { it.projectId })
    }

    @Test fun `no sessions produces zero counts without hiding projects`() {
        assertTrue(DrawerProjectFilter.sessionCounts(emptyList<Session>()) { it.projectId }.isEmpty())
        assertEquals(0, projects.first().sessionCount)
        assertEquals(3, DrawerProjectFilter.apply(projects, "").size)
    }

    @Test fun `project names match without case sensitivity and preserve same name ids`() {
        assertEquals(listOf("p-work", "p-same-name"),
            DrawerProjectFilter.apply(projects, "  wOrK ").map { it.id })
    }

    @Test fun `project description matches even with zero sessions`() {
        assertEquals(listOf("p-empty"), DrawerProjectFilter.apply(projects, "conversations").map { it.id })
        assertEquals(listOf("p-work"), DrawerProjectFilter.apply(projects, "android").map { it.id })
    }

    @Test fun `matching member content returns the project instead of flattening its sessions`() {
        assertEquals(listOf("p-same-name"),
            DrawerProjectFilter.apply(projects, "needle in a chat", setOf("p-same-name")).map { it.id })
    }

    @Test fun `metadata and member matches form a stable union without duplicates`() {
        assertEquals(listOf("p-work", "p-same-name"),
            DrawerProjectFilter.apply(projects, "Android", setOf("p-work", "p-same-name")).map { it.id })
    }

    @Test fun `matching orphaned or archived session cannot resurrect an absent project`() {
        assertTrue(DrawerProjectFilter.apply(projects, "unrelated", setOf("archived", "deleted")).isEmpty())
        assertTrue(DrawerProjectFilter.apply(emptyList(), "", setOf("p-work")).isEmpty())
    }

    @Test fun `unknown query gives a real empty project result`() {
        assertTrue(DrawerProjectFilter.apply(projects, "missing").isEmpty())
    }

    @Test fun `inline selection shows only exact project members including empty roots`() {
        val roots = listOf(Session("a", "p-work"), Session("other", "p-same-name", 9), Session("b", "p-work", 1), Session("loose", null))
        assertEquals(listOf("a", "b"), DrawerProjectFilter.members(roots, "p-work") { it.projectId }.map { it.id })
        assertEquals(listOf("other"), DrawerProjectFilter.members(roots, "p-same-name") { it.projectId }.map { it.id })
    }

    @Test fun `no selected project never expands to all root sessions`() {
        val roots = listOf(Session("a", "p-work"), Session("loose", null), Session("invalid", ""))
        for (selected in listOf(null, "", " ", "missing")) {
            assertTrue(DrawerProjectFilter.members(roots, selected) { it.projectId }.isEmpty())
        }
    }

    @Test fun `empty inline project stays empty instead of falling back to other members`() {
        val roots = listOf(Session("a", "p-work", 3), Session("b", "p-same-name", 4))
        assertTrue(DrawerProjectFilter.members(roots, "p-empty") { it.projectId }.isEmpty())
    }

    @Test fun `moving a session between projects updates the next inline projection`() {
        val before = listOf(Session("a", "p-work"), Session("b", "p-same-name"))
        val after = before.map { if (it.id == "a") it.copy(projectId = "p-same-name") else it }
        assertEquals(1, DrawerProjectFilter.members(before, "p-work") { it.projectId }.size)
        assertTrue(DrawerProjectFilter.members(after, "p-work") { it.projectId }.isEmpty())
        assertEquals(listOf("a", "b"), DrawerProjectFilter.members(after, "p-same-name") { it.projectId }.map { it.id })
    }

    @Test fun `inline projection preserves incoming order and exact ids`() {
        val roots = listOf(Session("z", "p"), Session("a", "P"), Session("b", "p-extra"), Session("m", "p"))
        assertEquals(listOf("z", "m"), DrawerProjectFilter.members(roots, "p") { it.projectId }.map { it.id })
    }

    @Test fun `deleting last project member yields empty inline collection`() {
        val roots = listOf(Session("a", "p-work"))
        assertEquals(1, DrawerProjectFilter.members(roots, "p-work") { it.projectId }.size)
        assertTrue(DrawerProjectFilter.members(roots.filterNot { it.id == "a" }, "p-work") { it.projectId }.isEmpty())
    }
}

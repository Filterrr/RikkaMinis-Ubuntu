package com.openminis.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerSessionFilterTest {
    private data class Session(
        val id: String,
        val projectId: String? = null,
        val updatedAt: Long = 0L,
        val title: String = id,
        val pinnedAt: Long? = null,
        val messageCount: Int = 1,
    )

    private val now = DrawerSessionFilter.RECENT_WINDOW_MILLIS * 3
    private val boundary = now - DrawerSessionFilter.RECENT_WINDOW_MILLIS

    private fun apply(sessions: List<Session>, filter: DrawerFilter, at: Long = now) =
        DrawerSessionFilter.apply(sessions, filter, at, Session::projectId, Session::updatedAt)

    @Test fun `only the three confirmed options exist`() {
        assertEquals(listOf("ALL", "PROJECT", "RECENT"), DrawerFilter.values().map { it.name })
        assertEquals(604_800_000L, DrawerSessionFilter.RECENT_WINDOW_MILLIS)
    }

    @Test fun `all preserves the input and never reads selectors`() {
        val sessions = listOf(Session("third"), Session("first"), Session("second"))
        val result = DrawerSessionFilter.apply(sessions, DrawerFilter.ALL, now,
            { error("ALL must not inspect project") }, { error("ALL must not inspect time") })
        assertSame(sessions, result)
    }

    @Test fun `all matches even absent project and old timestamps`() {
        assertTrue(DrawerSessionFilter.matches(DrawerFilter.ALL, null, -1L, now))
    }

    @Test fun `project rejects null empty and whitespace identifiers`() {
        for (project in listOf(null, "", " ", "\t\n")) {
            assertFalse("project=$project",
                DrawerSessionFilter.matches(DrawerFilter.PROJECT, project, now, now))
        }
    }

    @Test fun `project accepts nonblank identifiers regardless of timestamp`() {
        for (project in listOf("project-a", "  project-a  ")) {
            assertTrue(DrawerSessionFilter.matches(DrawerFilter.PROJECT, project, 0L, now))
        }
    }

    @Test fun `recent includes the exact seven day boundary`() {
        assertTrue(DrawerSessionFilter.matches(DrawerFilter.RECENT, null, boundary, now))
        assertFalse(DrawerSessionFilter.matches(DrawerFilter.RECENT, "p", boundary - 1, now))
    }

    @Test fun `recent includes now and future timestamps`() {
        for (updated in listOf(boundary + 1, now, now + 1, Long.MAX_VALUE)) {
            assertTrue(DrawerSessionFilter.matches(DrawerFilter.RECENT, null, updated, now))
        }
    }

    @Test fun `recent clamps the lower boundary to epoch zero`() {
        for (at in listOf(0L, 1L, DrawerSessionFilter.RECENT_WINDOW_MILLIS)) {
            assertTrue(DrawerSessionFilter.matches(DrawerFilter.RECENT, null, 0L, at))
            assertFalse(DrawerSessionFilter.matches(DrawerFilter.RECENT, null, -1L, at))
        }
    }

    @Test fun `both filters preserve order and do not mutate the input`() {
        val sessions = listOf(Session("z", "p", now), Session("old", null, 1L),
            Session("a", "p", boundary), Session("m", " ", now))
        val snapshot = sessions.toList()
        assertEquals(listOf("z", "a"), apply(sessions, DrawerFilter.PROJECT).map { it.id })
        assertEquals(listOf("z", "a", "m"), apply(sessions, DrawerFilter.RECENT).map { it.id })
        assertEquals(snapshot, sessions)
    }

    @Test fun `zero matching projects remains empty rather than falling back to all`() {
        val sessions = listOf(Session("no-project"), Session("blank-project", " "))
        assertTrue(apply(sessions, DrawerFilter.PROJECT).isEmpty())
        assertEquals(2, apply(sessions, DrawerFilter.ALL).size)
    }

    @Test fun `empty input is valid for every filter`() {
        for (filter in DrawerFilter.values()) assertTrue(apply(emptyList(), filter).isEmpty())
    }

    @Test fun `query results and filters intersect without restoring excluded sessions`() {
        val sessions = listOf(Session("a", "p", now, "Needle"),
            Session("b", null, now, "needle"), Session("c", "p", now, "other"),
            Session("d", "p", 0L, "needle"))
        val queried = sessions.filter { it.title.contains("needle", ignoreCase = true) }
        assertEquals(listOf("a", "d"), apply(queried, DrawerFilter.PROJECT).map { it.id })
        assertEquals(listOf("a", "b"), apply(queried, DrawerFilter.RECENT).map { it.id })
        assertTrue(apply(sessions.filter { it.title == "missing" }, DrawerFilter.ALL).isEmpty())
    }

    @Test fun `visibility remains caller owned before filtering search results`() {
        val sessions = listOf(Session("empty", "p", now, messageCount = 0),
            Session("pinned", "p", now, pinnedAt = 1L, messageCount = 0),
            Session("messages", "p", now, messageCount = 1))
        val visible = sessions.filter { it.pinnedAt != null || it.messageCount > 0 }
        assertEquals(listOf("pinned", "messages"), apply(visible, DrawerFilter.PROJECT).map { it.id })
        // 工具不擅自引入可见性判断。
        assertEquals(3, apply(sessions, DrawerFilter.PROJECT).size)
    }
}

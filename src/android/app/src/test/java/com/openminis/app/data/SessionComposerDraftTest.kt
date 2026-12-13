package com.openminis.app.data

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/** Execute the same migration/update/cleanup SQL Room uses against real SQLite. */
class SessionComposerDraftTest {
    private lateinit var db: Connection

    @Before fun open() {
        Class.forName("org.sqlite.JDBC")
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use {
            it.execute("CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT, updated_at INTEGER NOT NULL)")
            it.execute("CREATE TABLE messages (id TEXT PRIMARY KEY, session_id TEXT, parts_json TEXT)")
            it.execute("INSERT INTO sessions VALUES ('legacy', 'old title', 1)")
            it.execute(SessionComposerDraft.ADD_COLUMN)
        }
    }

    @After fun close() = db.close()

    private fun insert(id: String, body: String?, updatedAt: Long = 1) {
        db.prepareStatement("INSERT INTO sessions (id, title, updated_at, composer_draft) VALUES (?, ?, ?, ?)").use {
            it.setString(1, id)
            it.setString(2, body?.take(50)?.trim())
            it.setLong(3, updatedAt)
            it.setString(4, body)
            it.executeUpdate()
        }
    }

    private fun body(id: String): String? = db.prepareStatement("SELECT composer_draft FROM sessions WHERE id = ?").use {
        it.setString(1, id)
        it.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
    }

    private fun ids(): Set<String> = db.createStatement().use {
        it.executeQuery("SELECT id FROM sessions").use { rows ->
            buildSet { while (rows.next()) add(rows.getString(1)) }
        }
    }

    private fun update(id: String, text: String) {
        db.prepareStatement(SessionComposerDraft.UPDATE.replace(":text", "?").replace(":id", "?")).use {
            it.setString(1, text)
            it.setString(2, id)
            it.executeUpdate()
        }
    }

    private fun sweep(): Int = db.prepareStatement(
        SessionComposerDraft.DELETE_EMPTY.replace(":activeIds", "?").replace(":staleBefore", "?"),
    ).use {
        it.setString(1, "active")
        it.setLong(2, 100)
        it.executeUpdate()
    }

    private fun dispose(id: String): Int = db.prepareStatement(
        SessionComposerDraft.DELETE_ONE_EMPTY.replace(":id", "?"),
    ).use {
        it.setString(1, id)
        it.setString(2, id)
        it.executeUpdate()
    }

    @Test fun `migration preserves old rows and gives them no draft`() {
        assertEquals(setOf("legacy"), ids())
        assertNull(body("legacy"))
        db.createStatement().use {
            it.executeQuery("SELECT title FROM sessions WHERE id='legacy'").use { rows ->
                assertTrue(rows.next())
                assertEquals("old title", rows.getString(1))
            }
        }
    }

    @Test fun `long unicode body and whitespace round trip independently of title and messages`() {
        val text = "  前言\n" + "保留所有正文🙂\n".repeat(2000) + "尾部不许丢\n  "
        insert("promoted", text)
        assertEquals(text, body("promoted"))
        db.createStatement().use {
            it.executeQuery("SELECT title FROM sessions WHERE id='promoted'").use { rows ->
                assertTrue(rows.next())
                assertEquals(text.take(50).trim(), rows.getString(1))
                assertNotEquals(text, rows.getString(1))
            }
            it.executeQuery("SELECT COUNT(*) FROM messages").use { rows ->
                assertTrue(rows.next())
                assertEquals(0, rows.getInt(1))
            }
        }
        assertTrue(SessionComposerDraft.isVisible(false, 0, body("promoted")))
    }

    @Test fun `startup sweep and exit cleanup preserve unsent body without pinning`() {
        insert("promoted", "正文")
        insert("residue", null)
        insert("cleared", "")
        insert("active", null)
        insert("recent", null, 200)
        insert("sent", null)
        db.createStatement().use { it.execute("INSERT INTO messages VALUES ('m', 'sent', '[]')") }
        assertEquals(0, dispose("promoted"))
        assertEquals(0, dispose("sent"))
        assertEquals(3, sweep()) // legacy residue, normal residue, deliberately cleared draft
        assertEquals(setOf("promoted", "active", "recent", "sent"), ids())
        assertEquals("正文", body("promoted"))
    }

    @Test fun `edit and clear target their own session and never revive the original body`() {
        insert("a", "original A")
        insert("b", "original B")
        update("a", "edited A\n中文🙂  ")
        assertEquals("edited A\n中文🙂  ", body("a"))
        assertEquals("original B", body("b"))
        update("a", "") // the same setInputText clear used by send/manual discard
        assertEquals("", body("a"))
        assertFalse(SessionComposerDraft.isVisible(false, 0, body("a")))
        assertEquals(1, dispose("a"))
        assertEquals("original B", body("b"))
    }

    @Test fun `sent session remains visible after composer clear and normal message is untouched`() {
        insert("sent", "unsent")
        update("sent", "")
        db.createStatement().use { it.execute("INSERT INTO messages VALUES ('m', 'sent', 'actual sent body')") }
        assertTrue(SessionComposerDraft.isVisible(false, 1, body("sent")))
        assertEquals(0, dispose("sent"))
        sweep()
        assertTrue("sent" in ids())
        db.createStatement().use {
            it.executeQuery("SELECT parts_json FROM messages WHERE id='m'").use { rows ->
                assertTrue(rows.next())
                assertEquals("actual sent body", rows.getString(1))
            }
        }
    }

    @Test fun `history keeps messages and pins while hiding empty residue`() {
        assertFalse(SessionComposerDraft.isVisible(false, 0, null))
        assertFalse(SessionComposerDraft.isVisible(false, 0, ""))
        assertFalse(SessionComposerDraft.isVisible(false, 0, " \n "))
        assertTrue(SessionComposerDraft.isVisible(true, 0, null))
        assertTrue(SessionComposerDraft.isVisible(false, 2, null))
        assertTrue(SessionComposerDraft.isVisible(false, 0, "draft"))
    }
}

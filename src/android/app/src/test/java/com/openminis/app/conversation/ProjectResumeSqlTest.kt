package com.openminis.app.conversation

import com.openminis.app.data.db.PROJECT_RESUME_SQL
import com.openminis.app.data.db.ResumeRow
import java.sql.DriverManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Execute the exact @Query, including repeated SQLite named arguments. No Android mocks here. */
class ProjectResumeSqlTest {
    private val db = DriverManager.getConnection("jdbc:sqlite::memory:")
    private fun exec(sql: String) { db.createStatement().use { it.execute(sql) } }
    @After fun close() = db.close()
    @Before fun init() {
        exec("CREATE TABLE projects(id TEXT PRIMARY KEY, archived_at INTEGER, memory_enabled INTEGER)")
        exec("CREATE TABLE sessions(id TEXT PRIMARY KEY, project_id TEXT, parent_session_id TEXT, source TEXT, title TEXT, updated_at INTEGER, memory_enabled INTEGER)")
        // No parts_json, last_message or composer_draft columns: referencing them must fail this test.
        exec("CREATE TABLE messages(id TEXT PRIMARY KEY, session_id TEXT, sort_order INTEGER, role TEXT, UNIQUE(session_id, sort_order))")
        exec("INSERT INTO projects VALUES ('p',NULL,1),('q',NULL,1)")
        session("first", 1)
        session("second", 2)
        session("foreign", 3, project = "q")
    }
    private fun session(id: String, time: Int, project: String = "p", message: Boolean = true) {
        exec("INSERT INTO sessions VALUES ('$id','$project',NULL,NULL,'title-$id',$time,1)")
        if (message) exec("INSERT INTO messages VALUES ('m-$id','$id',0,'user')")
    }
    private fun query(draft: Boolean = true, current: String = "current"): List<ResumeRow> =
        db.prepareStatement(PROJECT_RESUME_SQL).use { stmt ->
            stmt.setString(1, "p")
            stmt.setString(2, current)
            stmt.setInt(3, if (draft) 1 else 0)
            stmt.executeQuery().use { r ->
                assertEquals(5, r.metaData.columnCount)
                buildList {
                    while (r.next()) add(ResumeRow(r.getString("id"), r.getString("projectId"), r.getString("title"),
                        r.getLong("updatedAt"), r.getString("tailId")))
                }
            }
        }
    @Test fun onlySameProjectSortedByRecencyAndId() {
        session("another", 2)
        assertEquals(listOf("another", "second", "first"), query().map { it.id })
        assertTrue(query().all { it.projectId == "p" })
    }
    @Test fun excludesHiddenAndNonConversationRows() {
        for (id in listOf("child", "automated", "noMemory", "debug", "system")) session(id, 7)
        session("empty", 9, message = false)
        exec("UPDATE sessions SET parent_session_id='first' WHERE id='child'")
        exec("UPDATE sessions SET source='scheduled' WHERE id='automated'")
        exec("UPDATE sessions SET source='debug' WHERE id='debug'")
        exec("UPDATE sessions SET memory_enabled=0 WHERE id='noMemory'")
        exec("UPDATE messages SET role='assistant' WHERE session_id='system'")
        assertEquals(listOf("second", "first"), query().map { it.id })
    }
    @Test fun excludesArchivedOrDisabledProjects() {
        exec("UPDATE projects SET archived_at=1 WHERE id='p'")
        assertTrue(query().isEmpty())
        exec("UPDATE projects SET archived_at=NULL, memory_enabled=0 WHERE id='p'")
        assertTrue(query().isEmpty())
        exec("DELETE FROM projects WHERE id='p'")
        assertTrue(query().isEmpty())
    }
    @Test fun persistedEmptyChatAndDraftAreDifferent() {
        assertTrue(query(draft = false).isEmpty())
        session("current", 5, message = false)
        assertTrue(query().isEmpty())
        assertEquals(2, query(draft = false).size)
        exec("UPDATE sessions SET project_id='q' WHERE id='current'")
        assertTrue(query(draft = false).isEmpty())
        exec("UPDATE sessions SET project_id='p', memory_enabled=0 WHERE id='current'")
        assertTrue(query(draft = false).isEmpty())
    }
    @Test fun anyNewMessageInvalidatesEmptySource() {
        session("current", 8, message = false)
        assertEquals(2, query(false).size)
        exec("INSERT INTO messages VALUES ('added','current',0,'assistant')")
        assertTrue(query(false).isEmpty())
        assertTrue(query(true).isEmpty())
    }
    @Test fun referencedSuffixStartsAtTheExactOwnerAndIncludesOverflow() {
        exec("ALTER TABLE messages ADD COLUMN created_at INTEGER DEFAULT 0")
        exec("ALTER TABLE messages ADD COLUMN parts_json TEXT DEFAULT '[]'")
        exec("ALTER TABLE messages ADD COLUMN error_info TEXT")
        val keys = mutableListOf<Long>()
        fun rows(owner: String): List<Pair<String, String>> = db.prepareStatement(ReferenceGate.QUERY).use { stmt ->
            stmt.setString(1, "first"); stmt.setString(2, "first"); stmt.setString(3, owner)
            stmt.setInt(4, ReferenceGate.MAX_ROWS + 2)
            stmt.executeQuery().use { rs -> buildList {
                keys.clear()
                while (rs.next()) {
                    keys += rs.getLong("created_at") // ReferenceGate projection, NOT a timestamp
                    add(rs.getString("id") to rs.getString("parts_json"))
                }
            } }
        }
        assertTrue(rows("m-foreign").isEmpty())
        for (i in 1..30) exec("INSERT INTO messages(id,session_id,sort_order,role) VALUES ('a$i','first',$i,'assistant')")
        exec("UPDATE messages SET error_info='failed' WHERE id='a2'")
        exec("UPDATE messages SET parts_json=zeroblob(65537) WHERE id='a3'")
        val all = rows("m-first")
        assertEquals(ReferenceGate.MAX_ROWS + 2, all.size)
        assertEquals(listOf("m-first" to "[]", "a1" to "[]", "a2" to "", "a3" to ""), all.take(4))
        assertEquals(listOf("a29", "a30"), rows("a29").map { it.first })
        assertEquals(listOf(29L, 30L), keys)
        exec("UPDATE messages SET sort_order=109 WHERE id='a30'")
        assertEquals(listOf("a29", "a30"), rows("a29").map { it.first })
        assertEquals(listOf(29L, 109L), keys)
        exec("DELETE FROM messages WHERE id='m-first'")
        assertTrue(rows("m-first").isEmpty())
    }
    @Test fun recheckAfterMoveDeleteAndTailChange() {
        exec("INSERT INTO messages VALUES ('tail','second',9,'assistant'), ('prior','second',4,'assistant')")
        assertEquals("tail", query().first().tailId)
        exec("UPDATE sessions SET project_id='q' WHERE id='second'")
        assertEquals("first", query().single().id)
        exec("DELETE FROM sessions WHERE id='first'")
        assertTrue(query().isEmpty())
    }
}

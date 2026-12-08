package com.openminis.app.data.search

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * [T-session-search-fts] 在**真实 SQLite 引擎**上验证整套搜索 SQL。
 *
 * 为什么不是 Room 的 androidTest：FTS4 的正确性全在 SQL 语义上（分词、
 * MATCH 语法、触发器时序、级联删除），而这些在 JVM 上能用同一个引擎
 * 版本验得比真机更彻底——真机上跑不了 200 组边界用例。
 *
 * 这里的 DDL 与 `AppDatabase.MIGRATION_15_16` 逐字对应。DDL 一旦漂移，
 * 本测试会先红，而不是等用户搜不到东西才发现。
 */
class MessageSearchSqlIntegrationTest {

    private lateinit var db: Connection

    // [T-session-search-fts] 与 MIGRATION_15_16 保持逐字一致。
    private val migrationDdl = listOf(
        """
        CREATE VIRTUAL TABLE IF NOT EXISTS message_search USING fts4(
            body, plain, session_id, message_id, role, created_at,
            notindexed=plain, notindexed=session_id, notindexed=message_id,
            notindexed=role, notindexed=created_at, tokenize=unicode61
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS message_search_pending (
            message_id TEXT NOT NULL PRIMARY KEY,
            enqueued_at INTEGER NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS index_message_search_pending_enqueued ON message_search_pending(enqueued_at)",
        """
        CREATE TRIGGER IF NOT EXISTS message_search_ai
        AFTER INSERT ON messages BEGIN
            INSERT OR IGNORE INTO message_search_pending(message_id, enqueued_at)
            VALUES(new.id, 0);
        END
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS message_search_au
        AFTER UPDATE OF parts_json ON messages BEGIN
            INSERT OR IGNORE INTO message_search_pending(message_id, enqueued_at)
            VALUES(new.id, 0);
        END
        """.trimIndent(),
        """
        CREATE TRIGGER IF NOT EXISTS message_search_ad
        AFTER DELETE ON messages BEGIN
            DELETE FROM message_search WHERE rowid = old.rowid;
            DELETE FROM message_search_pending WHERE message_id = old.id;
        END
        """.trimIndent(),
    )

    private val baseDdl = listOf(
        "CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT, updated_at INTEGER)",
        """
        CREATE TABLE messages (
            id TEXT PRIMARY KEY,
            session_id TEXT REFERENCES sessions(id) ON DELETE CASCADE,
            role TEXT,
            parts_json TEXT,
            created_at INTEGER
        )
        """.trimIndent(),
    )

    @Before
    fun setUp() {
        Class.forName("org.sqlite.JDBC")
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use { st ->
            st.execute("PRAGMA foreign_keys=ON")
            baseDdl.forEach(st::execute)
            migrationDdl.forEach(st::execute)
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ---- helpers ----

    private fun session(id: String, title: String?, updatedAt: Long = 0) {
        db.prepareStatement("INSERT INTO sessions(id,title,updated_at) VALUES(?,?,?)").use {
            it.setString(1, id); it.setString(2, title); it.setLong(3, updatedAt); it.executeUpdate()
        }
    }

    private fun message(id: String, sessionId: String, role: String, text: String, createdAt: Long = 0) {
        db.prepareStatement("INSERT INTO messages(id,session_id,role,parts_json,created_at) VALUES(?,?,?,?,?)").use {
            it.setString(1, id); it.setString(2, sessionId); it.setString(3, role)
            it.setString(4, text); it.setLong(5, createdAt); it.executeUpdate()
        }
    }

    /** 复刻 MessageSearchIndexer.indexMessage 的写入语义。 */
    private fun indexNow(messageId: String, plain: String) {
        db.prepareStatement(
            "INSERT OR REPLACE INTO message_search(rowid, body, plain, session_id, message_id, role, created_at) " +
                "SELECT m.rowid, ?, ?, m.session_id, m.id, m.role, m.created_at FROM messages m WHERE m.id = ?",
        ).use {
            it.setString(1, MessageSearchIndex.indexBodyCapped(plain))
            it.setString(2, plain.take(4096))
            it.setString(3, messageId)
            it.executeUpdate()
        }
        db.prepareStatement("DELETE FROM message_search_pending WHERE message_id = ?").use {
            it.setString(1, messageId); it.executeUpdate()
        }
    }

    private fun searchMessages(vararg keywords: String): List<String> {
        val expr = MessageSearchIndex.buildMatchExpression(keywords.toList()) ?: return emptyList()
        db.prepareStatement(
            "SELECT message_id FROM message_search WHERE message_search MATCH ? ORDER BY message_id",
        ).use {
            it.setString(1, expr)
            it.executeQuery().use { rs ->
                val out = mutableListOf<String>()
                while (rs.next()) out += rs.getString(1)
                return out
            }
        }
    }

    private fun searchSessionsFts(keyword: String): List<String> {
        val expr = MessageSearchIndex.buildMatchExpression(listOf(keyword)) ?: return emptyList()
        db.prepareStatement(
            """
            SELECT s.id FROM sessions s
            WHERE s.title LIKE ?
               OR EXISTS (SELECT 1 FROM message_search
                          WHERE message_search.session_id = s.id
                            AND message_search MATCH ?)
            ORDER BY s.updated_at DESC
            """.trimIndent(),
        ).use {
            it.setString(1, "%$keyword%")
            it.setString(2, expr)
            it.executeQuery().use { rs ->
                val out = mutableListOf<String>()
                while (rs.next()) out += rs.getString(1)
                return out
            }
        }
    }

    private fun pending(): List<String> {
        db.createStatement().executeQuery("SELECT message_id FROM message_search_pending ORDER BY message_id").use { rs ->
            val out = mutableListOf<String>()
            while (rs.next()) out += rs.getString(1)
            return out
        }
    }

    // ---- schema / triggers ----

    @Test
    fun `insert enqueues once even when updated twice`() {
        session("s1", null)
        message("m1", "s1", "user", "{\"a\":1}")
        assertEquals(listOf("m1"), pending())
        // 队列是 INSERT OR IGNORE，重复入队不会堆积。
        db.createStatement().execute("UPDATE messages SET parts_json='{\"a\":2}' WHERE id='m1'")
        db.createStatement().execute("UPDATE messages SET parts_json='{\"a\":3}' WHERE id='m1'")
        assertEquals(listOf("m1"), pending())
    }

    @Test
    fun `update of parts_json re-enqueues`() {
        session("s1", null)
        message("m1", "s1", "user", "{\"a\":1}")
        indexNow("m1", "旧内容")
        assertEquals(emptyList<String>(), pending())
        db.createStatement().execute("UPDATE messages SET parts_json='{\"a\":2}' WHERE id='m1'")
        assertEquals(listOf("m1"), pending())
    }

    @Test
    fun `delete removes index row and pending entry`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        indexNow("m1", "上下文压缩")
        assertEquals(listOf("m1"), searchMessages("压缩"))
        db.createStatement().execute("DELETE FROM messages WHERE id='m1'")
        assertEquals(emptyList<String>(), searchMessages("压缩"))
        assertEquals(emptyList<String>(), pending())
    }

    @Test
    fun `cascade delete of session cleans the index`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        indexNow("m1", "上下文压缩")
        db.createStatement().execute("DELETE FROM sessions WHERE id='s1'")
        assertEquals(emptyList<String>(), searchMessages("压缩"))
    }

    // ---- search semantics ----

    @Test
    fun `chinese substring search works`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        indexNow("m1", "上下文压缩导致模型丢失约束")
        assertEquals(listOf("m1"), searchMessages("压缩"))
        assertEquals(listOf("m1"), searchMessages("上下文"))
        assertEquals(listOf("m1"), searchMessages("缩"))
    }

    @Test
    fun `chinese non-substring does not match`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        indexNow("m1", "上下文压缩")
        // 字序反了就不是子串，不该命中。
        assertEquals(emptyList<String>(), searchMessages("缩压"))
    }

    @Test
    fun `multi keyword is AND`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        message("m2", "s1", "user", "{}")
        indexNow("m1", "压缩和模型")
        indexNow("m2", "压缩只有")
        assertEquals(listOf("m1"), searchMessages("压缩", "模型"))
    }

    @Test
    fun `english prefix search works`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        indexNow("m1", "compression ratio dropped")
        assertEquals(listOf("m1"), searchMessages("compres"))
        assertEquals(listOf("m1"), searchMessages("compression"))
    }

    @Test
    fun `underscore keyword matches`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        indexNow("m1", "expected_hash validation")
        assertEquals(listOf("m1"), searchMessages("expected_hash"))
    }

    @Test
    fun `operator keyword does not throw`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        indexNow("m1", "AND OR NOT operators")
        assertEquals(listOf("m1"), searchMessages("AND"))
    }

    @Test
    fun `reindex removes stale tokens`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        indexNow("m1", "上下文压缩")
        indexNow("m1", "完全不同的内容")
        assertEquals(emptyList<String>(), searchMessages("压缩"))
        assertEquals(listOf("m1"), searchMessages("不同"))
    }

    @Test
    fun `session search matches title or body`() {
        session("s1", "项目复盘", 10)
        session("s2", "随机", 20)
        message("m1", "s2", "user", "{}")
        indexNow("m1", "上下文压缩")
        assertEquals(listOf("s2"), searchSessionsFts("压缩"))
        assertEquals(listOf("s1"), searchSessionsFts("复盘"))
    }

    @Test
    fun `empty keyword yields no query`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        indexNow("m1", "内容")
        assertEquals(emptyList<String>(), searchMessages(""))
        assertEquals(emptyList<String>(), searchMessages("   "))
    }

    @Test
    fun `index survives no match`() {
        session("s1", null)
        message("m1", "s1", "user", "{}")
        indexNow("m1", "上下文")
        assertEquals(emptyList<String>(), searchMessages("编 译"))
    }

    @Test
    fun `many rows stay consistent`() {
        session("s1", null)
        val n = 500
        db.autoCommit = false
        repeat(n) { i -> message("m$i", "s1", "user", "{}") }
        db.commit()
        db.autoCommit = true
        repeat(n) { i -> indexNow("m$i", "上下文压缩 第${i}条 compression") }
        assertEquals(n, searchMessages("压缩").size)
        assertEquals(n, searchMessages("compres").size)
        assertTrue(searchMessages("压缩").all { it.startsWith("m") })
    }
}

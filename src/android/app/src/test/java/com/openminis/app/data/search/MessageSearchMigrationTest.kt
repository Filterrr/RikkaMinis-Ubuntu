package com.openminis.app.data.search

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * [T-session-search-fts] 从 v15 桌面升级到 v16 的迁移行为。
 *
 * 升级只加索引设施，**不重建用户数据**。这里验证三件事：
 *  1. 老行原样保留（不能因为升级把会话搞丢）；
 *  2. 迁移本身不建索引（历史消息要等 Kotlin 侧回填）；
 *  3. 回填后老消息立刻可搜。
 */
class MessageSearchMigrationTest {

    private lateinit var db: Connection

    @Before
    fun setUp() {
        Class.forName("org.sqlite.JDBC")
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use { st ->
            st.execute("PRAGMA foreign_keys=ON")
            // 模拟 v15 的库：只有业务表，没有搜索设施。
            st.execute("CREATE TABLE sessions (id TEXT PRIMARY KEY, title TEXT, updated_at INTEGER)")
            st.execute(
                """
                CREATE TABLE messages (
                    id TEXT PRIMARY KEY,
                    session_id TEXT REFERENCES sessions(id) ON DELETE CASCADE,
                    role TEXT, parts_json TEXT, created_at INTEGER
                )
                """.trimIndent(),
            )
            st.execute("INSERT INTO sessions VALUES('s1','老会话',1)")
            st.execute(
                "INSERT INTO messages VALUES" +
                    "('m1','s1','user','{\"parts\":[{\"type\":\"text\",\"value\":\"上下文压缩\"}]}',1)," +
                    "('m2','s1','assistant','{\"parts\":[{\"type\":\"text\",\"value\":\"expected_hash\"}]}',2)",
            )
            st.execute("PRAGMA user_version=15")
        }
    }

    @After
    fun tearDown() = db.close()

    private fun migrateToV16() {
        db.createStatement().use { st ->
            st.execute(
                """
                CREATE VIRTUAL TABLE IF NOT EXISTS message_search USING fts4(
                    body, plain, session_id, message_id, role, created_at,
                    notindexed=plain, notindexed=session_id, notindexed=message_id,
                    notindexed=role, notindexed=created_at, tokenize=unicode61
                )
                """.trimIndent(),
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS message_search_pending (" +
                    "message_id TEXT NOT NULL PRIMARY KEY, enqueued_at INTEGER NOT NULL)",
            )
            st.execute(
                "CREATE INDEX IF NOT EXISTS index_message_search_pending_enqueued " +
                    "ON message_search_pending(enqueued_at)",
            )
            st.execute(
                """
                CREATE TRIGGER IF NOT EXISTS message_search_ai AFTER INSERT ON messages BEGIN
                    INSERT OR IGNORE INTO message_search_pending(message_id, enqueued_at)
                    VALUES(new.id, 0);
                END
                """.trimIndent(),
            )
            st.execute(
                """
                CREATE TRIGGER IF NOT EXISTS message_search_au AFTER UPDATE OF parts_json ON messages BEGIN
                    INSERT OR IGNORE INTO message_search_pending(message_id, enqueued_at)
                    VALUES(new.id, 0);
                END
                """.trimIndent(),
            )
            st.execute(
                """
                CREATE TRIGGER IF NOT EXISTS message_search_ad AFTER DELETE ON messages BEGIN
                    DELETE FROM message_search WHERE rowid = old.rowid;
                    DELETE FROM message_search_pending WHERE message_id = old.id;
                END
                """.trimIndent(),
            )
            st.execute("PRAGMA user_version=16")
        }
    }

    @Test
    fun `migration keeps existing rows untouched`() {
        migrateToV16()
        db.createStatement().executeQuery("SELECT COUNT(*) FROM messages").use {
            it.next(); assertEquals(2, it.getInt(1))
        }
        db.createStatement().executeQuery("SELECT COUNT(*) FROM sessions").use {
            it.next(); assertEquals(1, it.getInt(1))
        }
        db.createStatement().executeQuery("PRAGMA user_version").use {
            it.next(); assertEquals(16, it.getInt(1))
        }
    }

    @Test
    fun `migration does not index history by itself`() {
        migrateToV16()
        // 触发器只对**之后**的写入生效；历史行要等 Kotlin 侧回填。
        db.createStatement().executeQuery("SELECT COUNT(*) FROM message_search").use {
            it.next(); assertEquals(0, it.getInt(1))
        }
        db.createStatement().executeQuery("SELECT COUNT(*) FROM message_search_pending").use {
            it.next(); assertEquals(0, it.getInt(1))
        }
    }

    @Test
    fun `backfill makes history searchable`() {
        migrateToV16()
        db.createStatement().execute(
            "INSERT OR IGNORE INTO message_search_pending(message_id, enqueued_at) SELECT id, 0 FROM messages",
        )
        // 复刻回填器：从 parts_json 抽正文 -> 建索引 -> 出队。
        db.createStatement().executeQuery("SELECT id, parts_json FROM messages").use { rs ->
            while (rs.next()) {
                val id = rs.getString(1)
                val plain = extractPlain(rs.getString(2))
                db.prepareStatement(
                    "INSERT OR REPLACE INTO message_search(rowid, body, plain, session_id, message_id, role, created_at) " +
                        "SELECT m.rowid, ?, ?, m.session_id, m.id, m.role, m.created_at FROM messages m WHERE m.id = ?",
                ).use {
                    it.setString(1, MessageSearchIndex.indexBody(plain))
                    it.setString(2, plain)
                    it.setString(3, id)
                    it.executeUpdate()
                }
            }
        }
        db.createStatement().execute("DELETE FROM message_search_pending")

        val expr = MessageSearchIndex.buildMatchExpression(listOf("压缩"))!!
        db.prepareStatement("SELECT message_id FROM message_search WHERE message_search MATCH ?").use {
            it.setString(1, expr)
            it.executeQuery().use { rs ->
                assertTrue(rs.next())
                assertEquals("m1", rs.getString(1))
            }
        }
    }

    @Test
    fun `writes after migration are queued`() {
        migrateToV16()
        db.createStatement().execute(
            "INSERT INTO messages VALUES('m3','s1','user','{}',3)",
        )
        db.createStatement().executeQuery("SELECT message_id FROM message_search_pending").use { rs ->
            assertTrue(rs.next()); assertEquals("m3", rs.getString(1))
        }
    }

    private fun extractPlain(partsJson: String): String {
        // 测试里的最小抽取器：形如 {"parts":[{"type":"text","value":"..."}]}
        val m = Regex("\"value\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(partsJson)
        return m?.groupValues?.get(1) ?: ""
    }
}

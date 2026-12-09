package com.openminis.app.artifacts

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * [P0-artifacts] v16 → v17 迁移行为，跑**真实 SQLite**。
 *
 * 用的是和迁移完全同一份 DDL（[ArtifactSchema.statements]），所以 DDL 漂移
 * 在测试里就会红，不会等用户在 App 启动时才发现（Room 打开校验失败 = 启动
 * 崩，这是最坏的发布事故之一）。
 *
 * 验证四件事：
 *  1. 旧表旧行原样保留；
 *  2. 新表全部建出来；
 *  3. 版本链唯一约束真的会拒重复 seq；
 *  4. 一个会话一个相对路径只能有一条成果主记录。
 */
class ArtifactMigrationTest {

    private lateinit var db: Connection

    @Before
    fun setUp() {
        Class.forName("org.sqlite.JDBC")
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use { st ->
            st.execute("PRAGMA foreign_keys=ON")
            // 模拟 v16 的会话/消息表（只建迁移会碰到的部分）。
            st.execute(
                """
                CREATE TABLE sessions (
                    id TEXT NOT NULL PRIMARY KEY,
                    title TEXT,
                    model_id TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            st.execute("INSERT INTO sessions VALUES('s1','老会话','m',1,1)")
            st.execute("PRAGMA user_version=16")
        }
    }

    @After
    fun tearDown() = db.close()

    private fun applyV17() {
        db.createStatement().use { st ->
            for (sql in ArtifactSchema.statements) st.execute(sql)
            st.execute("PRAGMA user_version=17")
        }
    }

    private fun tables(): Set<String> {
        val out = HashSet<String>()
        db.createStatement().use { st ->
            st.executeQuery("SELECT name FROM sqlite_master WHERE type='table'").use { rs ->
                while (rs.next()) out += rs.getString(1)
            }
        }
        return out
    }

    @Test
    fun `old rows survive and all new tables exist`() {
        applyV17()
        val names = tables()
        for (expected in listOf(
            ArtifactSchema.ARTIFACTS_TABLE,
            ArtifactSchema.VERSIONS_TABLE,
            ArtifactSchema.CHANGE_SETS_TABLE,
            ArtifactSchema.CHANGES_TABLE,
        )) {
            assertTrue("missing table $expected", expected in names)
        }
        db.createStatement().use { st ->
            st.executeQuery("SELECT title, user_version FROM sessions, pragma_user_version").use { rs ->
                assertTrue(rs.next())
                assertEquals("老会话", rs.getString(1))
                assertEquals(17, rs.getInt(2))
            }
        }
    }

    @Test
    fun `artifact path is unique per session`() {
        applyV17()
        db.createStatement().use { st ->
            st.execute(
                "INSERT INTO artifacts (id, project_id, session_id, managed_root, rel_path, " +
                    "display_name, mime, size, sha256, created_at, updated_at, deleted_at, last_run_id) " +
                    "VALUES ('a1', NULL, 's1', 'SESSION_WORKSPACE', 'docs/a.md', 'a.md', " +
                    "'text/markdown', 3, 'aaa', 1, 1, NULL, NULL)",
            )
        }
        try {
            db.createStatement().use { st ->
                st.execute(
                    "INSERT INTO artifacts (id, project_id, session_id, managed_root, rel_path, " +
                        "display_name, mime, size, sha256, created_at, updated_at, deleted_at, last_run_id) " +
                        "VALUES ('a2', NULL, 's1', 'SESSION_WORKSPACE', 'docs/a.md', 'a.md', " +
                        "'text/markdown', 3, 'bbb', 2, 2, NULL, NULL)",
                )
            }
            fail("duplicate (session_id, rel_path) must be rejected")
        } catch (expected: Exception) {
            assertTrue(expected.message.orEmpty().contains("UNIQUE", ignoreCase = true))
        }
    }

    @Test
    fun `version seq is unique per artifact and duplicates are rejected`() {
        applyV17()
        val insert = "INSERT INTO artifact_versions (id, artifact_id, seq, parent_version_id, " +
            "sha256, size, blob_ref, captured_by, captured_at, state) " +
            "VALUES (?, 'a1', ?, NULL, 'abc', 3, NULL, 'TOOL_WRITE', 1, 'VERIFIED')"
        db.createStatement().use { st ->
            st.execute(
                "INSERT INTO artifacts (id, project_id, session_id, managed_root, rel_path, " +
                    "display_name, mime, size, sha256, created_at, updated_at, deleted_at, last_run_id) " +
                    "VALUES ('a1', NULL, 's1', 'SESSION_WORKSPACE', 'docs/a.md', 'a.md', " +
                    "'text/markdown', 3, 'abc', 1, 1, NULL, NULL)",
            )
        }
        db.prepareStatement(insert).use { ps ->
            ps.setString(1, "v1")
            ps.setInt(2, 1)
            ps.executeUpdate()
        }
        try {
            db.prepareStatement(insert).use { ps ->
                ps.setString(1, "v1-dup")
                ps.setInt(2, 1)
                ps.executeUpdate()
            }
            fail("duplicate (artifact_id, seq) must be rejected")
        } catch (expected: Exception) {
            assertTrue(expected.message.orEmpty().contains("UNIQUE", ignoreCase = true))
        }
    }

    @Test
    fun `change set primary key keeps one conclusion per path`() {
        applyV17()
        db.createStatement().use { st ->
            st.execute(
                "INSERT INTO artifact_change_sets (id, project_id, session_id, run_id, source, " +
                    "observed_from, observed_to, completeness, created_at) " +
                    "VALUES ('cs1', NULL, 's1', 'r1', 'SCAN_DIFF', 1, 2, 'COMPLETE', 2)",
            )
        }
        val sql = "INSERT INTO artifact_changes (change_set_id, rel_path, change_kind, " +
            "before_sha, after_sha, before_absent, after_absent) VALUES ('cs1', 'a.md', ?, NULL, 'x', 1, 0)"
        db.prepareStatement(sql).use { ps ->
            ps.setString(1, "ADD")
            ps.executeUpdate()
        }
        try {
            db.prepareStatement(sql).use { ps ->
                ps.setString(1, "MODIFY")
                ps.executeUpdate()
            }
            fail("duplicate (change_set_id, rel_path) must be rejected")
        } catch (expected: Exception) {
            assertTrue(expected.message.orEmpty().contains("UNIQUE", ignoreCase = true) ||
                expected.message.orEmpty().contains("PRIMARY", ignoreCase = true))
        }
    }
}

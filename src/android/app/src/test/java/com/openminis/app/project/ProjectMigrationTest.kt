package com.openminis.app.project

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * [P2-project-space] v17 → v18 迁移，跑**真实 SQLite**，DDL 直接用
 * [ProjectSchema] —— 迁移和测试同一份字符串，漂移必红。
 *
 * 验四件事：
 *  1. 旧会话行原样保留，`project_id` 读回 NULL；
 *  2. 新表和索引真的建出来；
 *  3. 归档索引 / 会话项目索引存在（漏了只会慢，但按项目筛会全表扫）；
 *  4. 项目删除后会话解绑是可执行的（UNBIND 不报错且计数正确）。
 */
class ProjectMigrationTest {

    private lateinit var db: Connection

    @Before
    fun setUp() {
        Class.forName("org.sqlite.JDBC")
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use { st ->
            st.execute("PRAGMA foreign_keys=ON")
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
            st.execute("PRAGMA user_version=17")
        }
    }

    @After
    fun tearDown() = db.close()

    private fun applyV18() {
        db.createStatement().use { st ->
            for (sql in ProjectSchema.statements) st.execute(sql)
            st.execute("PRAGMA user_version=18")
        }
    }

    @Test
    fun `old sessions survive and project_id reads back null`() {
        applyV18()
        db.createStatement().use { st ->
            st.executeQuery("SELECT id, title, project_id FROM sessions").use { rs ->
                assertTrue(rs.next())
                assertEquals("s1", rs.getString(1))
                assertEquals("老会话", rs.getString(2))
                assertNull(rs.getString(3))
                assertTrue(rs.wasNull())
            }
        }
    }

    @Test
    fun `projects table and both indexes exist`() {
        applyV18()
        val tables = HashSet<String>()
        db.createStatement().use { st ->
            st.executeQuery("SELECT name FROM sqlite_master WHERE type='table'").use { rs ->
                while (rs.next()) tables += rs.getString(1)
            }
        }
        assertTrue(ProjectSchema.PROJECTS_TABLE in tables)
        val indexes = HashSet<String>()
        db.createStatement().use { st ->
            st.executeQuery("SELECT name FROM sqlite_master WHERE type='index'").use { rs ->
                while (rs.next()) indexes += rs.getString(1)
            }
        }
        assertTrue("index_projects_archived_at" in indexes)
        assertTrue("index_sessions_project_id" in indexes)
    }

    @Test
    fun `project row round trips and archived_at separates active from archived`() {
        applyV18()
        db.createStatement().use { st ->
            st.execute(
                "INSERT INTO projects (id, name, description, workspace_subdir, " +
                    "default_model_binding, memory_enabled, skills_allow_json, " +
                    "created_at, updated_at, archived_at) " +
                    "VALUES ('p1','工作','说明','projects/p1',NULL,1,NULL,1,1,NULL)",
            )
            st.execute(
                "INSERT INTO projects (id, name, description, workspace_subdir, " +
                    "default_model_binding, memory_enabled, skills_allow_json, " +
                    "created_at, updated_at, archived_at) " +
                    "VALUES ('p2','旧项目',NULL,'projects/p2',NULL,0,NULL,1,1,99)",
            )
            st.executeQuery(
                "SELECT id FROM projects WHERE archived_at IS NULL ORDER BY updated_at DESC",
            ).use { rs ->
                assertTrue(rs.next())
                assertEquals("p1", rs.getString(1))
                assertTrue("archived project must not be listed", !rs.next())
            }
        }
    }

    @Test
    fun `primary key rejects duplicate project id`() {
        applyV18()
        val insert = "INSERT INTO projects (id, name, workspace_subdir, memory_enabled, " +
            "created_at, updated_at) VALUES ('p1','a','projects/p1',1,1,1)"
        db.createStatement().use { it.execute(insert) }
        try {
            db.createStatement().use { it.execute(insert) }
            fail("duplicate project id must be rejected")
        } catch (expected: Exception) {
            assertTrue(expected.message.orEmpty().contains("UNIQUE", ignoreCase = true) ||
                expected.message.orEmpty().contains("PRIMARY", ignoreCase = true))
        }
    }

    @Test
    fun `unbinding sessions before deleting a project leaves no dangling reference`() {
        applyV18()
        db.createStatement().use { st ->
            st.execute(
                "INSERT INTO projects (id, name, workspace_subdir, memory_enabled, created_at, updated_at) " +
                    "VALUES ('p1','工作','projects/p1',1,1,1)",
            )
            st.execute("UPDATE sessions SET project_id = 'p1' WHERE id = 's1'")
        }
        db.createStatement().use { st ->
            st.execute("UPDATE sessions SET project_id = NULL WHERE project_id = 'p1'")
            st.execute("DELETE FROM projects WHERE id = 'p1'")
        }
        db.createStatement().use { st ->
            st.executeQuery("SELECT project_id FROM sessions WHERE id='s1'").use { rs ->
                assertTrue(rs.next())
                assertNull(rs.getString(1))
            }
            st.executeQuery("SELECT COUNT(*) FROM projects").use { rs ->
                assertTrue(rs.next())
                assertEquals(0, rs.getInt(1))
            }
        }
    }

    // ── [P-project-defaults] v21 → v22：default_thinking_level ─────────────

    private fun applyV22() {
        db.createStatement().use { st ->
            for (sql in ProjectSchema.v22Statements) st.execute(sql)
            st.execute("PRAGMA user_version=22")
        }
    }

    @Test
    fun `v23 adds membership without rewriting existing ownership or chat titles`() {
        applyV18()
        applyV22()
        db.createStatement().use { st ->
            st.execute("UPDATE sessions SET project_id='p1' WHERE id='s1'")
            st.execute(ProjectSchema.addBindingEpoch)
            st.executeQuery("SELECT title, project_id, binding_epoch FROM sessions WHERE id='s1'").use { rs ->
                assertTrue(rs.next())
                assertEquals("老会话", rs.getString(1))
                assertEquals("p1", rs.getString(2))
                assertNull(rs.getString(3))
            }
        }
        val dbSource = com.openminis.app.ProductionSources.read("data/db/AppDatabase.kt")
        assertTrue(".addMigrations(MIGRATION_22_23)" in dbSource)
        assertTrue("db.execSQL(com.openminis.app.project.ProjectSchema.addBindingEpoch)" in dbSource)
    }

    @Test
    fun `v22 adds default_thinking_level and old rows read back null`() {
        applyV18()
        db.createStatement().use { st ->
            st.execute(
                "INSERT INTO projects (id, name, workspace_subdir, memory_enabled, created_at, updated_at) " +
                    "VALUES ('p1','工作','p1',1,1,1)",
            )
        }
        applyV22()
        db.createStatement().use { st ->
            st.executeQuery("SELECT id, default_thinking_level FROM projects WHERE id='p1'").use { rs ->
                assertTrue(rs.next())
                assertEquals("p1", rs.getString(1))
                assertNull("old row must default to null (不指定)", rs.getString(2))
                assertTrue(rs.wasNull())
            }
        }
    }

    @Test
    fun `v22 column round trips a thinking level value`() {
        applyV18()
        applyV22()
        db.createStatement().use { st ->
            st.execute(
                "INSERT INTO projects (id, name, workspace_subdir, default_thinking_level, " +
                    "memory_enabled, created_at, updated_at) VALUES ('p1','工作','p1','HIGH',1,1,1)",
            )
            st.executeQuery("SELECT default_thinking_level FROM projects WHERE id='p1'").use { rs ->
                assertTrue(rs.next())
                assertEquals("HIGH", rs.getString(1))
            }
        }
    }

    @Test
    fun `v17 to v22 upgrade path never adds the column twice`() {
        // 从 v17 一路升上来的库：17→18 建表（历史 DDL 不含新列），21→22
        // 再 ALTER。两条路径拼起来必须只有一列，不能 duplicate column。
        applyV18()
        applyV22()
        var columns = 0
        db.createStatement().use { st ->
            st.executeQuery("PRAGMA table_info(projects)").use { rs ->
                while (rs.next()) if (rs.getString("name") == "default_thinking_level") columns++
            }
        }
        assertEquals(1, columns)
    }
}
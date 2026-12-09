package com.openminis.app.workflow

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * [P3-workflow] v18 → v19 迁移，跑**真实 SQLite**，DDL 直接用 [WorkflowSchema]。
 *
 * 验收最能假报的地方是"规则被覆盖"：同一个 template_version 下同一条 check
 * 写两遍、或同一 run 的同一 attempt 被 REPLACE，历史就没了。这里把两条
 * 唯一约束都当成行为测出来。
 */
class WorkflowMigrationTest {

    private lateinit var db: Connection

    @Before
    fun setUp() {
        Class.forName("org.sqlite.JDBC")
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use { st ->
            st.execute("PRAGMA foreign_keys=ON")
            st.execute("CREATE TABLE sessions (id TEXT PRIMARY KEY, updated_at INTEGER)")
            st.execute("INSERT INTO sessions VALUES('s1', 1)")
            st.execute("PRAGMA user_version=18")
        }
    }

    @After
    fun tearDown() = db.close()

    private fun applyV19() {
        db.createStatement().use { st ->
            for (sql in WorkflowSchema.statements) st.execute(sql)
            st.execute("PRAGMA user_version=19")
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
    fun `all six tables exist and old rows survive`() {
        applyV19()
        val names = tables()
        for (t in listOf(
            WorkflowSchema.TEMPLATES, WorkflowSchema.TEMPLATE_VERSIONS, WorkflowSchema.RUNS,
            WorkflowSchema.STEP_ATTEMPTS, WorkflowSchema.ACCEPTANCE_CHECKS,
            WorkflowSchema.ACCEPTANCE_RESULTS,
        )) {
            assertTrue("missing table $t", t in names)
        }
        db.createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*) FROM sessions").use { rs ->
                assertTrue(rs.next())
                assertEquals(1, rs.getInt(1))
            }
        }
    }

    @Test
    fun `template version is unique per template and duplicates are rejected`() {
        applyV19()
        val sql = "INSERT INTO workflow_template_versions " +
            "(id, template_id, version, definition_json, content_sha256, created_at, created_by, permission_fingerprint) " +
            "VALUES (?, 't1', 1, '{}', 'sha', 1, NULL, NULL)"
        db.prepareStatement(sql).use { ps ->
            ps.setString(1, "v1")
            ps.executeUpdate()
        }
        try {
            db.prepareStatement(sql).use { ps ->
                ps.setString(1, "v1-dup")
                ps.executeUpdate()
            }
            fail("duplicate (template_id, version) must be rejected")
        } catch (expected: Exception) {
            assertTrue(expected.message.orEmpty().contains("UNIQUE", ignoreCase = true) ||
                expected.message.orEmpty().contains("PRIMARY", ignoreCase = true))
        }
    }

    @Test
    fun `step attempt number is unique per run and step`() {
        applyV19()
        val sql = "INSERT INTO workflow_step_attempts " +
            "(id, run_id, step_id, attempt_no, execution_kind, subagent_run_id, input_sha256, " +
            "output_manifest_json, state, idempotency_key, started_at, finished_at, error) " +
            "VALUES (?, 'r1', 's1', 1, 'SUBAGENT', NULL, NULL, NULL, 'RUNNING', NULL, 1, NULL, NULL)"
        db.prepareStatement(sql).use { ps ->
            ps.setString(1, "a1")
            ps.executeUpdate()
        }
        // 合法：换 attempt_no = 一次新的重试。
        db.prepareStatement(sql.replace("'s1', 1", "'s1', 2")).use { ps ->
            ps.setString(1, "a2")
            ps.executeUpdate()
        }
        try {
            db.prepareStatement(sql).use { ps ->
                ps.setString(1, "a1-dup")
                ps.executeUpdate()
            }
            fail("duplicate (run_id, step_id, attempt_no) must be rejected")
        } catch (expected: Exception) {
            assertTrue(expected.message.orEmpty().contains("UNIQUE", ignoreCase = true) ||
                expected.message.orEmpty().contains("PRIMARY", ignoreCase = true))
        }
    }

    @Test
    fun `interrupting running runs leaves terminal runs alone`() {
        applyV19()
        val insert = "INSERT INTO workflow_runs " +
            "(id, template_id, template_version, owner_session_id, project_id, params_json, " +
            "state, acceptance_state, budget_json, created_at, started_at, finished_at, last_error) " +
            "VALUES (?, 't1', 1, 's1', NULL, NULL, ?, 'NOT_RUN', NULL, 1, 1, ?, NULL)"
        for ((id, state, finished) in listOf(
            Triple("r-run", "RUNNING", null),
            Triple("r-wait", "WAITING_USER", null),
            Triple("r-done", "SUCCEEDED", 5L),
        )) {
            db.prepareStatement(insert).use { ps ->
                ps.setString(1, id)
                ps.setString(2, state)
                if (finished == null) ps.setNull(3, java.sql.Types.INTEGER) else ps.setLong(3, finished)
                ps.executeUpdate()
            }
        }
        db.createStatement().use { st ->
            val changed = st.executeUpdate(
                "UPDATE workflow_runs SET state='INTERRUPTED', finished_at=99 " +
                    "WHERE state IN ('RUNNING','WAITING_USER')",
            )
            assertEquals(2, changed)
        }
        db.createStatement().use { st ->
            st.executeQuery("SELECT id, state FROM workflow_runs ORDER BY id").use { rs ->
                val states = LinkedHashMap<String, String>()
                while (rs.next()) states[rs.getString(1)] = rs.getString(2)
                assertEquals("INTERRUPTED", states["r-run"])
                assertEquals("INTERRUPTED", states["r-wait"])
                assertEquals("SUCCEEDED", states["r-done"])
            }
        }
    }

    @Test
    fun `acceptance result keeps one row per check so evidence is not overwritten`() {
        applyV19()
        val sql = "INSERT INTO acceptance_results " +
            "(id, run_id, step_id, attempt_no, check_id, check_version, verdict, evidence_sha256, detail, checked_at) " +
            "VALUES (?, 'r1', 's1', 1, 'c1', 1, ?, 'sha', NULL, 1)"
        db.prepareStatement(sql).use { ps ->
            ps.setString(1, "res1")
            ps.setString(2, "FAIL")
            ps.executeUpdate()
        }
        // 重验：新行，不是覆盖 —— 要能回答"上一轮判了什么"。
        db.prepareStatement(sql).use { ps ->
            ps.setString(1, "res2")
            ps.setString(2, "PASS")
            ps.executeUpdate()
        }
        db.createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*), SUM(CASE WHEN verdict='FAIL' THEN 1 ELSE 0 END) " +
                "FROM acceptance_results WHERE run_id='r1'").use { rs ->
                assertTrue(rs.next())
                assertEquals(2, rs.getInt(1))
                assertEquals(1, rs.getInt(2))
            }
        }
    }
}
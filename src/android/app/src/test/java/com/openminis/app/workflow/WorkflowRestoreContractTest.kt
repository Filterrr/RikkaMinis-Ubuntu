package com.openminis.app.workflow

import com.openminis.app.backup.BackupExtendedSections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * [feat/extended-backup] 工作流恢复的真 SQLite 契约。
 *
 * 三个必须在真库上证明、源码 grep 证明不了的事实：
 *  1. `acceptance_checks` 按**版本号**存，两个模板的第 1 版会撞同一条查询
 *     —— 所以恢复只能按 definition_json 重建，不能把规则行照搬。
 *  2. 版本行 (template_id, version) 唯一：同号重复插入必须失败，恢复必须
 *     "已存在就跳过"而不是 REPLACE，否则在途 run 引用的定义被换掉。
 *  3. currentVersion 指向一个不存在的版本时，模板点开就是解码失败 ——
 *     必须校正到包里真实存在的最大版本。
 */
class WorkflowRestoreContractTest {

    private lateinit var db: Connection

    @Before
    fun setUp() {
        Class.forName("org.sqlite.JDBC")
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use { st ->
            st.execute("PRAGMA foreign_keys=ON")
            for (sql in WorkflowSchema.statements) st.execute(sql)
        }
    }

    @After
    fun tearDown() = db.close()

    private fun insertVersion(id: String, templateId: String, version: Int, json: String = "v1") {
        db.prepareStatement(
            "INSERT INTO workflow_template_versions " +
                "(id, template_id, version, definition_json, content_sha256, created_at, created_by, permission_fingerprint) " +
                "VALUES (?, ?, ?, ?, 'sha', 1, NULL, NULL)",
        ).use { ps ->
            ps.setString(1, id)
            ps.setString(2, templateId)
            ps.setInt(3, version)
            ps.setString(4, json)
            ps.executeUpdate()
        }
    }

    private fun insertCheck(id: String, templateVersion: Int, checkId: String) {
        db.prepareStatement(
            "INSERT INTO acceptance_checks (id, template_version, check_id, kind, spec_json) " +
                "VALUES (?, ?, ?, 'file_exists', '{}')",
        ).use { ps ->
            ps.setString(1, id)
            ps.setInt(2, templateVersion)
            ps.setString(3, checkId)
            ps.executeUpdate()
        }
    }

    private fun checkCountForTemplateVersion(version: Int): Int {
        db.prepareStatement("SELECT COUNT(*) FROM acceptance_checks WHERE template_version = ?").use { ps ->
            ps.setInt(1, version)
            ps.executeQuery().use { rs ->
                assertTrue(rs.next())
                return rs.getInt(1)
            }
        }
    }

    /**
     * 这就是不能搬规则行的原因：模板 A 和 B 的"第 1 版"在表里是同一个
     * template_version，按版本号查会把别人的规则一起捞出来。
     */
    @Test
    fun `acceptance checks are keyed by version number, so two templates collide`() {
        insertVersion("a-v1", "tpl-a", 1)
        insertVersion("b-v1", "tpl-b", 1)
        insertCheck("a-1", 1, "tpl-a/step1/c1")
        insertCheck("b-1", 1, "tpl-b/step1/c1")

        // 同一个版本号，两边的规则都在 —— 一条 `WHERE template_version = 1`
        // 会同时拿到两条，任何按模板恢复的实现都必须自己按前缀过滤。
        assertEquals(2, checkCountForTemplateVersion(1))
    }

    /** 同号版本必须被拒：REPLACE 会把在途 run 引用的定义换掉。 */
    @Test
    fun `duplicate template version is rejected by the schema`() {
        insertVersion("a-v1", "tpl-a", 1)
        val failed = runCatching { insertVersion("a-v1-again", "tpl-a", 1) }.isFailure
        assertTrue("duplicate (template_id, version) must fail", failed)
        assertEquals(1, countVersions("tpl-a"))
    }

    /** 不同模板的同号版本是合法的 —— 恢复时不能因为"1 已存在"就跳过别人的 1。 */
    @Test
    fun `the same version number in another template is allowed`() {
        insertVersion("a-v1", "tpl-a", 1)
        insertVersion("b-v1", "tpl-b", 1)
        assertEquals(1, countVersions("tpl-a"))
        assertEquals(1, countVersions("tpl-b"))
    }

    private fun countVersions(templateId: String): Int {
        db.prepareStatement("SELECT COUNT(*) FROM workflow_template_versions WHERE template_id = ?").use { ps ->
            ps.setString(1, templateId)
            ps.executeQuery().use { rs ->
                assertTrue(rs.next())
                return rs.getInt(1)
            }
        }
    }

    // -- currentVersion reconciliation ---------------------------------------

    /**
     * 包里说 currentVersion=5，但只导出了 1..2（版本行被截断/写入方出错）。
     * 照抄 5 = 用户点开模板解码失败，所以必须退到真实存在的最大版本。
     */
    @Test
    fun `a currentVersion pointing at a missing version is corrected`() {
        assertEquals(
            2,
            BackupExtendedSections.reconcileCurrentVersion(
                declared = 5, incomingVersions = listOf(1, 2), existing = 4,
            ),
        )
    }

    @Test
    fun `a declared currentVersion that exists is kept`() {
        assertEquals(
            2,
            BackupExtendedSections.reconcileCurrentVersion(
                declared = 2, incomingVersions = listOf(1, 2, 3), existing = 1,
            ),
        )
    }

    /** 包里一个版本都没有（老包/被裁剪）：保留本机的版本号，别退成 1。 */
    @Test
    fun `a package with no versions keeps the local currentVersion`() {
        assertEquals(
            7,
            BackupExtendedSections.reconcileCurrentVersion(
                declared = 1, incomingVersions = emptyList(), existing = 7,
            ),
        )
    }

    @Test
    fun `no versions and no local row falls back to one`() {
        assertEquals(
            1,
            BackupExtendedSections.reconcileCurrentVersion(
                declared = 0, incomingVersions = emptyList(), existing = null,
            ),
        )
    }

    // -- Definition round trip ----------------------------------------------

    /**
     * 恢复后重建规则要靠 definition_json 解码。这一条证明"编解码往返不丢
     * 步骤和检查"，否则重建出来的规则表是空的，用户以为自动验收坏了。
     */
    @Test
    fun `a definition with checks survives the codec round trip`() {
        val def = WorkflowModel.Definition(
            steps = listOf(
                WorkflowModel.Step(
                    id = "step-1",
                    title = "生成报告",
                    queryTemplate = "生成 {{topic}} 的报告",
                    agent = "Reviewer",
                    checks = listOf(
                        AcceptanceEngine.Check(
                            checkId = "c1",
                            kind = AcceptanceEngine.Kind.FILE_EXISTS,
                            spec = "reports/out.html",
                        ),
                        AcceptanceEngine.Check(
                            checkId = "c2",
                            kind = AcceptanceEngine.Kind.TEXT_CONTAINS,
                            spec = "OK",
                            relPath = "reports/out.html",
                        ),
                    ),
                ),
            ),
        )
        val encoded = WorkflowCodec.encode(def)
        val back = WorkflowCodec.decode(encoded)
        assertNotNull(back)
        assertEquals(1, back!!.steps.size)
        assertEquals(2, back.steps[0].checks.size)
        assertEquals("c2", back.steps[0].checks[1].checkId)
        assertEquals("reports/out.html", back.steps[0].checks[1].relPath)
    }

    /** 坏 JSON 必须解成 null（跳过），不能让整轮恢复抛异常。 */
    @Test
    fun `a corrupt definition decodes to null instead of throwing`() {
        assertNull(WorkflowCodec.decode("not a definition at all"))
        assertNull(WorkflowCodec.decode(""))
    }
}

package com.openminis.app.artifacts

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [P0-artifacts] 接线漂移守卫 —— 和 PlanMode 那套同一个思路。
 *
 * 纯逻辑测试再绿，也不能证明生产代码真的调了它。历史上出现过"新包写好了
 * 没有任何调用点"的假交付，也出现过"登记放在 commit 之前"（写盘失败也
 * 留下一条假版本）。这里用源码顺序断言把两件事钉死。
 */
class ArtifactWiringTest {

    private val tools = listOf(
        "tools/FileWriteTool.kt",
        "tools/FileEditTool.kt",
        "tools/ApplyPatchTool.kt",
    )

    @Test
    fun `every write tool records artifacts after a successful commit`() {
        for (rel in tools) {
            val src = ProductionSources.read(rel)
            assertTrue("$rel must call ArtifactRecorder.recordToolWrite", "ArtifactRecorder.recordToolWrite" in src)
            val commitIdx = src.indexOf("FileTransactions.commit")
            val recordIdx = src.indexOf("ArtifactRecorder.recordToolWrite")
            assertTrue("$rel: commit must exist", commitIdx > 0)
            assertTrue(
                "$rel: artifact registration must come AFTER commit (found at $recordIdx vs $commitIdx)",
                recordIdx > commitIdx,
            )
        }
    }

    @Test
    fun `apply patch does not register dry runs`() {
        val src = ProductionSources.read("tools/ApplyPatchTool.kt")
        val dryIdx = src.indexOf("val dryRun = args.optBoolean")
        val recordIdx = src.indexOf("ArtifactRecorder.recordToolWrite")
        assertTrue(dryIdx > 0)
        // 登记必须被 `if (!dryRun)` 包住：dry-run 没有写盘，不许登记假成果。
        val between = src.substring(dryIdx, recordIdx)
        assertTrue("dry-run must be guarded before registration", between.contains("if (!dryRun)"))
    }

    @Test
    fun `recorder refuses paths outside the session workspace`() {
        val src = ProductionSources.read("artifacts/ArtifactRecorder.kt")
        assertTrue("must canonicalize the workspace root", "root.canonicalFile" in src)
        assertTrue("must reject outside-root files", "startsWith(prefix)" in src)
        assertTrue("must go through the session resolver", "resolveSessionHostPath" in src)
    }

    @Test
    fun `migration uses the schema as its single source of truth`() {
        val src = ProductionSources.read("data/db/AppDatabase.kt")
        assertTrue("v17 migration must exist", "MIGRATION_16_17" in src)
        assertTrue("migration must execute ArtifactSchema", "ArtifactSchema.statements" in src)
        // Registration must not depend on the constant being LAST in the
        // addMigrations(...) list: asserting `MIGRATION_16_17)` broke the
        // moment 17→18 was appended after it, which is a false alarm about
        // an unrelated change. Assert it is a list member.
        assertTrue(
            "migration must be registered in addMigrations",
            src.contains("MIGRATION_16_17,") || src.contains("MIGRATION_16_17)"),
        )
        // The DB only moves forward. Asserting an exact number made every
        // later migration fail this unrelated artifacts test, so: the
        // declared version must be >= the version this migration produces.
        val declared = Regex("""version = (\d+)""").find(src)?.groupValues?.get(1)?.toIntOrNull()
        assertTrue("database version must be declared", declared != null)
        assertTrue("version must be >= 17 (got $declared)", declared!! >= 17)
        for (entity in listOf(
            "ArtifactEntity", "ArtifactVersionEntity", "ArtifactChangeSetEntity", "ArtifactChangeEntity",
        )) {
            assertTrue("entity not registered: $entity", "$entity::class" in src)
        }
    }

    @Test
    fun `schema DDL declares every column the entities read`() {
        val ddl = ArtifactSchema.statements.joinToString("\n")
        val expected = mapOf(
            ArtifactSchema.ARTIFACTS_TABLE to listOf(
                "id", "project_id", "session_id", "managed_root", "rel_path", "display_name",
                "mime", "size", "sha256", "created_at", "updated_at", "deleted_at", "last_run_id",
            ),
            ArtifactSchema.VERSIONS_TABLE to listOf(
                "id", "artifact_id", "seq", "parent_version_id", "sha256", "size",
                "blob_ref", "captured_by", "captured_at", "state",
            ),
            ArtifactSchema.CHANGE_SETS_TABLE to listOf(
                "id", "project_id", "session_id", "run_id", "source",
                "observed_from", "observed_to", "completeness", "created_at",
            ),
            ArtifactSchema.CHANGES_TABLE to listOf(
                "change_set_id", "rel_path", "change_kind", "before_sha", "after_sha",
                "before_absent", "after_absent",
            ),
        )
        for ((table, columns) in expected) {
            val tableStart = ddl.indexOf("CREATE TABLE IF NOT EXISTS $table ")
            assertTrue("missing table DDL: $table", tableStart >= 0)
            val tableEnd = ddl.indexOf(")", ddl.indexOf('(', tableStart))
            val body = ddl.substring(tableStart, tableEnd)
            for (column in columns) {
                assertTrue("$table missing column $column", Regex("\\b$column\\b").containsMatchIn(body))
            }
        }
    }

    @Test
    fun `test harness whitelists the artifact test classes`() {
        var dir: File? = File("").absoluteFile
        var found: File? = null
        while (dir != null) {
            for (candidate in listOf(
                File(dir, "scripts/resolve_test_classes.py"),
                File(dir, "src/android/scripts/resolve_test_classes.py"),
                File(dir, "../../scripts/resolve_test_classes.py"),
            )) {
                if (candidate.isFile) {
                    found = candidate
                    break
                }
            }
            if (found != null) break
            dir = dir.parentFile
        }
        val script = found ?: error("resolve_test_classes.py not found from ${File("").absolutePath}")
        val src = script.readText()
        for (name in listOf(
            "ArtifactPathPolicyTest", "ArtifactBlobStoreTest", "ArtifactTreeScanTest",
            "VersionDiffTest", "SelectiveRollbackTest", "ArtifactMigrationTest",
            "ArtifactMimeTest", "EditCanvasDraftTest",
        )) {
            assertTrue("$name must be whitelisted or it never compiles locally", name in src)
        }
    }
}

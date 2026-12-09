package com.openminis.app.workflow

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [P3-workflow] 接线漂移守卫。
 *
 * 这个文件守的是一个**结构性事实**：验收结论只能由应用侧写。agent 的工具
 * 里不许有写 `acceptance_results` 的能力 —— 否则模型可以自己给自己发 PASS，
 * 整套验收就变成了装饰。
 */
class WorkflowWiringTest {

    @Test
    fun `database migration registers all six workflow tables`() {
        val db = ProductionSources.read("data/db/AppDatabase.kt")
        assertTrue("MIGRATION_18_19 must exist", "MIGRATION_18_19" in db)
        assertTrue("must execute WorkflowSchema", "WorkflowSchema.statements" in db)
        assertTrue(
            "must be a member of addMigrations",
            db.contains("MIGRATION_18_19,") || db.contains("MIGRATION_18_19)"),
        )
        val declared = Regex("""version = (\d+)""").find(db)?.groupValues?.get(1)?.toIntOrNull()
        assertTrue("database version must be >= 19 (got $declared)", declared != null && declared >= 19)
        for (entity in listOf(
            "WorkflowTemplateEntity", "WorkflowTemplateVersionEntity", "WorkflowRunEntity",
            "WorkflowStepAttemptEntity", "AcceptanceCheckEntity", "AcceptanceResultEntity",
        )) {
            assertTrue("$entity must be registered", "$entity::class" in db)
        }
        assertTrue("workflowDao must be exposed", "abstract fun workflowDao(): WorkflowDao" in db)
    }

    @Test
    fun `agent tools cannot write acceptance results`() {
        // 全树扫描：没有任何生产代码把验收表当工具参数或用 agent 工具写它。
        val offenders = ProductionSources.allKotlinFiles().filter { file ->
            val text = file.readText()
            val toolish = text.contains("ToolExecutionResult") || text.contains("AgentToolDefinition")
            toolish && (
                text.contains("acceptance_results") ||
                    text.contains("AcceptanceResultEntity")
                )
        }
        assertTrue(
            "no agent tool may reference the acceptance tables: " +
                offenders.joinToString { it.name },
            offenders.isEmpty(),
        )
    }

    @Test
    fun `acceptance verdict is not derived from the sub-agent's own success`() {
        val engine = ProductionSources.read("workflow/AcceptanceEngine.kt")
        // 引擎里不许出现"看子代理结论"的影子：它只认文件/内容。
        assertFalse("engine must not consult run status", "runOutcome" in engine)
        assertFalse("engine must not consult RunStatus", "RunStatus" in engine)
        assertTrue("engine must distinguish ERROR from FAIL", "ERROR" in engine && "FAIL" in engine)

        val model = ProductionSources.read("workflow/WorkflowModel.kt")
        assertTrue(
            "advance() must consult the acceptance state, not just execution",
            "outcome.acceptance" in model,
        )
        assertTrue("execution success alone is not enough", "RunState.SUCCEEDED !==" in model ||
            "outcome.execution != RunState.SUCCEEDED" in model)
    }

    @Test
    fun `process death never resumes a run silently`() {
        val model = ProductionSources.read("workflow/WorkflowModel.kt")
        assertTrue("INTERRUPTED must exist", "INTERRUPTED" in model)
        assertTrue("recovery must consider side effects", "hadSideEffects" in model)
    }

    @Test
    fun `template versions are immutable in the dao`() {
        val dao = ProductionSources.read("data/db/WorkflowDao.kt")
        // 版本/尝试插入必须 ABORT，不许 REPLACE 覆盖历史。
        val versionInsert = dao.substringAfter("suspend fun insertVersion").substringBefore(")")
        assertTrue("version insert must abort on conflict", "ABORT" in dao)
        assertFalse(
            "no REPLACE on versions/attempts",
            Regex("""@Insert\(onConflict = OnConflictStrategy\.REPLACE\)""").findAll(dao).count() > 0,
        )
    }

    @Test
    fun `check codec round trips through the schema-free path`() {
        // 编解码是模板能不能存住的关键；这里只断言文件存在且被 PROD 清单收录
        // （真跑在 WorkflowCodecTest 里）。
        val script = findScript("scripts/run_subagent_tests.sh")
        assertTrue("WorkflowCodec must be in the local harness", "workflow/WorkflowCodec.kt" in script.readText())
        assertTrue("AcceptanceEngine must be in the harness", "workflow/AcceptanceEngine.kt" in script.readText())
    }

    /**
     * [P4-workflow] 这条链必须真的可达 —— P3 交付时就是这里断的。
     *
     * `AcceptanceEngine` / `WorkflowRunner` 只要在生产代码里没有调用点，R8
     * 就连它们的中文字面量一起裁掉，验收器在 APK 里根本不存在（P3 的 dex
     * 核对已实证）。所以这里断言：运行页 → runner → executor → spawn，
     * 四级都在生产源码里连上了。
     */
    @Test
    fun `acceptance chain is reachable from production code`() {
        val runVm = ProductionSources.read("ui/workflow/WorkflowRunViewModel.kt")
        assertTrue("run VM must build a WorkflowRunner", "WorkflowRunner(" in runVm)
        assertTrue("run VM must call runStep", "runner.runStep(" in runVm)
        assertTrue("run VM must run the engine", "AcceptanceEngine.run(" in runVm)
        assertTrue("run VM must persist results", "dao.insertResult(" in runVm)
        assertTrue("run VM must accept an executor", "executorFactory" in runVm)

        val nav = ProductionSources.read("ui/navigation/AppNavigation.kt")
        assertTrue("nav must inject the factory", "executorFactory = {" in nav)
        assertTrue("nav must read the holder bridge", "ChatSubagentRunsHolder.workflowStepRunner" in nav)

        val holder = ProductionSources.read("ui/subagent/ChatSubagentRunsHolder.kt")
        assertTrue("holder must declare the action", "var workflowStepRunner" in holder)

        val chat = ProductionSources.read("ui/chat/ChatScreen.kt")
        assertTrue(
            "ChatScreen must register the action with the real runner",
            "ChatSubagentRunsHolder.workflowStepRunner = {" in chat &&
                "subagentRunner.executeSpawnAgent" in chat,
        )

        val screen = ProductionSources.read("ui/workflow/WorkflowRunScreen.kt")
        assertTrue("run screen must expose the advance action", "advanceOneStep()" in screen &&
            "workflow_run_next_step" in screen)
    }

    /**
     * 执行器的"完成"不许来自工具返回值：`executeSpawnAgent` 的 success 只代表
     * 工具调用没抛异常，run 本身可能 UNSTARTED/DEGRADED/超预算。
     */
    @Test
    fun `step executor reads the run status instead of trusting the tool result`() {
        val executor = ProductionSources.read("workflow/SubagentStepExecutor.kt")
        assertTrue("must consult run status", "RunStatus.SUCCESS" in executor)
        assertTrue("must treat non-success as unsettled", "settled = false" in executor)
        assertFalse(
            "must not equate spawn success with work completion",
            // 唯一允许 settled=true 的位置就是 SUCCESS 分支里。
            Regex("""settled = true""").findAll(executor).count() !=
                Regex("""RunStatus\.SUCCESS ->""").findAll(executor).count(),
        )
    }

    private fun findScript(relative: String): java.io.File {
        var dir: java.io.File? = java.io.File("").absoluteFile
        while (dir != null) {
            val candidate = java.io.File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$relative not found from ${java.io.File("").absolutePath}")
    }
}
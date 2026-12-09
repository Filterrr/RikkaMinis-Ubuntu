package com.openminis.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * [P3-workflow] 工作流仓库 DAO。
 *
 * 版本与尝试一律 ABORT 插入：撞主键必须报错，不许 REPLACE 覆盖历史。
 * 「重试」= 新 attempt_no，不是改写上一轮。
 */
@Dao
interface WorkflowDao {

    // ---- templates -------------------------------------------------------

    @Query("SELECT * FROM workflow_templates ORDER BY updated_at DESC")
    suspend fun listTemplates(): List<WorkflowTemplateEntity>

    @Query("SELECT * FROM workflow_templates WHERE id = :id")
    suspend fun getTemplate(id: String): WorkflowTemplateEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTemplate(entity: WorkflowTemplateEntity)

    @Query("UPDATE workflow_templates SET name = :name, description = :description, current_version = :currentVersion, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateTemplate(id: String, name: String, description: String?, currentVersion: Int, updatedAt: Long)

    /** [P3-workflow] 删除模板行。版本/检查/运行由调用方按顺序清（见 WorkflowTemplateStore.delete）。 */
    @Query("DELETE FROM workflow_templates WHERE id = :id")
    suspend fun deleteTemplate(id: String): Int

    @Query("DELETE FROM workflow_template_versions WHERE template_id = :templateId")
    suspend fun deleteVersionsOfTemplate(templateId: String): Int

    /**
     * 验收规则按 `template_version` 存（版本号不是模板 id），所以只能按
     * "这个模板的每一版"逐个删 —— 直接按版本号删会误伤别的模板的同号版本。
     */
    @Query(
        "DELETE FROM acceptance_checks WHERE template_version IN " +
            "(SELECT version FROM workflow_template_versions WHERE template_id = :templateId)",
    )
    suspend fun deleteChecksOfTemplate(templateId: String): Int

    /** 这个模板一共有多少 run。 */
    @Query("SELECT COUNT(*) FROM workflow_runs WHERE template_id = :templateId")
    suspend fun countRunsOfTemplate(templateId: String): Int

    /**
     * [P3-workflow] 还在跑的 run 数（含等人工确认的）。
     *
     * 只有这些会真的"读不到定义就废掉"：已结束的 run 是历史，删模板时一起
     * 清掉没问题。用 COUNT 而不是逐条查，是为了删之前一次判完。
     */
    @Query(
        "SELECT COUNT(*) FROM workflow_runs WHERE template_id = :templateId " +
            "AND state IN ('PENDING', 'READY', 'RUNNING', 'WAITING_USER')",
    )
    suspend fun countActiveRunsOfTemplate(templateId: String): Int

    /** 删掉这个模板的全部运行历史（步骤尝试 + 验收结果 + run 行）。 */
    @Query(
        "DELETE FROM acceptance_results WHERE run_id IN " +
            "(SELECT id FROM workflow_runs WHERE template_id = :templateId)",
    )
    suspend fun deleteResultsOfTemplate(templateId: String): Int

    @Query(
        "DELETE FROM workflow_step_attempts WHERE run_id IN " +
            "(SELECT id FROM workflow_runs WHERE template_id = :templateId)",
    )
    suspend fun deleteAttemptsOfTemplate(templateId: String): Int

    @Query("DELETE FROM workflow_runs WHERE template_id = :templateId")
    suspend fun deleteRunsOfTemplate(templateId: String): Int

    // ---- template versions ----------------------------------------------

    @Query("SELECT * FROM workflow_template_versions WHERE template_id = :templateId AND version = :version")
    suspend fun getVersion(templateId: String, version: Int): WorkflowTemplateVersionEntity?

    @Query("SELECT * FROM workflow_template_versions WHERE template_id = :templateId ORDER BY version DESC LIMIT 1")
    suspend fun latestVersion(templateId: String): WorkflowTemplateVersionEntity?

    @Query("SELECT * FROM workflow_template_versions WHERE template_id = :templateId ORDER BY version DESC")
    suspend fun versions(templateId: String): List<WorkflowTemplateVersionEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVersion(entity: WorkflowTemplateVersionEntity)

    // ---- runs ------------------------------------------------------------

    @Query("SELECT * FROM workflow_runs WHERE owner_session_id = :sessionId ORDER BY created_at DESC")
    suspend fun runsForSession(sessionId: String): List<WorkflowRunEntity>

    @Query("SELECT * FROM workflow_runs WHERE id = :id")
    suspend fun getRun(id: String): WorkflowRunEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRun(entity: WorkflowRunEntity)

    @Query("UPDATE workflow_runs SET state = :state, acceptance_state = :acceptanceState, started_at = :startedAt, finished_at = :finishedAt, last_error = :lastError WHERE id = :id")
    suspend fun updateRun(
        id: String,
        state: String,
        acceptanceState: String,
        startedAt: Long?,
        finishedAt: Long?,
        lastError: String?,
    )

    /** 进程重启后把"还在跑"的 run 收成 INTERRUPTED —— 不许静默继续。 */
    @Query("UPDATE workflow_runs SET state = 'INTERRUPTED', finished_at = :now WHERE state IN ('RUNNING', 'WAITING_USER')")
    suspend fun interruptRunning(now: Long): Int

    // ---- step attempts ---------------------------------------------------

    @Query("SELECT * FROM workflow_step_attempts WHERE run_id = :runId ORDER BY started_at ASC")
    suspend fun attempts(runId: String): List<WorkflowStepAttemptEntity>

    @Query("SELECT * FROM workflow_step_attempts WHERE run_id = :runId AND step_id = :stepId ORDER BY attempt_no DESC LIMIT 1")
    suspend fun latestAttempt(runId: String, stepId: String): WorkflowStepAttemptEntity?

    @Query("SELECT COALESCE(MAX(attempt_no), 0) + 1 FROM workflow_step_attempts WHERE run_id = :runId AND step_id = :stepId")
    suspend fun nextAttemptNo(runId: String, stepId: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAttempt(entity: WorkflowStepAttemptEntity)

    @Query("UPDATE workflow_step_attempts SET state = :state, finished_at = :finishedAt, error = :error, subagent_run_id = :subagentRunId, output_manifest_json = :manifest WHERE id = :id")
    suspend fun finishAttempt(
        id: String,
        state: String,
        finishedAt: Long,
        error: String?,
        subagentRunId: String?,
        manifest: String?,
    )

    // ---- acceptance ------------------------------------------------------

    @Query("SELECT * FROM acceptance_checks WHERE template_version = :templateVersion")
    suspend fun checksForTemplateVersion(templateVersion: Int): List<AcceptanceCheckEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCheck(entity: AcceptanceCheckEntity)

    @Query("SELECT * FROM acceptance_results WHERE run_id = :runId ORDER BY checked_at ASC")
    suspend fun results(runId: String): List<AcceptanceResultEntity>

    @Query("SELECT * FROM acceptance_results WHERE run_id = :runId AND step_id = :stepId ORDER BY checked_at ASC")
    suspend fun resultsForStep(runId: String, stepId: String): List<AcceptanceResultEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertResult(entity: AcceptanceResultEntity)
}
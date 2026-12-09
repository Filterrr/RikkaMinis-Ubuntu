package com.openminis.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * [P3-workflow] 工作流与验收的六张表实体。
 *
 * 与 DDL 的契约见 `workflow/WorkflowSchema`：列名、顺序、索引名必须逐字
 * 一致，Room 打开时校验；不一致就是启动崩，属于最坏的发布事故。
 */

@Entity(tableName = "workflow_templates")
data class WorkflowTemplateEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String?,
    @ColumnInfo(name = "current_version") val currentVersion: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(
    tableName = "workflow_template_versions",
    indices = [
        Index(
            value = ["template_id", "version"],
            unique = true,
            name = "index_workflow_template_versions_template_id_version",
        ),
    ],
)
data class WorkflowTemplateVersionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "template_id") val templateId: String,
    val version: Int,
    @ColumnInfo(name = "definition_json") val definitionJson: String,
    @ColumnInfo(name = "content_sha256") val contentSha256: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "created_by") val createdBy: String?,
    /** 当时的工具权限形状；变了就不能静默自动跑。 */
    @ColumnInfo(name = "permission_fingerprint") val permissionFingerprint: String?,
)

@Entity(
    tableName = "workflow_runs",
    indices = [
        Index(value = ["owner_session_id"], name = "index_workflow_runs_owner_session_id"),
    ],
)
data class WorkflowRunEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "template_id") val templateId: String,
    @ColumnInfo(name = "template_version") val templateVersion: Int,
    @ColumnInfo(name = "owner_session_id") val ownerSessionId: String,
    @ColumnInfo(name = "project_id") val projectId: String?,
    @ColumnInfo(name = "params_json") val paramsJson: String?,
    /** PENDING/READY/RUNNING/WAITING_USER/SUCCEEDED/FAILED/CANCELLED/INTERRUPTED */
    val state: String,
    /** NOT_RUN/CHECKING/PASS/FAIL/ERROR —— 与 state 是**两套**状态机 */
    @ColumnInfo(name = "acceptance_state") val acceptanceState: String,
    @ColumnInfo(name = "budget_json") val budgetJson: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "started_at") val startedAt: Long?,
    @ColumnInfo(name = "finished_at") val finishedAt: Long?,
    @ColumnInfo(name = "last_error") val lastError: String?,
)

@Entity(
    tableName = "workflow_step_attempts",
    indices = [
        Index(
            value = ["run_id", "step_id", "attempt_no"],
            unique = true,
            name = "index_workflow_step_attempts_run_step_attempt",
        ),
    ],
)
data class WorkflowStepAttemptEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "run_id") val runId: String,
    @ColumnInfo(name = "step_id") val stepId: String,
    @ColumnInfo(name = "attempt_no") val attemptNo: Int,
    /** SUBAGENT / MANUAL —— v1 只有这两种执行方式。 */
    @ColumnInfo(name = "execution_kind") val executionKind: String,
    @ColumnInfo(name = "subagent_run_id") val subagentRunId: String?,
    @ColumnInfo(name = "input_sha256") val inputSha256: String?,
    @ColumnInfo(name = "output_manifest_json") val outputManifestJson: String?,
    val state: String,
    @ColumnInfo(name = "idempotency_key") val idempotencyKey: String?,
    @ColumnInfo(name = "started_at") val startedAt: Long?,
    @ColumnInfo(name = "finished_at") val finishedAt: Long?,
    val error: String?,
)

@Entity(
    tableName = "acceptance_checks",
    indices = [
        Index(value = ["template_version"], name = "index_acceptance_checks_template_version"),
    ],
)
data class AcceptanceCheckEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "template_version") val templateVersion: Int,
    @ColumnInfo(name = "check_id") val checkId: String,
    /** file_exists / sha256_equals / json_assert / csv_shape / text_contains */
    val kind: String,
    @ColumnInfo(name = "spec_json") val specJson: String,
)

@Entity(
    tableName = "acceptance_results",
    indices = [
        Index(value = ["run_id"], name = "index_acceptance_results_run_id"),
    ],
)
data class AcceptanceResultEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "run_id") val runId: String,
    @ColumnInfo(name = "step_id") val stepId: String?,
    @ColumnInfo(name = "attempt_no") val attemptNo: Int?,
    @ColumnInfo(name = "check_id") val checkId: String,
    @ColumnInfo(name = "check_version") val checkVersion: Int,
    /** PASS / FAIL / ERROR / SKIPPED */
    val verdict: String,
    @ColumnInfo(name = "evidence_sha256") val evidenceSha256: String?,
    val detail: String?,
    @ColumnInfo(name = "checked_at") val checkedAt: Long,
)
package com.openminis.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * [P0-artifacts] 成果主表。一条 = 一个会话里一个相对路径的"当前状态"。
 *
 * 版本历史不在这一行里 —— 这里只放 head 指针需要的字段（当前 sha/size），
 * 历史在 [ArtifactVersionEntity]。为什么不把最新版本外键指过来：写入路径
 * 要先插版本再更新主表，两个方向都行，但外键会让"先删版本再重建"变复杂，
 * 而版本本来就不该删。用 (session_id, rel_path) 唯一索引保证一个路径一条
 * 主记录。
 *
 * `project_id` 允许为空：P0 还没有项目空间（P2 才有），给未来留位；旧调用
 * 方写 null 不影响任何查询。
 */
@Entity(
    tableName = "artifacts",
    indices = [
        Index(
            value = ["session_id", "rel_path"],
            unique = true,
            name = "index_artifacts_session_id_rel_path",
        ),
        Index(value = ["project_id"], name = "index_artifacts_project_id"),
        Index(value = ["sha256"], name = "index_artifacts_sha256"),
    ],
)
data class ArtifactEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "project_id") val projectId: String?,
    @ColumnInfo(name = "session_id") val sessionId: String,
    /** SESSION_WORKSPACE | PROJECT_ROOT —— 判定路径归属，绝不混用。 */
    @ColumnInfo(name = "managed_root") val managedRoot: String,
    @ColumnInfo(name = "rel_path") val relPath: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    val mime: String?,
    val size: Long,
    val sha256: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long? = null,
    @ColumnInfo(name = "last_run_id") val lastRunId: String? = null,
)

/**
 * [P0-artifacts] 不可变版本链：每个 (artifact_id, seq) 唯一，追加不覆盖。
 *
 * `state` 是**这条版本内容**的可信度，不是当前文件的。回滚前必须确认
 * `blob_ref` 可读；blob 缺失时状态是 EXPIRED，UI 不许显示"可回滚"。
 */
@Entity(
    tableName = "artifact_versions",
    indices = [
        Index(
            value = ["artifact_id", "seq"],
            unique = true,
            name = "index_artifact_versions_artifact_id_seq",
        ),
        Index(value = ["sha256"], name = "index_artifact_versions_sha256"),
    ],
)
data class ArtifactVersionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "artifact_id") val artifactId: String,
    /** 从 1 开始，按链递增；并发写者拿到同一个 seq 必须硬失败。 */
    val seq: Int,
    @ColumnInfo(name = "parent_version_id") val parentVersionId: String?,
    val sha256: String,
    val size: Long,
    @ColumnInfo(name = "blob_ref") val blobRef: String?,
    /** TOOL_WRITE | SUBAGENT_REGISTER | SCAN_DIFF | USER_EDIT | ROLLBACK */
    @ColumnInfo(name = "captured_by") val capturedBy: String,
    @ColumnInfo(name = "captured_at") val capturedAt: Long,
    /** VERIFIED | UNVERIFIED | PARTIAL | EXPIRED */
    val state: String,
)

/**
 * [P0-artifacts] 一次观测产生的变更集合。`run_id` 可空（老数据/手工观测），
 * `completeness` 明确记录这次 diff 是否完整 —— PARTIAL 不是错误，是诚实的边界。
 */
@Entity(
    tableName = "artifact_change_sets",
    indices = [
        Index(
            value = ["session_id", "created_at"],
            name = "index_artifact_change_sets_session_id_created_at",
        ),
    ],
)
data class ArtifactChangeSetEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "project_id") val projectId: String?,
    @ColumnInfo(name = "session_id") val sessionId: String,
    @ColumnInfo(name = "run_id") val runId: String?,
    /** TOOL_WRITE | SUBAGENT_REGISTER | SCAN_DIFF | USER_EDIT | ROLLBACK */
    val source: String,
    @ColumnInfo(name = "observed_from") val observedFrom: Long,
    @ColumnInfo(name = "observed_to") val observedTo: Long,
    /** COMPLETE | PARTIAL | FAILED */
    val completeness: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/**
 * [P0-artifacts] 变更集里的一条路径结论。
 *
 * `before_absent` / `after_absent` 必须显式存：单靠 sha 为 NULL 无法区分
 * "之前不存在"和"之前读失败"。回滚就是靠这两个标志决定"删掉"还是"写回"，
 * 猜错一次就是数据丢失。
 */
@Entity(
    tableName = "artifact_changes",
    primaryKeys = ["change_set_id", "rel_path"],
    indices = [
        Index(value = ["change_set_id"], name = "index_artifact_changes_change_set_id"),
    ],
)
data class ArtifactChangeEntity(
    @ColumnInfo(name = "change_set_id") val changeSetId: String,
    @ColumnInfo(name = "rel_path") val relPath: String,
    /** ADD | MODIFY | DELETE | RENAME_AS_ADD_DELETE */
    @ColumnInfo(name = "change_kind") val changeKind: String,
    @ColumnInfo(name = "before_sha") val beforeSha: String?,
    @ColumnInfo(name = "after_sha") val afterSha: String?,
    @ColumnInfo(name = "before_absent") val beforeAbsent: Boolean,
    @ColumnInfo(name = "after_absent") val afterAbsent: Boolean,
)

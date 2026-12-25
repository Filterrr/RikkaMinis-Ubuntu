package com.openminis.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * [P2-project-space] 项目。一条 = 一个用户可命名的上下文容器：固定绑定
 * 工作目录（会话 workspace 下的 `projects/<id>`）、说明、默认模型、记忆
 * 开关、Skills 白名单。
 *
 * 为什么 `workspace_subdir` 也落库而不是每次由 id 推导：将来 v2 要允许
 * 项目指向外部挂载目录，那时 subdir 就不再等于 `projects/<id>`。现在先存
 * 下来，读取方一律用存的值 + 路径策略复核，不假设推导规则。
 *
 * `archived_at` 非空 = 已归档。归档**不删文件**，只是从列表里收起 ——
 * 删除项目是另一条需要二次确认的路径（见 ProjectStore.delete）。
 */
@Entity(
    tableName = "projects",
    indices = [
        Index(value = ["archived_at"], name = "index_projects_archived_at"),
    ],
)
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String?,
    @ColumnInfo(name = "workspace_subdir") val workspaceSubdir: String,
    @ColumnInfo(name = "default_model_binding") val defaultModelBinding: String?,
    /** 1 = 记忆开，0 = 关。默认开，跟会话级的默认一致。 */
    @ColumnInfo(name = "memory_enabled") val memoryEnabled: Int = 1,
    /** Skills 白名单 JSON；NULL = 不限。 */
    @ColumnInfo(name = "skills_allow_json") val skillsAllowJson: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "archived_at") val archivedAt: Long? = null,
    /**
     * [P-project-defaults] 项目默认思考强度（ThinkingLevel.name，如 "HIGH"）。
     * NULL = 不指定 —— 新会话沿用分组/全局默认，而不是被项目强制成 OFF。
     * 读取一律走 [com.openminis.app.data.model.ThinkingLevel.parseOrNull]，
     * 未知值当没配，绝不抛异常。
     */
    @ColumnInfo(name = "default_thinking_level") val defaultThinkingLevel: String? = null,
) {
    val isArchived: Boolean get() = archivedAt != null
    val memoryOn: Boolean get() = memoryEnabled != 0
}
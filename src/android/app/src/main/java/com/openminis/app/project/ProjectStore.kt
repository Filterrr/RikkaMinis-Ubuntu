package com.openminis.app.project

import android.content.Context
import com.openminis.app.artifacts.ArtifactPathPolicy
import com.openminis.app.data.db.ProjectDao
import com.openminis.app.data.db.ProjectEntity
import java.io.File
import java.util.UUID

/**
 * [P2-project-space] 项目仓库。
 *
 * 三条必须在实现里钉住的语义：
 *
 * 1. **删除 ≠ 归档**。归档只把行从列表收起（`archived_at`），文件一个不动；
 *    删除会解绑全部成员会话并删行 —— 但**仍然不删文件**。项目目录里可能是
 *    用户几个月的工作，删一行元数据是一回事，删磁盘是另一回事，后者必须
 *    由用户显式在存储页做。
 * 2. **删除项目必须解绑会话**。留着 `project_id` 指向已删项目，会话筛选
 *    永远查不到它，但会话本身还活着 —— 这是最难查的那种"数据看起来还在
 *    但界面找不到"的 bug。
 * 3. **重名不禁止**。理由和 FolderEntity 一样：两个设备/两个时间点都能建
 *    "工作"，重名禁止会把一次改名变成身份变更。查找一律按 id。
 */
class ProjectStore(
    private val context: Context,
    private val dao: ProjectDao,
) {

    sealed interface Result<out T> {
        data class Ok<T>(val value: T) : Result<T>
        data class Rejected(val reason: String) : Result<Nothing>
    }

    data class Draft(
        val name: String,
        val description: String? = null,
        val defaultModelBinding: String? = null,
        val memoryEnabled: Boolean = true,
        val skillsAllowJson: String? = null,
    )

    suspend fun listActive(): List<ProjectEntity> = dao.listActive()

    suspend fun get(id: String): ProjectEntity? = dao.get(id)

    suspend fun create(draft: Draft, now: Long = System.currentTimeMillis()): Result<ProjectEntity> {
        val name = ProjectPolicy.normalizeName(draft.name)
            ?: return Result.Rejected("invalid project name")
        val id = UUID.randomUUID().toString()
        val subdir = ProjectPolicy.workspaceSubdir(id)
            ?: return Result.Rejected("cannot derive workspace subdir for $id")
        val entity = ProjectEntity(
            id = id,
            name = name,
            description = ProjectPolicy.normalizeDescription(draft.description),
            workspaceSubdir = subdir,
            defaultModelBinding = draft.defaultModelBinding,
            memoryEnabled = if (draft.memoryEnabled) 1 else 0,
            skillsAllowJson = draft.skillsAllowJson,
            createdAt = now,
            updatedAt = now,
            archivedAt = null,
        )
        return try {
            dao.insert(entity)
            Result.Ok(entity)
        } catch (e: Exception) {
            // 主键冲突/磁盘满都在这里，不吞成"成功"。
            Result.Rejected(e.message ?: "failed to create project")
        }
    }

    suspend fun update(id: String, draft: Draft, now: Long = System.currentTimeMillis()): Result<ProjectEntity> {
        val existing = dao.get(id) ?: return Result.Rejected("project not found: $id")
        val name = ProjectPolicy.normalizeName(draft.name)
            ?: return Result.Rejected("invalid project name")
        dao.update(
            id = id,
            name = name,
            description = ProjectPolicy.normalizeDescription(draft.description),
            modelBinding = draft.defaultModelBinding,
            memoryEnabled = if (draft.memoryEnabled) 1 else 0,
            skillsAllowJson = draft.skillsAllowJson,
            updatedAt = now,
        )
        return Result.Ok(
            existing.copy(
                name = name,
                description = ProjectPolicy.normalizeDescription(draft.description),
                defaultModelBinding = draft.defaultModelBinding,
                memoryEnabled = if (draft.memoryEnabled) 1 else 0,
                skillsAllowJson = draft.skillsAllowJson,
                updatedAt = now,
            ),
        )
    }

    /** 归档：从列表收起，文件与会话绑定都不动。 */
    suspend fun archive(id: String, now: Long = System.currentTimeMillis()): Result<ProjectEntity> {
        val existing = dao.get(id) ?: return Result.Rejected("project not found: $id")
        dao.setArchived(id, now, now)
        return Result.Ok(existing.copy(archivedAt = now, updatedAt = now))
    }

    suspend fun unarchive(id: String, now: Long = System.currentTimeMillis()): Result<ProjectEntity> {
        val existing = dao.get(id) ?: return Result.Rejected("project not found: $id")
        dao.setArchived(id, null, now)
        return Result.Ok(existing.copy(archivedAt = null, updatedAt = now))
    }

    /**
     * 删除项目元数据。会话一律解绑（`project_id = NULL`），**文件不删**。
     * 返回被解绑的会话数，让 UI 能如实告诉用户"有 N 个会话被移出项目"。
     */
    suspend fun delete(id: String): Result<Int> {
        val existing = dao.get(id) ?: return Result.Rejected("project not found: $id")
        val bound = dao.countSessionsInProject(existing.id)
        dao.unbindAllSessions(existing.id)
        dao.delete(existing.id)
        return Result.Ok(bound)
    }

    /** 会话 -> 项目绑定。projectId 为 null = 移出项目。 */
    suspend fun bindSession(sessionId: String, projectId: String?): Result<Unit> {
        if (projectId != null && dao.get(projectId) == null) {
            return Result.Rejected("project not found: $projectId")
        }
        dao.bindSession(sessionId, projectId)
        return Result.Ok(Unit)
    }

    suspend fun sessionsInProject(projectId: String) = dao.sessionsInProject(projectId)

    /**
     * 项目根目录（host File）。路径策略复核过，越界/链接返回 null。
     * 目录不存在时**不自动创建** —— 创建工作区是会话启动时的事，看列表不该
     * 顺手在磁盘上留空目录。
     */
    fun projectRoot(sessionWorkspace: File, project: ProjectEntity): File? {
        val base = try {
            sessionWorkspace.canonicalFile
        } catch (e: Exception) {
            return null
        }
        if (!base.isDirectory) return null
        val relative = ArtifactPathPolicy.normalizeRelative(project.workspaceSubdir) ?: return null
        return ArtifactPathPolicy.resolveDirectoryWithin(base, relative)
    }

    /** 生成注入用的提示词片段；名字非法或没说明就返回 header 一行。 */
    fun promptFragment(project: ProjectEntity): String? {
        val name = ProjectPolicy.normalizeName(project.name) ?: return null
        return ProjectPolicy.promptFragment(
            name = name,
            description = project.description,
            memoryEnabled = project.memoryOn,
        )
    }
}
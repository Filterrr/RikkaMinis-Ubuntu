package com.openminis.app.project

import android.content.Context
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
        /** [P-project-defaults] 项目默认思考强度（ThinkingLevel.name）；null = 不指定。 */
        val defaultThinkingLevel: String? = null,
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
            defaultThinkingLevel = ProjectPolicy.normalizeThinkingLevel(draft.defaultThinkingLevel),
        )
        return try {
            dao.insert(entity)
            // [P2-project-space-fix] 建完行就把目录建出来。没有目录的项目
            // 等于一个"看起来存在、点进去什么都没有"的空壳 —— 而目录是
            // 跨会话共享的物理根，模型要靠它落产物。
            if (ProjectPolicy.ensureProjectRoot(context.filesDir, id) == null) {
                // 目录建不出来（权限/磁盘满）就别留下一个假项目。
                runCatching { dao.delete(id) }
                return Result.Rejected("无法创建项目目录（存储不可用）")
            }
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
        val thinking = ProjectPolicy.normalizeThinkingLevel(draft.defaultThinkingLevel)
        dao.update(
            id = id,
            name = name,
            description = ProjectPolicy.normalizeDescription(draft.description),
            modelBinding = draft.defaultModelBinding,
            thinkingLevel = thinking,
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
                defaultThinkingLevel = thinking,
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
        // 顺序不能反：先解绑再删行。反过来的话，删行成功而解绑失败会留下
        // 一批 project_id 指向不存在项目的会话 —— 界面找不到、数据还在，
        // 是最难查的那种脏数据。
        return try {
            // Retire app-private learned data, never user workspace files. Do not let a
            // cancelled UI interrupt cleanup between detaching sessions and deleting the row.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                val root = context.noBackupFilesDir
                com.openminis.app.conversation.ProjectMemorySpace.retire(
                    root, existing.id,
                    prepare = {
                        dao.unbindAllSessions(existing.id)
                    },
                    purgeLessons = {
                        com.openminis.app.conversation.ProjectReplies.retireLegacy(root, existing.id)
                        com.openminis.app.data.db.ProjectLessonDatabase.purge(context, existing.id)
                        com.openminis.app.data.db.ProjectReplyDatabase.purge(context, existing.id)
                    },
                    finish = { dao.delete(existing.id) },
                )
            }
            Result.Ok(bound)
        } catch (e: Exception) {
            Result.Rejected(e.message ?: "failed to delete project")
        }
    }

    /** 会话 -> 项目绑定。projectId 为 null = 移出项目。 */
    /**
     * 会话 -> 项目绑定。projectId 为 null = 移出项目。
     *
     * [P2-project-space-fix] 必须确认会话行真的存在。原来 UPDATE 命中 0 行
     * 也返回 Ok —— 草稿会话（`__new__…`）打开项目选择器时，用户看到
     * "绑定成功"、界面返回，但一行都没改，绑定静默丢失。
     */
    suspend fun bindSession(sessionId: String, projectId: String?): Result<Unit> {
        if (projectId != null && dao.get(projectId) == null) {
            return Result.Rejected("project not found: $projectId")
        }
        val applied = dao.bindSession(sessionId, projectId)
        if (applied == 0) {
            return Result.Rejected("会话还不存在（草稿），先发一条消息再归入项目")
        }
        return Result.Ok(Unit)
    }

    suspend fun sessionsInProject(projectId: String) = dao.sessionsInProject(projectId)

    /**
     * 项目根目录（host File）。路径策略复核过，越界/链接返回 null。
     * 目录不存在时**不自动创建** —— 创建工作区是会话启动时的事，看列表不该
     * 顺手在磁盘上留空目录。
     */
    fun projectRoot(project: ProjectEntity): File? =
        ProjectPolicy.resolveProjectRoot(context.filesDir, project.id)

    /**
     * [P2-project-space-fix] 确保项目目录存在。**只在明确要落盘时调用** ——
     * 列表页不该顺手在磁盘上留空目录。
     */
    fun ensureProjectRoot(project: ProjectEntity): File? =
        ProjectPolicy.ensureProjectRoot(context.filesDir, project.id)

    /** 生成注入用的提示词片段；名字非法或没说明就返回 header 一行。 */
    fun promptFragment(project: ProjectEntity): String? {
        val name = ProjectPolicy.normalizeName(project.name) ?: return null
        return ProjectPolicy.promptFragment(
            name = name,
            description = project.description,
            memoryEnabled = project.memoryOn,
            projectId = project.id,
        )
    }
}
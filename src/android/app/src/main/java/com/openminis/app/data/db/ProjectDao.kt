package com.openminis.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {

    @Query("SELECT * FROM projects WHERE archived_at IS NULL ORDER BY updated_at DESC")
    suspend fun listActive(): List<ProjectEntity>

    @Query("SELECT * FROM projects WHERE archived_at IS NULL ORDER BY updated_at DESC")
    fun observeActive(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects ORDER BY updated_at DESC")
    suspend fun listAll(): List<ProjectEntity>

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun get(id: String): ProjectEntity?

    @Query("SELECT * FROM projects WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ProjectEntity)

    @Query(
        "UPDATE projects SET name = :name, description = :description, " +
            "default_model_binding = :modelBinding, default_thinking_level = :thinkingLevel, " +
            "memory_enabled = :memoryEnabled, " +
            "skills_allow_json = :skillsAllowJson, updated_at = :updatedAt WHERE id = :id",
    )
    suspend fun update(
        id: String,
        name: String,
        description: String?,
        modelBinding: String?,
        thinkingLevel: String?,
        memoryEnabled: Int,
        skillsAllowJson: String?,
        updatedAt: Long,
    )

    @Query("UPDATE projects SET archived_at = :archivedAt, updated_at = :updatedAt WHERE id = :id")
    suspend fun setArchived(id: String, archivedAt: Long?, updatedAt: Long)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun delete(id: String)

    // ---- sessions.project_id（MIGRATION_17_18）--------------------------

    /** 返回受影响行数：0 = 会话行不存在（草稿），调用方必须据此拒绝。 */
    @Query("UPDATE sessions SET project_id = :projectId WHERE id = :sessionId")
    suspend fun bindSession(sessionId: String, projectId: String?): Int

    @Query("SELECT * FROM sessions WHERE project_id = :projectId ORDER BY updated_at DESC")
    suspend fun sessionsInProject(projectId: String): List<ChatSessionEntity>

    /** 项目成员页实时刷新；子代理会话仍隐藏，空的根会话不该被消息数门槛吞掉。 */
    @Query("SELECT * FROM sessions WHERE project_id = :projectId AND parent_session_id IS NULL ORDER BY updated_at DESC")
    fun observeRootSessionsInProject(projectId: String): Flow<List<ChatSessionEntity>>

    @Query("SELECT COUNT(*) FROM sessions WHERE project_id = :projectId")
    suspend fun countSessionsInProject(projectId: String): Int

    /** 删除项目前必须先把成员会话解绑，否则它们会指向一个不存在的项目。 */
    @Query("UPDATE sessions SET project_id = NULL WHERE project_id = :projectId")
    suspend fun unbindAllSessions(projectId: String)
}
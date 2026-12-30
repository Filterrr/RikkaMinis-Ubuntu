package com.openminis.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Metadata only. Never project the preview, unsent draft or any message text. */
data class ResumeRow(
    val id: String,
    val projectId: String,
    val title: String?,
    val updatedAt: Long,
    val tailId: String,
)

internal const val PROJECT_RESUME_SQL = """
    SELECT s.id, p.id AS projectId, substr(s.title, 1, 256) AS title,
           s.updated_at AS updatedAt, tail.id AS tailId
    FROM sessions s
    JOIN projects p ON p.id = s.project_id
    JOIN messages tail ON tail.session_id = s.id AND tail.sort_order = (
        SELECT MAX(m.sort_order) FROM messages m WHERE m.session_id = s.id
    )
    WHERE s.project_id = :projectId AND s.id != :currentId
      AND p.archived_at IS NULL AND p.memory_enabled != 0 AND s.memory_enabled != 0
      AND s.parent_session_id IS NULL AND (s.source IS NULL OR s.source = '' OR s.source LIKE 'fork:%')
      AND EXISTS (SELECT 1 FROM messages u WHERE u.session_id = s.id AND u.role = 'user')
      AND NOT EXISTS (SELECT 1 FROM messages c WHERE c.session_id = :currentId)
      AND ((:draft = 1 AND NOT EXISTS (SELECT 1 FROM sessions d WHERE d.id = :currentId)) OR
           (:draft = 0 AND EXISTS (SELECT 1 FROM sessions cur WHERE cur.id = :currentId
               AND cur.project_id = :projectId AND cur.memory_enabled != 0 AND cur.parent_session_id IS NULL)))
    ORDER BY s.updated_at DESC, s.id ASC
"""

@Dao
interface ProjectDao {
    @Query(PROJECT_RESUME_SQL)
    suspend fun resumeRows(projectId: String, currentId: String, draft: Boolean): List<ResumeRow>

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
    @Query("UPDATE sessions SET binding_epoch = CASE WHEN project_id IS :projectId THEN binding_epoch " +
        "ELSE lower(hex(randomblob(16))) END, project_id = :projectId WHERE id = :sessionId")
    suspend fun bindSession(sessionId: String, projectId: String?): Int

    @Query("SELECT * FROM sessions WHERE project_id = :projectId ORDER BY updated_at DESC")
    suspend fun sessionsInProject(projectId: String): List<ChatSessionEntity>

    /** 项目成员页实时刷新；子代理会话仍隐藏，空的根会话不该被消息数门槛吞掉。 */
    @Query("SELECT * FROM sessions WHERE project_id = :projectId AND parent_session_id IS NULL ORDER BY updated_at DESC")
    fun observeRootSessionsInProject(projectId: String): Flow<List<ChatSessionEntity>>

    @Query("SELECT COUNT(*) FROM sessions WHERE project_id = :projectId")
    suspend fun countSessionsInProject(projectId: String): Int

    /** 删除项目前必须先把成员会话解绑，否则它们会指向一个不存在的项目。 */
    @Query("UPDATE sessions SET binding_epoch = lower(hex(randomblob(16))), project_id = NULL WHERE project_id = :projectId")
    suspend fun unbindAllSessions(projectId: String)
}
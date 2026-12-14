package com.openminis.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * [P0-artifacts] 成果库 DAO。所有写入都是**追加**语义：
 *  - 版本用 ABORT 插入，同 (artifact_id, seq) 撞车必须报错，绝不 REPLACE；
 *  - 主表先用 [insertArtifact] + [updateArtifactHead] 两步，避免 REPLACE
 *    把 `created_at` 冲掉；
 *  - 变更行按 (change_set_id, rel_path) 主键 REPLACE，同一观测里重复结果
 *    以最后一次为准。
 */
@Dao
interface ArtifactDao {

    @Query("SELECT * FROM artifacts WHERE session_id = :sessionId AND deleted_at IS NULL ORDER BY rel_path ASC")
    suspend fun listArtifacts(sessionId: String): List<ArtifactEntity>

    @Query("SELECT * FROM artifacts WHERE session_id = :sessionId AND deleted_at IS NULL ORDER BY rel_path ASC")
    fun observeArtifacts(sessionId: String): Flow<List<ArtifactEntity>>

    @Query("SELECT DISTINCT LOWER(sha256) FROM artifact_versions")
    suspend fun allReferencedBlobHashes(): List<String>

    @Query("SELECT * FROM artifacts WHERE session_id = :sessionId AND rel_path = :relPath LIMIT 1")
    suspend fun findArtifact(sessionId: String, relPath: String): ArtifactEntity?

    @Query("SELECT * FROM artifacts WHERE id = :id")
    suspend fun getArtifact(id: String): ArtifactEntity?

    /**
     * [P0-artifacts-fix] 按 (session, id) 取，**归属不匹配就是 null**。
     *
     * 路由参数是两个独立字符串（`artifact_versions/{sessionId}/{artifactId}`），
     * 拼错了、或者以后多一个入口，就能把 A 会话成果的 relPath 拿去写 B 会话的
     * workspace —— 回滚和编辑都是真实写盘。成果 id 不该能跨会话寻址。
     */
    @Query("SELECT * FROM artifacts WHERE id = :id AND session_id = :sessionId")
    suspend fun getArtifactInSession(sessionId: String, id: String): ArtifactEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertArtifact(entity: ArtifactEntity)

    @Query(
        "UPDATE artifacts SET sha256 = :sha256, size = :size, updated_at = :updatedAt, " +
            "last_run_id = :runId, deleted_at = NULL WHERE id = :id",
    )
    suspend fun updateArtifactHead(
        id: String,
        sha256: String,
        size: Long,
        updatedAt: Long,
        runId: String?,
    )

    @Update
    suspend fun updateArtifact(entity: ArtifactEntity)

    /** [P2-project-space-fix] 受管根/项目归属变了（同一 relPath 换了根）。 */
    @Query(
        "UPDATE artifacts SET managed_root = :managedRoot, project_id = :projectId, " +
            "sha256 = :sha256, size = :size, updated_at = :updatedAt, deleted_at = NULL WHERE id = :id",
    )
    suspend fun updateArtifactRoot(
        id: String,
        managedRoot: String,
        projectId: String?,
        sha256: String,
        size: Long,
        updatedAt: Long,
    )

    /** 按项目列成果 —— 项目视图要用。 */
    @Query("SELECT * FROM artifacts WHERE project_id = :projectId AND deleted_at IS NULL ORDER BY rel_path ASC")
    suspend fun listByProject(projectId: String): List<ArtifactEntity>

    @Query("UPDATE artifacts SET deleted_at = :deletedAt, updated_at = :updatedAt WHERE id = :id")
    suspend fun markDeleted(id: String, deletedAt: Long, updatedAt: Long)

    // ---- versions -------------------------------------------------------

    @Query("SELECT * FROM artifact_versions WHERE artifact_id = :artifactId ORDER BY seq DESC LIMIT 1")
    suspend fun headVersion(artifactId: String): ArtifactVersionEntity?

    @Query("SELECT * FROM artifact_versions WHERE artifact_id = :artifactId ORDER BY seq DESC")
    suspend fun versionsDesc(artifactId: String): List<ArtifactVersionEntity>

    @Query("SELECT * FROM artifact_versions WHERE id = :id")
    suspend fun getVersion(id: String): ArtifactVersionEntity?

    @Query("SELECT * FROM artifact_versions WHERE artifact_id = :artifactId AND sha256 = :sha256 ORDER BY seq DESC LIMIT 1")
    suspend fun findVersionBySha(artifactId: String, sha256: String): ArtifactVersionEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVersion(entity: ArtifactVersionEntity)

    // ---- change sets ----------------------------------------------------

    @Query("SELECT * FROM artifact_change_sets WHERE session_id = :sessionId ORDER BY created_at DESC LIMIT 1")
    suspend fun latestChangeSet(sessionId: String): ArtifactChangeSetEntity?

    @Query(
        "SELECT * FROM artifact_change_sets WHERE session_id = :sessionId AND run_id = :runId " +
            "AND source = :source ORDER BY created_at DESC LIMIT 1",
    )
    suspend fun findChangeSet(sessionId: String, runId: String, source: String): ArtifactChangeSetEntity?

    @Query("SELECT * FROM artifact_change_sets WHERE id = :id")
    suspend fun getChangeSet(id: String): ArtifactChangeSetEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertChangeSet(entity: ArtifactChangeSetEntity)

    @Query("SELECT * FROM artifact_changes WHERE change_set_id = :changeSetId ORDER BY rel_path ASC")
    suspend fun changes(changeSetId: String): List<ArtifactChangeEntity>

    @Query("SELECT * FROM artifact_changes WHERE change_set_id = :changeSetId AND rel_path = :relPath")
    suspend fun findChange(changeSetId: String, relPath: String): ArtifactChangeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChange(entity: ArtifactChangeEntity)

    @Query("DELETE FROM artifact_changes WHERE change_set_id IN " +
        "(SELECT id FROM artifact_change_sets WHERE session_id = :sessionId)")
    suspend fun deleteChangesForSession(sessionId: String)

    @Query("DELETE FROM artifact_change_sets WHERE session_id = :sessionId")
    suspend fun deleteChangeSetsForSession(sessionId: String)

    @Query("DELETE FROM artifact_versions WHERE artifact_id IN " +
        "(SELECT id FROM artifacts WHERE session_id = :sessionId)")
    suspend fun deleteVersionsForSession(sessionId: String)

    @Query("DELETE FROM artifacts WHERE session_id = :sessionId")
    suspend fun deleteArtifactsForSession(sessionId: String)

    @Query("DELETE FROM artifact_changes WHERE change_set_id = :changeSetId AND rel_path = :relPath")
    suspend fun deleteChange(changeSetId: String, relPath: String)
}

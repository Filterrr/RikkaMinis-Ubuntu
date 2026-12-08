package com.openminis.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.SkipQueryVerification
import androidx.room.Transaction

/**
 * [T-session-search-fts] 搜索索引写入侧的队列条目。
 *
 * 为什么用「排队 + 排空」而不是在每条 INSERT/UPDATE 上同步写 FTS：
 * `messages` 的写入点有 4 处（appendMessage、批量恢复、ConfigBackup、
 * BackupImporter），任何一处漏写索引都会让搜索结果**静默缺条**——这种 bug
 * 比搜索慢可怕得多。触发器放在数据库层，写路径无从绕过；排空逻辑集中在
 * 一个事务里，失败可重试。
 */
data class PendingSearchRow(
    val rowid: Long,
    @ColumnInfo(name = "message_id") val messageId: String,
    @ColumnInfo(name = "session_id") val sessionId: String,
    val role: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "parts_json") val partsJson: String,
)

/**
 * [T-session-search-fts] 搜索结果行。只回传定位字段，正文由 Kotlin 侧从
 * parts_json 重新抽取——FTS 里不再存第二份用户可见全文。
 */
data class MessageSearchHit(
    @ColumnInfo(name = "message_id") val messageId: String,
    @ColumnInfo(name = "session_id") val sessionId: String,
    val role: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/**
 * [T-session-search-fts] `message_search*` 是 MIGRATION_15_16 手工建的 FTS4
 * 虚表，不是 Room 实体，编译期校验器看不到它，所以相关查询统一
 * [SkipQueryVerification]。跳过的是**编译期**校验，运行时行为由
 * `MessageSearchSqlIntegrationTest` 在真 SQLite 上逐条验证（DDL 与该测试
 * 逐字对齐；DDL 一漂移，测试先红）。
 */
@Dao
interface MessageSearchDao {

    /** 取出待索引消息（含正文，排空器需要重新生成索引词流）。 */
    @SkipQueryVerification
    @Query(
        """
        SELECT m.rowid AS rowid, m.id AS message_id, m.session_id AS session_id,
               m.role AS role, m.created_at AS created_at, m.parts_json AS parts_json
        FROM message_search_pending p
        JOIN messages m ON m.id = p.message_id
        ORDER BY p.enqueued_at ASC
        LIMIT :limit
        """,
    )
    suspend fun pendingBatch(limit: Int): List<PendingSearchRow>

    /**
     * 用子查询定位 rowid，保证「消息已被删除」时不会写出孤儿索引行。
     * 同一 rowid 的整行替换是原子的（实测旧 token 会被清掉）。
     */
    @SkipQueryVerification
    @Query(
        """
        INSERT OR REPLACE INTO message_search
            (rowid, body, plain, session_id, message_id, role, created_at)
        SELECT m.rowid, :body, :plain, m.session_id, m.id, m.role, m.created_at
        FROM messages m WHERE m.id = :messageId
        """,
    )
    suspend fun upsertIndex(messageId: String, body: String, plain: String)

    @SkipQueryVerification
    @Query("DELETE FROM message_search_pending WHERE message_id IN (:messageIds)")
    suspend fun clearPending(messageIds: List<String>)

    @SkipQueryVerification
    @Query("SELECT COUNT(*) FROM message_search_pending")
    suspend fun pendingCount(): Int

    /**
     * 正文被编辑成空（或整条只剩 tool_use）时，旧索引行必须一起删掉，
     * 否则旧关键词还能搜到这条消息。
     */
    @SkipQueryVerification
    @Query("DELETE FROM message_search WHERE message_id = :messageId")
    suspend fun deleteIndexFor(messageId: String)

    /** 按消息 id 取回正文，给 FTS 命中行做 snippet 用。 */
    @Query("SELECT parts_json FROM messages WHERE id = :id")
    suspend fun messagePartsById(id: String): String?

    /** 会话标题 + FTS 正文命中的会话列表（抽屉搜索用）。 */
    @SkipQueryVerification
    @Query(
        """
        SELECT DISTINCT s.* FROM sessions s
        WHERE s.title LIKE :pattern
           OR EXISTS (
                SELECT 1 FROM message_search
                WHERE message_search.session_id = s.id
                  AND message_search MATCH :match
           )
        ORDER BY s.updated_at DESC
        """,
    )
    suspend fun searchSessions(pattern: String, match: String): List<ChatSessionEntity>

    /** 正文命中的消息（CLI search 用）。 */
    @SkipQueryVerification
    @Query(
        """
        SELECT message_search.message_id AS message_id,
               message_search.session_id AS session_id,
               message_search.role AS role,
               message_search.created_at AS created_at
        FROM message_search
        WHERE message_search MATCH :match
        ORDER BY message_search.created_at DESC
        LIMIT :limit
        """,
    )
    suspend fun searchMessages(match: String, limit: Int): List<MessageSearchHit>

    /**
     * 一次性回填：把**所有**消息排进待索引队列。
     *
     * 只在「索引为空 + 消息表非空」时调用（升级到 v16 的第一次启动）。
     */
    @SkipQueryVerification
    @Query(
        """
        INSERT OR IGNORE INTO message_search_pending(message_id, enqueued_at)
        SELECT id, 0 FROM messages
        """,
    )
    suspend fun enqueueAllMessages()

    /** 索引行数（回填判断用）。 */
    @SkipQueryVerification
    @Query("SELECT COUNT(*) FROM message_search")
    suspend fun indexedRowCount(): Int

    /** 待索引队列是否还有残留。 */
    suspend fun hasPending(): Boolean = pendingCount() > 0

    /**
     * 单条消息同步索引：写索引行 + 出队，放在同一事务里。
     * 未命中消息（已被删除）时 upsert 的 SELECT 不产生行，天然 no-op。
     */
    @Transaction
    suspend fun indexOne(messageId: String, body: String, plain: String) {
        upsertIndex(messageId, body, plain)
        clearPending(listOf(messageId))
    }
}

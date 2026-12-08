package com.openminis.app.data.search

import com.openminis.app.data.db.MessageSearchDao

/**
 * [T-session-search-fts] 搜索索引的排空器。
 *
 * 触发器只负责「把 id 丢进队列」，真正生成索引词流要解析 parts_json，
 * SQL 干不了这事，所以放在 Kotlin 侧做成可重入的批量任务：
 *
 *  - 幂等：同一 message_id 反复排队只会覆盖同一行；
 *  - 可重试：排空失败整个事务回滚，队列不动，下次照常再跑；
 *  - 有界：一次只取 [BATCH_SIZE] 条，避免在应用启动时长时间占着 IO；
 *  - 静默降级：单条消息 parts_json 解析失败不影响整批。
 */
class MessageSearchIndexer(
    private val dao: MessageSearchDao,
    private val extractPlainText: (partsJson: String) -> String,
) {

    /**
     * 排空队列，最多处理 [maxBatches] 批。
     *
     * 返回值是实际索引的消息数，供调用方打点/日志。注意这是**尽力而为**：
     * 排空过程中如果用户同时写入新消息，新条目会在下一轮被处理，不需要
     * 在这里做无锁重试。
     */
    suspend fun drain(maxBatches: Int = DEFAULT_MAX_BATCHES): Int {
        var processed = 0
        repeat(maxBatches) {
            val batch = dao.pendingBatch(BATCH_SIZE)
            if (batch.isEmpty()) return processed
            val done = mutableListOf<String>()
            for (row in batch) {
                when (val action = MessageSearchPlan.planFor(row.partsJson, extractPlainText)) {
                    is MessageSearchPlan.Action.Drop ->
                        dao.deleteIndexFor(row.messageId)
                    is MessageSearchPlan.Action.Upsert ->
                        dao.upsertIndex(row.messageId, action.body, action.plain)
                }
                done += row.messageId
            }
            if (done.isNotEmpty()) dao.clearPending(done)
            processed += done.size
            // 取回的批比 BATCH_SIZE 小说明队列见底，不必再空转。
            if (batch.size < BATCH_SIZE) return processed
        }
        return processed
    }

    /** 单条同步索引（appendMessage 走出主路径时调用，让新消息立刻可搜）。 */
    suspend fun indexMessage(messageId: String, partsJson: String) {
        when (val action = MessageSearchPlan.planFor(partsJson, extractPlainText)) {
            is MessageSearchPlan.Action.Drop -> {
                dao.deleteIndexFor(messageId)
                dao.clearPending(listOf(messageId))
            }
            is MessageSearchPlan.Action.Upsert ->
                dao.indexOne(messageId, action.body, action.plain)
        }
    }

    companion object {
        /** 一批 200 条 ≈ 正常会话全部消息的一小半，单批耗时可忽略。 */
        const val BATCH_SIZE = 200

        /** 默认最多 50 批 = 1 万条，足够覆盖一次完整恢复导入。 */
        const val DEFAULT_MAX_BATCHES = 50

        /** 见 [MessageSearchPlan.DEFAULT_MAX_PLAIN_STORE]。 */
        const val MAX_PLAIN_STORE = MessageSearchPlan.DEFAULT_MAX_PLAIN_STORE
    }
}

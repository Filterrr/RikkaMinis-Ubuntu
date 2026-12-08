package com.openminis.app.data.search

/**
 * [T-session-search-fts] 索引器里「不该碰数据库」的那一半。
 *
 * 抽出来后可以纯 JVM 单测：给定 parts_json 与一个抽词函数，决定这条消息
 * 要不要建索引、索引正文是什么、plain 要截多长。数据库副作用留在
 * [MessageSearchIndexer] 里，那边由真实的 SQL 集成测试兜底。
 */
object MessageSearchPlan {

    /** 排空一条消息应该执行的动作。 */
    sealed interface Action {
        /** 建/更新索引。 */
        data class Upsert(val body: String, val plain: String) : Action

        /** 删除旧索引（正文已空，或只剩工具调用）。 */
        data object Drop : Action
    }

    /**
     * 决定一条消息的索引动作。
     *
     * 返回 [Action.Drop] 而不是 no-op 是关键：消息被编辑成空时，**必须**
     * 把旧索引行删掉，否则旧关键词还能搜到已删除的内容。
     */
    /**
     * `plain` 列只为「索引建好但 messages 行已被删」这种竞态窗口兜底，
     * 不需要存全文。4 KB 够定位上下文，又不至于让索引表放大一倍。
     */
    const val DEFAULT_MAX_PLAIN_STORE = 4096

    fun planFor(
        partsJson: String,
        extractPlainText: (String) -> String,
        maxPlainStore: Int = DEFAULT_MAX_PLAIN_STORE,
    ): Action {
        val plain = runCatching { extractPlainText(partsJson) }.getOrDefault("")
        if (plain.isBlank()) return Action.Drop
        val body = MessageSearchIndex.indexBodyCapped(plain)
        if (body.isBlank()) return Action.Drop
        return Action.Upsert(body, plain.take(maxPlainStore))
    }
}

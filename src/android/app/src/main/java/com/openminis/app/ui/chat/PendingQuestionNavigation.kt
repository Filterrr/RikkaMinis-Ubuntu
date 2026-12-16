package com.openminis.app.ui.chat

/**
 * [feat/assistant-question-badges] 待答问题的纯逻辑：计数、循环跳转、分组汇总。
 *
 * 全文件不 import 任何 Android / Room 类型 —— 本地 JVM harness 能直接编译跑，
 * 不用等 CI 的 25 步流水线来告诉我"除以零了"。
 */

/** 一条待答问题的定位坐标：属于哪个会话、哪张卡片。 */
internal data class PendingQuestionTarget(
    val sessionId: String,
    val questionId: String,
)

/** sessionId → 待答条数。空 sessionId 一律丢掉（草稿会话不该有行，但脏数据不配让 UI 崩）。 */
internal fun pendingQuestionCounts(targets: List<PendingQuestionTarget>): Map<String, Int> {
    if (targets.isEmpty()) return emptyMap()
    val out = LinkedHashMap<String, Int>()
    for (t in targets) {
        if (t.sessionId.isBlank()) continue
        out[t.sessionId] = (out[t.sessionId] ?: 0) + 1
    }
    return out
}

/**
 * 点一次「待回答问题」→ 下一张卡片，到尾回卷。
 * current < 0 表示还没跳过，第一次落在第 0 张；size <= 0 恒 0（调用方自己判空）。
 */
internal fun nextPendingQuestionIndex(current: Int, size: Int): Int {
    if (size <= 0) return 0
    if (current < 0) return 0
    return (current + 1) % size
}

/** 分组（置顶/今天/昨天/…）徽标：成员会话的待答条数之和。 */
internal fun groupPendingQuestionCount(sessionIds: List<String>, counts: Map<String, Int>): Int {
    if (sessionIds.isEmpty() || counts.isEmpty()) return 0
    var total = 0
    for (id in sessionIds) total += counts[id] ?: 0
    return total
}

/**
 * 待答卡片在消息 LazyColumn 里的下标。
 *
 * 卡片永远排在列表尾部：`… flatItems … [resume 横幅] → 问题卡片 × N → 底部哨兵`。
 * 所以从尾巴往回数最稳：最后一项是 ScrollBottomKey，紧挨它前面的 N 项就是问题卡片。
 * 头部那些「加载更早」/resume 横幅怎么变都不影响尾部偏移 —— 这就是不去数 flatItems
 * 的原因（数它就得跟着分片、工具折叠、流式 overlay 一起错）。
 *
 * @return null = 现在还不能跳（列表没量出来 / 下标越界），调用方该退到底部而不是瞎滚。
 */
internal fun pendingQuestionItemIndex(totalItems: Int, pendingCount: Int, questionIndex: Int): Int? {
    if (totalItems <= 0 || pendingCount <= 0) return null
    if (questionIndex < 0 || questionIndex >= pendingCount) return null
    val first = totalItems - 1 - pendingCount
    if (first < 0) return null
    val idx = first + questionIndex
    return if (idx in 0 until totalItems) idx else null
}

/** 除当前会话外，还有待答的会话数。 */
internal fun otherSessionPendingCount(counts: Map<String, Int>, currentSessionId: String): Int =
    counts.entries.count { it.key != currentSessionId && it.value > 0 }

/** 除当前会话外的待答总条数 —— 横幅上显示这个，比"几个对话"更直观。 */
internal fun otherSessionPendingTotal(counts: Map<String, Int>, currentSessionId: String): Int =
    counts.entries.sumOf { if (it.key != currentSessionId) it.value else 0 }

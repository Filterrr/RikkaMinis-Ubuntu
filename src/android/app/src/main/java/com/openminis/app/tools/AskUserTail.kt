package com.openminis.app.tools

/**
 * [T-ask-user-tail] "这一轮到底死没死"的判定 —— 从 ChatViewModel.loadSession
 * 的冷启动恢复检测里抽出来的纯逻辑，方便直接写单测。
 *
 * 为什么要单独抽：判定错了在 code review 里是看不见的。判成"没打断" → 恢复
 * 横幅再也不出现（真被系统杀掉的那一轮永远捡不回来）；判成"打断" → 横幅盖
 * 在一条还好好等着的提问上，用户一点就把 ask_user 重跑一遍，等于同一个问题
 * 问两遍。
 *
 * 移植自上游 1.15 的 InterruptedTailDetector.awaitsUserAnswer（那套是
 * agent/jobs 架构，本 fork 用的是 AskUserQueue，语义一样）。
 */
object AskUserTail {

    /**
     * 尾部那条 assistant 消息里的 tool_use，是否有仍然在等用户回答的提问。
     *
     * true = 不是"被打断"，是"正在等"：提问卡片本身就是可交互的出口，
     * 不该再叠加一个 Resume。
     *
     * @param toolUseIds 尾部 assistant 消息里所有 ToolUse.id
     * @param pendingAskToolIds 当前挂着待答、且带着 tool_use id 的提问集合
     */
    fun awaitsAnswer(toolUseIds: Collection<String>, pendingAskToolIds: Set<String>): Boolean {
        if (toolUseIds.isEmpty() || pendingAskToolIds.isEmpty()) return false
        return toolUseIds.any { it in pendingAskToolIds }
    }

    /**
     * 从待答提问队列里抠出 tool_use id 集合。没有携带 id 的老问题直接跳过：
     * 它们没法跟尾部对上，宁可退回"看起来像中断"的老行为，也不要误吞一个
     * 真被杀掉的轮次。
     */
    fun pendingToolIds(requests: List<AskUserRequest>): Set<String> =
        requests.mapNotNullTo(LinkedHashSet()) { request ->
            request.toolUseId?.takeIf { it.isNotEmpty() }
        }
}
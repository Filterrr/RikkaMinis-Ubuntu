package com.openminis.app.ui.project

/**
 * [P2-project-space] 项目绑定后刷新 ChatViewModel 提示词缓存的桥。
 *
 * 为什么需要一个全局 holder：项目选择器是导航层的独立路由，它手里没有
 * ChatViewModel 的引用（和 SubagentDetailScreen 拿不到 VM 是同一类问题）。
 * 不刷新的话，用户刚把会话归入项目、下一轮对话系统提示词里却没有项目
 * 上下文 —— 看起来像保存失败。
 *
 * 只在**当前打开的会话**匹配时调用，避免把别的会话的缓存改掉。
 */
object ProjectBindingBridge {

    /** 由 ChatScreen 在组合时登记；离开时清空（置 null）。 */
    @Volatile
    var onBound: ((sessionId: String, projectId: String?) -> Unit)? = null

    fun notifyBound(sessionId: String, projectId: String?) {
        onBound?.invoke(sessionId, projectId)
    }
}
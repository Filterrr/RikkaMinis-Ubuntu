package com.openminis.app.ui.chat

/**
 * [P4-workflow-fix] 会话级"还有人在写"的闸门。
 *
 * 回滚/编辑是破坏性操作：agent 正在流式跑、子代理正在写、终端里 `cat > f`
 * 还没结束的时候覆盖文件，会把别人正在写的内容吃掉，而且**不会**经过
 * `FileTransactions` 的锁（那套只协调同进程的文件工具）。
 *
 * 为什么不是从 ViewModel 直接查：成果页/编辑页是 nav 层路由，拿不到
 * `ChatViewModel`（每个会话一个，存在 [ChatViewModelStore] 里）。这里沿用
 * `ChatSubagentRunsHolder` 的手法 —— ChatScreen 在组合时把"当前会话忙不忙"
 * 登记进来，nav 层只读。
 *
 * 默认值必须是 **false**（不忙）：没打开任何聊天时，用户仍然可以回滚历史
 * 成果。但一旦某个会话登记过，就按它报告的状态走。
 */
object SessionWriteGate {

    @Volatile
    private var probe: ((String) -> Boolean)? = null

    /** 由 ChatScreen 在组合时登记；null = 没有任何会话在跑。 */
    fun install(check: ((String) -> Boolean)?) {
        probe = check
    }

    /** 这个会话现在有没有活跃写者（流式回复 / 子代理 / 终端）。 */
    fun isBusy(sessionId: String): Boolean {
        val p = probe ?: return false
        return try {
            p(sessionId)
        } catch (e: Exception) {
            // 探测失败时**保守拒绝**：宁可让用户等一下，也不能在不确定的情况下
            // 覆盖别人正在写的东西。
            true
        }
    }
}

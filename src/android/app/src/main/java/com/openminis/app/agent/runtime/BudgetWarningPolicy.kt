package com.openminis.app.agent.runtime

/**
 * 预算「提前预警」策略（纯 JVM、无 Android 依赖、可单测）。
 *
 * 为什么需要单独一层：
 *
 * 主循环原本只在预算**耗尽的那一刻**告知模型 —— deadline 到了就 break，
 * 轮次用完了就收尾。也就是说一个要跑 8 小时的活儿，在第 7 小时 59 分仍在
 * 按正常节奏干活，然后在毫无预兆的情况下被切断，交出一份半成品。
 * 用户看到的是「它自己停了」，模型看到的是「没有任何收敛机会」。
 *
 * 这里补的是**收敛窗口**：在触顶之前，按剩余比例分档，给模型递一条人话
 * 提醒，让它有机会收口（写结论、存进度、把未完成项写清楚）。
 *
 * 设计约束：
 *  - 只读 [RemainingBudget]，不持有状态，不阻断任何东西。真正的中断仍在
 *    主循环原本的位置，本类不改变任何上限。
 *  - 每个档位只提示一次（由调用方持有「已提示档位」，本类给出稳定 key）。
 *  - 比例阈值而不是绝对数字：8 小时保险丝和 10000 轮天花板用的是同一套
 *    逻辑，不必为每个维度手调常数。
 */
object BudgetWarningPolicy {

    /** 预警档位，从宽到紧。顺序即紧迫程度。 */
    enum class Level { NONE, EARLY, LATE, FINAL }

    /**
     * 剩余比例阈值。
     *
     * EARLY 取 20%：这是「还来得及调整方向」的窗口 —— 剩下五分之一的时间，
     * 够把当前子任务做完并把结论收拢，又不至于过早打断正常节奏。
     * LATE 取 5%：再不做收尾就真的交不出完整答案了。
     * FINAL 取 1%：只剩最后一句话的余量。
     */
    private const val EARLY_RATIO = 0.20
    private const val LATE_RATIO = 0.05
    private const val FINAL_RATIO = 0.01

    /**
     * 最低耗时门槛：剩余时间再紧，也要给模型留出至少这么多时间才值得提示。
     * 否则一条「你只剩 3 秒」的提示只会浪费一次请求。
     */
    private const val MIN_MS_FOR_WARNING = 60_000L

    /**
     * 判断当前应处于哪一档。
     *
     * [totalMillis] 为本轮 run 的总时长（deadline - startedAt）。为 0 或负数
     * （调用方没提供）时只看轮次维度，避免除零。
     */
    fun level(
        remaining: RemainingBudget,
        totalMillis: Long,
        totalTurns: Int,
    ): Level {
        if (remaining.isExpired) return Level.NONE // 已耗尽由主循环自己处理
        val byTime = timeLevel(remaining.millisRemaining, totalMillis)
        val byTurns = turnLevel(remaining.turnsRemaining, totalTurns)
        // 取更紧迫的那一档：任一个维度逼近上限都要收口。
        return if (byTime.ordinal >= byTurns.ordinal) byTime else byTurns
    }

    private fun timeLevel(remainingMs: Long, totalMs: Long): Level {
        if (totalMs <= 0L || remainingMs <= 0L) return Level.NONE
        if (remainingMs < MIN_MS_FOR_WARNING) return Level.NONE
        val ratio = remainingMs.toDouble() / totalMs.toDouble()
        return when {
            ratio <= FINAL_RATIO -> Level.FINAL
            ratio <= LATE_RATIO -> Level.LATE
            ratio <= EARLY_RATIO -> Level.EARLY
            else -> Level.NONE
        }
    }

    private fun turnLevel(remainingTurns: Int, totalTurns: Int): Level {
        if (totalTurns <= 0 || remainingTurns <= 0) return Level.NONE
        val ratio = remainingTurns.toDouble() / totalTurns.toDouble()
        return when {
            ratio <= FINAL_RATIO -> Level.FINAL
            ratio <= LATE_RATIO -> Level.LATE
            ratio <= EARLY_RATIO -> Level.EARLY
            else -> Level.NONE
        }
    }

    /**
     * 给模型的提醒正文。刻意说清「还剩多少」和「该做什么」，并明确这是
     * 提醒而非强制停止 —— 模型知道它是催化剂，不是催命符。
     */
    fun message(level: Level, remaining: RemainingBudget, totalMillis: Long): String? {
        val minutesLeft = if (totalMillis > 0L) remaining.millisRemaining / 60_000L else -1L
        val timePart = if (minutesLeft >= 0L) "约 $minutesLeft 分钟" else "本档剩余时间"
        return when (level) {
            Level.NONE -> null
            Level.EARLY ->
                "[BUDGET WARNING] 本轮预算已用掉约 80%（剩余 $timePart，" +
                    "${remaining.turnsRemaining} 轮）。这仍是提醒，不是强制停止。" +
                    "建议从现在起开始收敛：优先完成当前子任务，把结论和未完成项写清楚，" +
                    "非必要的探索先放弃。"
            Level.LATE ->
                "[BUDGET WARNING] 本轮预算只剩约 5%（剩余 $timePart，" +
                    "${remaining.turnsRemaining} 轮）。请立即收口：停止开启新方向，" +
                    "把已完成的内容整理成最终答复。"
            Level.FINAL ->
                "[BUDGET WARNING] 本轮预算即将耗尽（剩余 $timePart，" +
                    "${remaining.turnsRemaining} 轮）。现在只输出结论，不要再调用工具。"
        }
    }

    /** 稳定的去重 key：同一档位只提示一次。 */
    fun key(level: Level): String = "budget_warning_${level.name.lowercase()}"
}

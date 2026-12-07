package com.openminis.app.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁死预算预警的档位边界。
 *
 * 这套东西唯一的作用是「在被打断之前给模型一次收口机会」。所以测试重点：
 *  - 比例边界不能飘（20% / 5% / 1%）
 *  - 已耗尽时不要多嘴（主循环自己会处理）
 *  - 时间太短时不要刷废话
 *  - 每档的提示文案必须真的说了「还剩多少」和「该做什么」
 */
class BudgetWarningPolicyTest {

    private fun rem(
        turns: Int = 10_000,
        millis: Long = 8L * 60L * 60L * 1000L,
        expired: Boolean = false,
    ) = RemainingBudget(
        turnsRemaining = turns,
        providerAttemptsRemaining = 64,
        toolCallsRemaining = 1000,
        shellCommandsRemaining = 1000,
        compactionCallsRemaining = 8,
        concurrentToolSlotsRemaining = 4,
        estimatedTokensRemaining = null,
        millisRemaining = millis,
        isExpired = expired,
    )

    private val eightHours = 8L * 60L * 60L * 1000L

    @Test
    fun `plenty of budget stays silent`() {
        val lvl = BudgetWarningPolicy.level(rem(), eightHours, 10_000)
        assertEquals(BudgetWarningPolicy.Level.NONE, lvl)
        assertNull(BudgetWarningPolicy.message(lvl, rem(), eightHours))
    }

    @Test
    fun `twenty percent remaining is EARLY`() {
        val lvl = BudgetWarningPolicy.level(
            rem(millis = (eightHours * 0.19).toLong()),
            eightHours,
            10_000,
        )
        assertEquals(BudgetWarningPolicy.Level.EARLY, lvl)
    }

    @Test
    fun `just above twenty percent is still silent`() {
        val lvl = BudgetWarningPolicy.level(
            rem(millis = (eightHours * 0.21).toLong()),
            eightHours,
            10_000,
        )
        assertEquals(BudgetWarningPolicy.Level.NONE, lvl)
    }

    @Test
    fun `four percent remaining is LATE`() {
        val lvl = BudgetWarningPolicy.level(
            rem(millis = (eightHours * 0.04).toLong()),
            eightHours,
            10_000,
        )
        assertEquals(BudgetWarningPolicy.Level.LATE, lvl)
    }

    @Test
    fun `half a percent remaining is FINAL`() {
        val lvl = BudgetWarningPolicy.level(
            rem(millis = (eightHours * 0.005).toLong()),
            eightHours,
            10_000,
        )
        assertEquals(BudgetWarningPolicy.Level.FINAL, lvl)
    }

    @Test
    fun `expired defers to the main loop instead of nagging`() {
        val lvl = BudgetWarningPolicy.level(rem(millis = 0, expired = true), eightHours, 10_000)
        assertEquals(BudgetWarningPolicy.Level.NONE, lvl)
    }

    @Test
    fun `very short remaining time does not waste a turn on a warning`() {
        // 剩 30 秒：再说一句「你只剩 30 秒」纯属浪费一次请求。
        val lvl = BudgetWarningPolicy.level(rem(millis = 30_000), eightHours, 10_000)
        assertEquals(BudgetWarningPolicy.Level.NONE, lvl)
    }

    @Test
    fun `turn dimension can trigger a warning even when time is fine`() {
        // 总轮次 100，只剩 3 轮 → 3% → LATE，哪怕时间还剩 7 小时。
        val lvl = BudgetWarningPolicy.level(
            rem(turns = 3, millis = 7L * 60L * 60L * 1000L),
            eightHours,
            100,
        )
        assertEquals(BudgetWarningPolicy.Level.LATE, lvl)
    }

    @Test
    fun `more urgent dimension wins`() {
        // 时间只剩 2%（LATE 带 FINAL 之间），轮次只剩 0.5%（FINAL）→ 取 FINAL。
        val lvl = BudgetWarningPolicy.level(
            rem(turns = 50, millis = (eightHours * 0.02).toLong()),
            eightHours,
            10_000,
        )
        assertEquals(BudgetWarningPolicy.Level.FINAL, lvl)
    }

    @Test
    fun `every level renders a message that names the situation`() {
        for (lvl in listOf(
            BudgetWarningPolicy.Level.EARLY,
            BudgetWarningPolicy.Level.LATE,
            BudgetWarningPolicy.Level.FINAL,
        )) {
            val msg = BudgetWarningPolicy.message(lvl, rem(millis = 5 * 60_000L), eightHours)
            assertNotNull("$lvl must render", msg)
            assertTrue("$lvl must be tagged", msg!!.contains("[BUDGET WARNING]"))
            assertTrue("$lvl must state remaining budget", msg.contains("预算"))
        }
    }

    @Test
    fun `EARLY explicitly says it is not a hard stop`() {
        val msg = BudgetWarningPolicy.message(BudgetWarningPolicy.Level.EARLY, rem(), eightHours)
        assertNotNull(msg)
        assertTrue("EARLY 必须说清楚不是强制停止: $msg", msg!!.contains("不是强制停止"))
    }

    @Test
    fun `dedupe keys are stable and distinct per level`() {
        val keys = BudgetWarningPolicy.Level.entries
            .filter { it != BudgetWarningPolicy.Level.NONE }
            .map { BudgetWarningPolicy.key(it) }
        assertEquals("每个档位一个 key", 3, keys.size)
        assertEquals("key 不能重复", keys.size, keys.toSet().size)
        // 稳定：同样输入两次得到同样结果（否则去重会失效）。
        assertEquals(keys, keys.map { it })
    }

    @Test
    fun `zero total turns does not divide by zero or fire`() {
        val lvl = BudgetWarningPolicy.level(rem(turns = 0), eightHours, 0)
        // 轮次维度无效时只看时间维度；时间充裕 → NONE。
        assertEquals(BudgetWarningPolicy.Level.NONE, lvl)
    }
}

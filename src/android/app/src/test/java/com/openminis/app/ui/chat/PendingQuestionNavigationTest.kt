package com.openminis.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [feat/assistant-question-badges] 待答问题导航的纯逻辑测试。
 *
 * 这些函数决定「跳哪张卡片」「哪个会话画几个点」，算错就是用户被甩到
 * 别的位置或者徽标报错数字 —— 全是肉眼一时看不出来的那种错，必须钉住。
 */
class PendingQuestionNavigationTest {

    @Test
    fun `counts aggregate per session and drop blank ids`() {
        val counts = pendingQuestionCounts(
            listOf(
                PendingQuestionTarget("s1", "q1"),
                PendingQuestionTarget("s1", "q2"),
                PendingQuestionTarget("s2", "q3"),
                PendingQuestionTarget("", "q4"),
            ),
        )
        assertEquals(mapOf("s1" to 2, "s2" to 1), counts)
    }

    @Test
    fun `counts of empty input is empty`() {
        assertEquals(emptyMap<String, Int>(), pendingQuestionCounts(emptyList()))
    }

    @Test
    fun `jump cursor starts at the first card then wraps`() {
        assertEquals(0, nextPendingQuestionIndex(-1, 3))
        assertEquals(1, nextPendingQuestionIndex(0, 3))
        assertEquals(2, nextPendingQuestionIndex(1, 3))
        assertEquals(0, nextPendingQuestionIndex(2, 3))
    }

    @Test
    fun `jump cursor survives a shrinking list`() {
        // 答掉一题后 size 从 3 变 2，游标还停在 2 —— 下一次必须落在合法下标上，
        // 不能越界（(2+1)%2 = 1，仍然在 0..1 里）。
        assertEquals(1, nextPendingQuestionIndex(2, 2))
        assertEquals(0, nextPendingQuestionIndex(0, 1))
    }

    @Test
    fun `jump cursor on an empty list is always zero`() {
        assertEquals(0, nextPendingQuestionIndex(-1, 0))
        assertEquals(0, nextPendingQuestionIndex(7, 0))
    }

    @Test
    fun `item index counts back from the bottom sentinel`() {
        // 尾部结构：… flatItems … [resume] → 卡片 ×2 → 哨兵。totalItems=10 → 哨兵 9，
        // 卡片占 7、8，第 0 张 = 7，第 1 张 = 8。
        assertEquals(7, pendingQuestionItemIndex(totalItems = 10, pendingCount = 2, questionIndex = 0))
        assertEquals(8, pendingQuestionItemIndex(totalItems = 10, pendingCount = 2, questionIndex = 1))
    }

    @Test
    fun `item index refuses to guess before the list is measured`() {
        assertNull(pendingQuestionItemIndex(totalItems = 0, pendingCount = 2, questionIndex = 0))
        assertNull(pendingQuestionItemIndex(totalItems = 3, pendingCount = 0, questionIndex = 0))
        assertNull(pendingQuestionItemIndex(totalItems = 10, pendingCount = 2, questionIndex = 2))
        assertNull(pendingQuestionItemIndex(totalItems = 10, pendingCount = 2, questionIndex = -1))
        // 只量出卡片 + 哨兵两项时，卡片下标是 0，仍然合法。
        assertEquals(0, pendingQuestionItemIndex(totalItems = 2, pendingCount = 1, questionIndex = 0))
        // 卡片数比列表项还多 = 数据不一致，宁可退到底部也不越界。
        assertNull(pendingQuestionItemIndex(totalItems = 2, pendingCount = 3, questionIndex = 0))
    }

    @Test
    fun `group badge sums its members`() {
        val counts = mapOf("s1" to 2, "s2" to 0, "s3" to 1)
        assertEquals(3, groupPendingQuestionCount(listOf("s1", "s2", "s3"), counts))
        assertEquals(0, groupPendingQuestionCount(emptyList(), counts))
        assertEquals(0, groupPendingQuestionCount(listOf("s9"), counts))
    }

    @Test
    fun `other chats exclude the current session`() {
        val counts = mapOf("current" to 4, "a" to 1, "b" to 2)
        assertEquals(2, otherSessionPendingCount(counts, "current"))
        assertEquals(3, otherSessionPendingTotal(counts, "current"))
        // 只有当前会话有问题 → 不挂横幅。
        assertEquals(0, otherSessionPendingCount(mapOf("current" to 1), "current"))
        assertEquals(0, otherSessionPendingTotal(mapOf("current" to 1), "current"))
    }

    @Test
    fun `other chats count is zero when nothing is pending`() {
        assertEquals(0, otherSessionPendingCount(emptyMap(), "current"))
        assertEquals(0, otherSessionPendingTotal(emptyMap(), "current"))
    }
}

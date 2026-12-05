package com.openminis.app.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-fold-consecutive-tools] 折叠规则的契约测试。
 *
 * 用例表逐条对齐上游 OpenMinis 的 `ToolFoldPlannerTests.swift`：块序列用
 * 字母表示（T 成功工具 / F 失败 / C 取消 / R 未结束 / K thinking /
 * t 非空正文 / e 空文本 / B 屏障 / o 单行备注），断言折叠区间与计数。
 *
 * 规则改错会直接影响聊天列表的形状，所以这里不做"差不多"的断言。
 * 
 * 新规则：MINIMUM_TOOL_COUNT=3，只显示最新前 3 条工具调用，其他折叠。
 */
class ToolFoldPlannerTest {

    private fun parse(s: String): List<ToolFoldPlanner.Input> = s.map { c ->
        when (c) {
            'T' -> ToolFoldPlanner.Input.Tool(ToolFoldPlanner.Outcome.SUCCEEDED)
            'F' -> ToolFoldPlanner.Input.Tool(ToolFoldPlanner.Outcome.FAILED)
            'C' -> ToolFoldPlanner.Input.Tool(ToolFoldPlanner.Outcome.CANCELLED)
            'R' -> ToolFoldPlanner.Input.Tool(ToolFoldPlanner.Outcome.UNFINISHED)
            'K' -> ToolFoldPlanner.Input.Thinking
            'e' -> ToolFoldPlanner.Input.Text(isEmpty = true)
            'B' -> ToolFoldPlanner.Input.Barrier
            else -> ToolFoldPlanner.Input.Text(isEmpty = false)
        }
    }

    private fun show(s: String): String {
        val chars = s.toList()
        val inputs = ToolFoldPlanner.markingNotes(parse(s)) { chars[it] == 'o' }
        val groups = ToolFoldPlanner.plan(inputs, enabled = true)
        if (groups.isEmpty()) return "none"
        return groups.joinToString(",") {
            "${it.range.first}-${it.range.last}:${it.toolCount}/${it.failedCount}/${it.cancelledCount}"
        }
    }

    @Test
    fun `threshold and the reply requirement`() {
        // 新阈值：≥3 个工具才折叠
        assertEquals("0-2:3/0/0", show("TTTt"))      // 3 个工具：整段折叠
        assertEquals("none", show("TTt"))             // 2 个工具：不够阈值
        assertEquals("none", show("Tt"))              // 1 个工具：不够阈值
        assertEquals(3, ToolFoldPlanner.MINIMUM_TOOL_COUNT)
        
        // text before the run is not part of it
        // t + 4个工具 + t -> 第 1 个工具折叠，后 3 个可见
        assertEquals("1-1:1/0/0", show("tTTTTt"))
        // a run that ends on tools, or on empty text, never folds
        assertEquals("none", show("tTTTT"))
        assertEquals("none", show("TTTe"))
    }

    @Test
    fun `thinking and empty text fold along without counting`() {
        // K T K T T t : thinking 不计数，3 个工具 -> 整段折叠
        assertEquals("0-4:3/0/0", show("KTKTTt"))
        // T K T K T T t : 4 个工具 -> 第 1 个折叠，后 3 个可见
        assertEquals("0-1:1/0/0", show("TKTKTTt"))
        // T K K T t : 只有 2 个工具 -> 不够阈值
        assertEquals("0-3:3/0/0", show("TKTTt"))
        // one tool + thinking is still below the threshold
        assertEquals("none", show("TKKt"))
        assertEquals("none", show("KKKt"))
        // T T e T t : 空文本不打断，3 个工具 -> 整段折叠
        assertEquals("0-3:3/0/0", show("TTeTt"))
    }

    @Test
    fun `an unfinished tool or a barrier ends the run`() {
        assertEquals("none", show("TTTRt"))
        // R T T T t : 未结束工具切断前一个 run，新 run 有 3 个 -> 折叠
        assertEquals("1-3:3/0/0", show("RTTTt"))
    }

    @Test
    fun `failures and cancellations are counted`() {
        // T F C T t : 4 个工具，第 1 个折叠，后 3 个可见（F,C,T），失败/取消计数在折叠段
        // 第 1 个是 T (成功)，折叠段 0-0:1/0/0
        assertEquals("0-0:1/0/0", show("TFCTt"))
    }

    @Test
    fun `two runs separated by a reply fold separately`() {
        // T T T t T T T T t : 两个 run，第一个 3 个、第二个 4 个
        // 第一个 run: 3个 -> 整段折叠 0-2
        // 第二个 run: 4个 -> 第 4 个工具（索引 4）折叠，后 3 个可见，范围 4-4
        assertEquals("0-2:3/0/0,4-4:1/0/0", show("TTTtTTTTt"))
    }

    @Test
    fun `lead thinking before the first tool folds with the run`() {
        // K T T t : 2 个工具 -> 不够阈值
        assertEquals("none", show("KTTt"))
        // K K e T T t : 2 个工具 -> 不够阈值
        assertEquals("none", show("KKeTTt"))
        assertEquals("none", show("KTt"))
    }

    @Test
    fun `disabled means nothing folds`() {
        val inputs = parse("TTTt")
        assertTrue(ToolFoldPlanner.plan(inputs, enabled = false).isEmpty())
    }

    @Test
    fun `single line detection ignores surrounding whitespace`() {
        assertTrue(ToolFoldPlanner.isSingleLine("  Now checking the logs.  \n"))
        assertFalse(ToolFoldPlanner.isSingleLine("line one\nline two"))
        assertTrue(ToolFoldPlanner.isSingleLine("\n\nOne line after blank lines\n\n"))
        assertTrue(ToolFoldPlanner.isSingleLine(""))
    }

    @Test
    fun `reply length gate`() {
        assertEquals(0, ToolFoldPlanner.nonEmptyLineCount(""))
        assertEquals(1, ToolFoldPlanner.nonEmptyLineCount("Checking the logs now."))
        assertEquals(2, ToolFoldPlanner.nonEmptyLineCount("First line\nSecond line"))
        assertFalse(ToolFoldPlanner.isFoldSeparator("Now let me check the logs."))
        assertTrue(ToolFoldPlanner.isFoldSeparator("Found it.\nThe config is wrong."))
    }
    
    @Test
    fun `keep last N tools visible - more than threshold`() {
        // 6 个工具：前 3 个折叠，后 3 个可见
        assertEquals("0-2:3/0/0", show("TTTTTTt"))
        // 8 个工具：前 5 个折叠，后 3 个可见
        assertEquals("0-4:5/0/0", show("TTTTTTTTt"))
    }
}
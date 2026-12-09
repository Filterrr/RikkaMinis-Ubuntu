package com.openminis.app.artifacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [P4-edit-canvas-fix] 局部改写只动选中那一段。
 *
 * 模型返回的文本可能顺手带上上下文（"这是改写后的：…"），所以应用侧必须
 * **只替换选区**，不能整文件重写。这条如果错了，用户改一个词会丢掉整篇。
 */
class SelectiveEditDiffTest {

    @Test
    fun `only the selected range is replaced`() {
        val text = "第一段。\n第二段需要改。\n第三段。"
        val start = text.indexOf("第二段")
        val end = start + "第二段需要改。".length
        val out = EditDraftPolicy.applySelection(text, start, end, "第二段改好了。")
        assertEquals("第一段。\n第二段改好了。\n第三段。", out)
    }

    @Test
    fun `text outside the selection is byte identical`() {
        val text = "AAA\nBBB\nCCC"
        val out = EditDraftPolicy.applySelection(text, 4, 7, "X")!!
        assertEquals("AAA\nX\nCCC", out)
        // 前后缀必须原样保留。
        assertEquals("AAA\n", out.substring(0, 4))
        assertEquals("\nCCC", out.substring(5))
    }

    @Test
    fun `out of range selection is refused instead of clamped`() {
        // 拒绝而不是"尽力而为"：越界说明调用方算错了位置，
        // 悄悄夹到边界会改到用户没选的地方。
        assertNull(EditDraftPolicy.applySelection("abc", -1, 2, "x"))
        assertNull(EditDraftPolicy.applySelection("abc", 1, 99, "x"))
        assertNull(EditDraftPolicy.applySelection("abc", 2, 1, "x"))
    }

    @Test
    fun `empty selection is refused`() {
        assertNull(EditDraftPolicy.selectionRange("abc", 1, 1))
        assertNotNull(EditDraftPolicy.selectionRange("abc", 1, 2))
    }

    @Test
    fun `replacement may be longer or shorter than the selection`() {
        // 区间是 [start, end)：1..4 覆盖 "bcd"。
        val text = "abcdef"
        assertEquals("aXYef", EditDraftPolicy.applySelection(text, 1, 4, "XY"))
        assertEquals("aXYZWef", EditDraftPolicy.applySelection(text, 1, 4, "XYZW"))
        assertEquals("aef", EditDraftPolicy.applySelection(text, 1, 4, ""))
    }
}

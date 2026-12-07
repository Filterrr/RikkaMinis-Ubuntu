package com.openminis.app.ui

import androidx.compose.ui.graphics.Color
import com.openminis.app.ProductionSources
import com.openminis.app.ui.theme.DarkChatPalette
import com.openminis.app.ui.theme.LightChatPalette
import com.openminis.app.ui.theme.PorcelainDarkPalette
import com.openminis.app.ui.theme.PorcelainLightPalette
import com.openminis.app.ui.theme.resolveTerminalOutputTextColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 真算生产 resolver 的色值；接线守卫不是 Compose 渲染测试，别混着吹。 */
class TerminalOutputColorsTest {
    private fun contrast(foreground: Color, background: Color): Double {
        require(foreground.alpha == 1f && background.alpha == 1f)
        fun linear(channel: Float): Double {
            val value = channel.toDouble()
            return if (value <= 0.04045) value / 12.92
            else Math.pow((value + 0.055) / 1.055, 2.4)
        }
        fun luminance(color: Color): Double =
            0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
        val fg = luminance(foreground)
        val bg = luminance(background)
        return (maxOf(fg, bg) + 0.05) / (minOf(fg, bg) + 0.05)
    }

    // 保留字符串和嵌套注释边界，别把 "image/*" 或 URL 当注释吞掉。
    private fun source(path: String): String {
        val text = ProductionSources.read(path)
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith("//", i) -> {
                    while (i < text.length && text[i] != '\n') i++
                    out.append(' ')
                }
                text.startsWith("/*", i) -> {
                    var depth = 1
                    i += 2
                    while (i < text.length && depth > 0) {
                        when {
                            text.startsWith("/*", i) -> { depth++; i += 2 }
                            text.startsWith("*/", i) -> { depth--; i += 2 }
                            else -> i++
                        }
                    }
                    out.append(' ')
                }
                text.startsWith("\"\"\"", i) -> {
                    val end = text.indexOf("\"\"\"", i + 3).let { if (it < 0) text.length else it + 3 }
                    out.append(text, i, end)
                    i = end
                }
                text[i] == '"' || text[i] == '\'' -> {
                    val quote = text[i]
                    out.append(text[i++])
                    while (i < text.length) {
                        val ch = text[i++]
                        out.append(ch)
                        if (ch == '\\' && i < text.length) out.append(text[i++])
                        else if (ch == quote) break
                    }
                }
                else -> out.append(text[i++])
            }
        }
        return out.toString().replace(Regex("\\s+"), " ")
    }

    @Test fun `contrast calculation matches independent numeric references`() {
        assertEquals(21.0, contrast(Color.White, Color.Black), 0.00001)
        assertEquals(4.47809, contrast(Color(0xFF777777), Color.White), 0.0001)
    }

    @Test fun `all four resolved themes meet AA on terminal and HUD`() {
        val cases = listOf(
            Triple("default light", false, LightChatPalette),
            Triple("default dark", false, DarkChatPalette),
            Triple("porcelain light", true, PorcelainLightPalette),
            Triple("porcelain dark", true, PorcelainDarkPalette),
        )
        for ((name, porcelain, palette) in cases) {
            val output = resolveTerminalOutputTextColor(porcelain, palette.success)
            for (background in listOf(Color.Black, Color(0xFF1F1F1F))) {
                val ratio = contrast(output, background)
                assertTrue("$name contrast=$ratio must be >= 4.5", ratio >= 4.5)
            }
        }
    }

    @Test fun `default output exactly preserves original palette success`() {
        assertEquals(LightChatPalette.success, resolveTerminalOutputTextColor(false, LightChatPalette.success))
        assertEquals(DarkChatPalette.success, resolveTerminalOutputTextColor(false, DarkChatPalette.success))
        val supplied = Color(0x804A8B70)
        assertEquals(supplied, resolveTerminalOutputTextColor(false, supplied))
        assertEquals(Color(0xFF34C759), LightChatPalette.success)
        assertEquals(Color(0xFF30D158), DarkChatPalette.success)
    }

    @Test fun `explicit porcelain identity selects bright output independently of success`() {
        for (success in listOf(PorcelainLightPalette.success, PorcelainDarkPalette.success,
            LightChatPalette.success, Color.Black)) {
            val output = resolveTerminalOutputTextColor(true, success)
            assertEquals(Color(0xFF5FC79F), output)
            assertEquals(10.1565894, contrast(output, Color.Black), 0.0001)
            assertEquals(7.9719445, contrast(output, Color(0xFF1F1F1F)), 0.0001)
        }
    }

    @Test fun `old porcelain light success fails both real fixed backgrounds`() {
        val old = PorcelainLightPalette.success
        assertEquals(Color(0xFF2E7A5E), old)
        assertEquals(4.0616123, contrast(old, Color.Black), 0.0001)
        assertEquals(3.1879745, contrast(old, Color(0xFF1F1F1F)), 0.0001)
        assertTrue(contrast(old, Color.Black) < 4.5)
        assertTrue(contrast(old, Color(0xFF1F1F1F)) < 4.5)
    }

    @Test fun `composable accessor passes explicit identity and original success`() {
        val colors = source("ui/theme/ChatColors.kt")
        assertTrue(colors.contains("val TerminalOutputTextColor: Color"))
        assertTrue(colors.contains("@Composable @ReadOnlyComposable get() = resolveTerminalOutputTextColor("))
        assertTrue(colors.contains("porcelain = LocalPorcelainStyle.current,"))
        assertTrue(colors.contains("success = ChatColors.success,"))
        assertFalse(colors.contains("background =="))
    }

    @Test fun `shell output CPU and MEM each use the theme aware accessor`() {
        val detail = source("ui/chat/ChatToolDetailUI.kt")
        assertTrue(detail.contains(".background(Color.Black)"))
        assertTrue(detail.contains(".background(Color(0xFF1F1F1F))"))
        val output = detail.substringAfter("text = linkified,").substringBefore("lineHeight = 18.sp,")
        assertTrue(output.contains("fontSize = 13.sp,"))
        assertTrue(output.contains("color = TerminalOutputTextColor,"))
        val cpu = detail.substringAfter("text = sheetMonitor.formattedCpu(),").substringBefore("Text(")
        assertTrue(cpu.contains("fontSize = 11.sp,"))
        assertTrue(cpu.contains("color = TerminalOutputTextColor,"))
        val mem = detail.substringAfter("text = sheetMonitor.formattedMem(compact = true),").substringBefore(")")
        assertTrue(mem.contains("fontSize = 11.sp,"))
        assertTrue(mem.contains("color = TerminalOutputTextColor,"))
    }

    @Test fun `subagent keeps ANSI override and nonterminal fallbacks unchanged`() {
        val detail = source("ui/subagent/SubagentDetailScreen.kt").substringAfter("private fun SubagentColoredOutput(")
        assertTrue(detail.contains("baseOverride: Color? = null,"))
        assertTrue(detail.contains("terminalCard: Boolean = true,"))
        assertTrue(detail.contains("val cardBg = if (terminalCard) Color.Black else ChatColors.codeBlockBg"))
        assertTrue(detail.contains("val baseColor = baseOverride ?: if (terminalCard) " +
            "TerminalOutputTextColor else ChatColors.secondaryText"))
        assertTrue(detail.contains("val spans = remember(rawOutput) { SubagentAnsiText.parse(rawOutput) }"))
        assertTrue(detail.contains("if (expanded) spans else SubagentAnsiText.tailLines(spans, previewLines)"))
        assertTrue(detail.contains("color = span.color?.let { Color(it) } ?: baseColor,"))
    }
}

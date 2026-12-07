import androidx.compose.ui.graphics.Color
import com.openminis.app.ui.theme.ChatPalette
import com.openminis.app.ui.theme.DarkChatPalette
import com.openminis.app.ui.theme.LightChatPalette
import com.openminis.app.ui.theme.PorcelainColors
import com.openminis.app.ui.theme.PorcelainDarkPalette
import com.openminis.app.ui.theme.PorcelainLightPalette
import com.openminis.app.ui.theme.PorcelainStyle
import com.openminis.app.ui.theme.porcelainColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 瓷羽色板的硬约束。
 *
 * ChatPalette 的字段都是必填构造参数，漏填由编译器拦截。
 * 这里验证实际颜色对比度及完整默认色板快照，避免恒真的字段名清单测试。
 *
 * 依赖只有 JUnit 4 + android.jar：
 *   - 不用 kotlin-reflect（工程 test 依赖里没有，run 47652828151 挂这）
 *   - 不用 kotlin-test（同上）
 *   - 亮度直接用 Compose 的 [Color.red] / [Color.green] / [Color.blue]，
 *     不碰 `value` 的 Long/ULong 表示（run 47698842748 挂这）
 */
class PorcelainPaletteTest {

    /** 亮度代理：三通道 0..1 求和，取值范围 0..3。粗粒度比较够用。 */
    private val Color.luma: Float get() = red + green + blue

    /** WCAG 2.x：先在 sRGB 通道做 source-over 合成，再线性化求相对亮度。 */
    private fun contrast(foreground: Color, background: Color, canvas: Color = Color.White): Double {
        require(canvas.alpha == 1f) { "Contrast canvas must be opaque" }
        val bgAlpha = background.alpha.toDouble()
        val fgAlpha = foreground.alpha.toDouble()
        fun channel(fg: Float, bg: Float, base: Float): Pair<Double, Double> {
            val renderedBg = bg * bgAlpha + base * (1.0 - bgAlpha)
            return (fg * fgAlpha + renderedBg * (1.0 - fgAlpha)) to renderedBg
        }
        fun linear(value: Double): Double = if (value <= 0.04045) value / 12.92
            else Math.pow((value + 0.055) / 1.055, 2.4)
        val channels = listOf(
            channel(foreground.red, background.red, canvas.red),
            channel(foreground.green, background.green, canvas.green),
            channel(foreground.blue, background.blue, canvas.blue),
        )
        val weights = listOf(0.2126, 0.7152, 0.0722)
        val fgLuminance = channels.indices.sumOf { weights[it] * linear(channels[it].first) }
        val bgLuminance = channels.indices.sumOf { weights[it] * linear(channels[it].second) }
        return (maxOf(fgLuminance, bgLuminance) + 0.05) /
            (minOf(fgLuminance, bgLuminance) + 0.05)
    }

    private fun assertReadable(label: String, foreground: Color, background: Color, canvas: Color) {
        val ratio = contrast(foreground, background, canvas)
        assertTrue("$label contrast $ratio must be >= 4.5:1", ratio >= 4.5)
    }

    @Test
    fun `WCAG calculation uses linear sRGB and source over alpha`() {
        assertEquals(21.0, contrast(Color.Black, Color.White), 0.00001)
        assertEquals(1.0, contrast(Color.White, Color.White), 0.00001)
        // #777 on white is 4.478, not the result of a raw RGB channel average.
        assertEquals(4.47809, contrast(Color(0xFF777777), Color.White), 0.0001)
        // 0x80 alpha is 128/255, so black on white renders #7F7F7F (not #808080).
        assertEquals(contrast(Color(0xFF7F7F7F), Color.White),
            contrast(Color(0x80000000), Color.White), 0.00001)
        assertEquals(contrast(Color.Black, Color(0xFF808080)),
            contrast(Color.Black, Color(0x80FFFFFF), Color.Black), 0.00001)
        // Nested alpha: resulting foreground channel is (128/255)*(127/255),
        // not a rounded 8-bit #40; independently calculated WCAG reference below.
        assertEquals(1.0, contrast(Color.Transparent, Color(0x80FFFFFF), Color.Black), 0.00001)
        assertEquals(2.63555605,
            contrast(Color(0x80000000), Color(0x80FFFFFF), Color.Black), 0.00001)
        assertTrue(contrast(Color(0x80000000), Color.White) < contrast(Color.Black, Color.White))
    }

    @Test
    fun `active chat text meets AA across common day and night surfaces`() {
        listOf(PorcelainLightPalette, PorcelainDarkPalette).forEach { p ->
            val backgrounds = listOf(
                "background" to p.background, "secondaryBg" to p.secondaryBg,
                "inputBg" to p.inputBg, "toolBg" to p.toolBg,
                "userBubble" to p.userBubble, "toolCapsuleBg" to p.toolCapsuleBg,
                "sheetHeaderBg" to p.sheetHeaderBg, "inlineCodeBg" to p.inlineCodeBg,
            )
            val text = listOf(
                "primaryText" to p.primaryText, "secondaryText" to p.secondaryText,
                "tertiaryText" to p.tertiaryText, "link" to p.link,
                "inlineCodeText" to p.inlineCodeText, "thinking" to p.thinking,
            )
            backgrounds.forEach { (bgName, bg) ->
                text.forEach { (textName, fg) ->
                    assertReadable("dark=${p.isDark} $textName on $bgName", fg, bg, p.background)
                }
            }
            assertReadable("code block dark=${p.isDark}", p.codeBlockText, p.codeBlockBg, p.background)
            // Disabled controls intentionally retain the muted decorative tokens, not body colors.
            assertNotEquals(p.tertiaryText, p.disabledText)
            assertEquals(if (p.isDark) PorcelainColors.moonMist else PorcelainColors.mistFaint, p.disabledText)
        }
    }

    @Test
    fun `actual thinking card and drawer preview text meet AA after compositing`() {
        listOf(PorcelainLightPalette, PorcelainDarkPalette).forEach { p ->
            val tint = p.thinking.copy(alpha = 0.06f)
            assertReadable("thinking count dark=${p.isDark}", p.thinking, p.background, p.background)
            assertReadable("thinking body dark=${p.isDark}", p.primaryText, tint, p.background)
            assertReadable("thinking hint dark=${p.isDark}", p.primaryText, tint, p.background)
            for (bg in listOf(p.background, p.secondaryBg)) {
                assertReadable("drawer preview dark=${p.isDark}", p.secondaryText, bg, p.background)
            }
        }
    }

    @Test
    fun `old component alpha regressions are demonstrably unreadable`() {
        listOf(PorcelainLightPalette, PorcelainDarkPalette).forEach { p ->
            val tint = p.thinking.copy(alpha = 0.06f)
            val scheme = porcelainColorScheme(p.isDark)
            assertTrue(contrast(p.thinking.copy(alpha = 0.6f), p.background, p.background) < 4.5)
            assertTrue(contrast(scheme.onSurface.copy(alpha = 0.45f), tint, p.background) < 4.5)
            assertTrue(contrast(scheme.onSurface.copy(alpha = 0.35f), tint, p.background) < 4.5)
            assertTrue(contrast(scheme.onSurfaceVariant.copy(alpha = 0.85f), p.secondaryBg, p.background) < 4.5)
        }
    }

    @Test
    fun `Material text and container pairs meet AA in both modes`() {
        listOf(false, true).forEach { dark ->
            val scheme = porcelainColorScheme(dark)
            val pairs = listOf(
                Triple("primary", scheme.onPrimary, scheme.primary),
                Triple("primaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer),
                Triple("secondary", scheme.onSecondary, scheme.secondary),
                Triple("secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer),
                Triple("tertiary", scheme.onTertiary, scheme.tertiary),
                Triple("tertiaryContainer", scheme.onTertiaryContainer, scheme.tertiaryContainer),
                Triple("background", scheme.onBackground, scheme.background),
                Triple("surface", scheme.onSurface, scheme.surface),
                Triple("surfaceVariant", scheme.onSurfaceVariant, scheme.surfaceVariant),
                Triple("error", scheme.onError, scheme.error),
                Triple("primary on surface", scheme.primary, scheme.surface),
                Triple("tertiary on surface", scheme.tertiary, scheme.surface),
            )
            pairs.forEach { (name, fg, bg) -> assertReadable("M3 dark=$dark $name", fg, bg, scheme.background) }
        }
    }

    @Test
    fun `light palette marks itself light and dark marks itself dark`() {
        assertTrue(!PorcelainLightPalette.isDark)
        assertTrue(PorcelainDarkPalette.isDark)
    }

    /**
     * T153 的教训：低亮度屏上相邻层级会被压成一坨黑，用户分不出工具卡和背景。
     */
    @Test
    fun `night card sits above the night background`() {
        assertNotEquals(PorcelainDarkPalette.secondaryBg, PorcelainDarkPalette.background)
        assertTrue(
            "夜间卡面应比背景亮一档",
            PorcelainDarkPalette.secondaryBg.luma > PorcelainDarkPalette.background.luma,
        )
    }

    /** 纯黑压暖白会像一层塑料膜。 */
    @Test
    fun `day primary text is ink not black`() {
        assertEquals(PorcelainColors.ink, PorcelainLightPalette.primaryText)
        assertNotEquals(Color(0xFF000000), PorcelainLightPalette.primaryText)
    }

    /**
     * 发送键填充必须跟「菜单高亮文字」的 sendButton 分开。历史上这两个槽位
     * 是同一个 token，为了按钮好看去改底色时把文字对比度打穿了
     * （ChatColors.kt 的 ui-polish-C 注释记了这次事故）。
     */
    @Test
    fun `send fill is distinct from send text token`() {
        assertNotEquals(PorcelainLightPalette.sendButtonFill, PorcelainLightPalette.sendButton)
        assertNotEquals(PorcelainDarkPalette.sendButtonFill, PorcelainDarkPalette.sendButton)
    }

    /** 日间底色必须真的是浅色。 */
    @Test
    fun `light palette background stays warm instead of near black`() {
        listOf(
            "background" to PorcelainLightPalette.background,
            "secondaryBg" to PorcelainLightPalette.secondaryBg,
            "inputBg" to PorcelainLightPalette.inputBg,
        ).forEach { (name, c) ->
            assertTrue("$name 太暗了，日间应是骨瓷白系", c.luma > 2.35f)
        }
    }

    /** 材质枚举只接受已知值：脏值会让设置页冒出幽灵选项。 */
    @Test
    fun `surface style rejects unknown values`() {
        assertTrue(PorcelainStyle.isValid(PorcelainStyle.DEFAULT))
        assertTrue(PorcelainStyle.isValid(PorcelainStyle.PORCELAIN))
        assertTrue(!PorcelainStyle.isValid("bone"))
        assertTrue(!PorcelainStyle.isValid(""))
        assertTrue(!PorcelainStyle.isValid(null))
    }

    @Test
    fun `missing and invalid surface style falls back to porcelain`() {
        assertEquals(PorcelainStyle.PORCELAIN, PorcelainStyle.FALLBACK)
        for (stored in listOf<String?>(null, "", " ", "bone", "PORCELAIN", "future-style")) {
            assertEquals("stored=$stored", PorcelainStyle.PORCELAIN, PorcelainStyle.resolve(stored))
        }
    }

    @Test
    fun `explicit saved styles retain their stable storage identities`() {
        assertEquals("default", PorcelainStyle.DEFAULT)
        assertEquals("porcelain", PorcelainStyle.PORCELAIN)
        assertEquals("default", PorcelainStyle.resolve("default"))
        assertEquals("porcelain", PorcelainStyle.resolve("porcelain"))
    }

    @Test
    fun `surface resolution is valid and idempotent`() {
        for (stored in listOf<String?>(null, "", "default", "porcelain", "unknown")) {
            val resolved = PorcelainStyle.resolve(stored)
            assertTrue(PorcelainStyle.isValid(resolved))
            assertEquals(resolved, PorcelainStyle.resolve(resolved))
        }
    }

    /** M3 映射两个入口都要产出色板，主色必须是瓷羽强调色。 */
    @Test
    fun `color scheme mapping uses porcelain accents`() {
        val light = porcelainColorScheme(dark = false)
        val dark = porcelainColorScheme(dark = true)
        assertEquals(PorcelainColors.tealText, light.primary)
        assertEquals(PorcelainColors.tide, dark.primary)
        assertEquals(PorcelainColors.bone, light.background)
        assertEquals(PorcelainColors.night, dark.background)
    }

    /** befbb7dc 的全部默认字段快照。data class equals 比较所有值（包括 alpha）。 */
    @Test
    fun `default themes are untouched by porcelain`() {
        val expectedLight = ChatPalette(
            isDark = false,
            background = Color(0xFFFFFFFF),
            secondaryBg = Color(0xFFF2F2F7),
            inputBg = Color(0xFFFFFFFF),
            inputIconBg = Color(0xFFF2F2F7),
            inputIconBorder = Color.Transparent,
            inputBorder = Color(0x4D3C3C43),
            primaryText = Color(0xFF000000),
            secondaryText = Color(0x993C3C43),
            tertiaryText = Color(0x4D3C3C43),
            disabledText = Color(0x2E3C3C43),
            userBubble = Color(0x1E787880),
            toolBg = Color(0xFFF2F2F7),
            toolBorder = Color(0x14000000),
            toolCapsuleBg = Color(0xFFF2F2F7),
            separator = Color(0x4D3C3C43),
            sendButton = Color(0xFF000000),
            sendButtonDisabled = Color(0x2E3C3C43),
            sendButtonFill = Color(0xFF2E8B8B),
            codeBlockBg = Color(0xFF000000),
            codeBlockText = Color(0xFF34C759),
            inlineCodeBg = Color(0xFFF2F2F7),
            inlineCodeText = Color(0xFFFF9500),
            link = Color(0xFF007AFF),
            blockquoteBar = Color(0x80FF9500),
            thinking = Color(0xFF007AFF),
            warningBg = Color(0x14FF9500),
            warningText = Color(0x73000000),
            tableBorder = Color(0x1F000000),
            inputShadow = Color.Transparent,
            toastBg = Color(0x2E007AFF),
            thumbnailBorder = Color(0x33808080),
            sheetHeaderBg = Color(0xFFFFFFFF),
            sheetHeaderBorder = Color(0x1A000000),
            fabAccent = Color(0xFFB7AF96),
            success = Color(0xFF34C759),
            error = Color(0xFFFF3B30),
            terminalThumbBg = Color(0xFF1A1A1E),
        )
        val expectedDark = ChatPalette(
            isDark = true,
            background = Color(0xFF000000),
            secondaryBg = Color(0xFF26262A),
            inputBg = Color(0xFF2C2C30),
            inputIconBg = Color(0xFF1C1C1E),
            inputIconBorder = Color(0xFF595959),
            inputBorder = Color(0x40545458),
            primaryText = Color(0xFFFFFFFF),
            secondaryText = Color(0x99EBEBF5),
            tertiaryText = Color(0x4DEBEBF5),
            disabledText = Color(0x2EEBEBF5),
            userBubble = Color(0xFF2F3A5C),
            toolBg = Color(0xFF3A3A3F),
            toolBorder = Color(0x40545458),
            toolCapsuleBg = Color(0xFF28282C),
            separator = Color(0x99545458),
            sendButton = Color(0xFFFFFFFF),
            sendButtonDisabled = Color(0x2EEBEBF5),
            sendButtonFill = Color(0xFF4DD9D9),
            codeBlockBg = Color(0xFF262626),
            codeBlockText = Color(0xFF8CF38C),
            inlineCodeBg = Color(0xFF34343A),
            inlineCodeText = Color(0xFFFF9F0A),
            link = Color(0xFF0A84FF),
            blockquoteBar = Color(0x80FF9F0A),
            thinking = Color(0xFF0A84FF),
            warningBg = Color(0x14FF9F0A),
            warningText = Color(0x73FFFFFF),
            tableBorder = Color(0xFF38383A),
            inputShadow = Color(0x80000000),
            toastBg = Color(0x2E0A84FF),
            thumbnailBorder = Color(0x20545458),
            sheetHeaderBg = Color(0xFF2C2C2E),
            sheetHeaderBorder = Color(0x33FFFFFF),
            fabAccent = Color(0xFF504C42),
            success = Color(0xFF30D158),
            error = Color(0xFFFF453A),
            terminalThumbBg = Color(0xFF1A1A1E),
        )
        assertEquals("Complete default light palette", expectedLight, LightChatPalette)
        assertEquals("Complete default dark palette", expectedDark, DarkChatPalette)
    }
}
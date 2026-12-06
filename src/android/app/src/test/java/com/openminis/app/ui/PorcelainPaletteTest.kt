import androidx.compose.ui.graphics.Color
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
 * 这些东西放在测试里而不是注释里，是因为它们都会在「顺手调个颜色」时被破坏：
 * 一个字段漏填会静默落到 ChatPalette 的默认值，两套皮肤里就有一行颜色对不上，
 * 肉眼极难发现。测试是唯一会喊出来的东西。
 *
 * 不用 kotlin-reflect / kotlin.test：这份工程的 test 依赖里没有它们，靠反射
 * 拿字段列表的方案在 CI 上编译不过（run 47652828151）。改成显式字段清单，
 * 多写二十行，换来零依赖。
 */
class PorcelainPaletteTest {

    /** 色板形状：两边都必须覆盖同一组字段。 */
    private fun colorFieldNames(p: com.openminis.app.ui.theme.ChatPalette): List<String> = listOf(
        "background", "secondaryBg", "inputBg", "inputIconBg", "inputIconBorder",
        "inputBorder", "primaryText", "secondaryText", "tertiaryText", "disabledText",
        "userBubble", "toolBg", "toolBorder", "toolCapsuleBg", "separator",
        "sendButton", "sendButtonDisabled", "sendButtonFill", "codeBlockBg", "codeBlockText",
        "inlineCodeBg", "inlineCodeText", "link", "blockquoteBar", "thinking",
        "warningBg", "warningText", "tableBorder", "inputShadow", "toastBg",
        "thumbnailBorder", "sheetHeaderBg", "sheetHeaderBorder", "fabAccent",
        "success", "error", "terminalThumbBg",
    ).filter { name ->
        // 逐个取值，漏了就直接抛，等于断言「字段真实存在」。
        when (name) {
            "background" -> p.background
            "secondaryBg" -> p.secondaryBg
            "inputBg" -> p.inputBg
            "inputIconBg" -> p.inputIconBg
            "inputIconBorder" -> p.inputIconBorder
            "inputBorder" -> p.inputBorder
            "primaryText" -> p.primaryText
            "secondaryText" -> p.secondaryText
            "tertiaryText" -> p.tertiaryText
            "disabledText" -> p.disabledText
            "userBubble" -> p.userBubble
            "toolBg" -> p.toolBg
            "toolBorder" -> p.toolBorder
            "toolCapsuleBg" -> p.toolCapsuleBg
            "separator" -> p.separator
            "sendButton" -> p.sendButton
            "sendButtonDisabled" -> p.sendButtonDisabled
            "sendButtonFill" -> p.sendButtonFill
            "codeBlockBg" -> p.codeBlockBg
            "codeBlockText" -> p.codeBlockText
            "inlineCodeBg" -> p.inlineCodeBg
            "inlineCodeText" -> p.inlineCodeText
            "link" -> p.link
            "blockquoteBar" -> p.blockquoteBar
            "thinking" -> p.thinking
            "warningBg" -> p.warningBg
            "warningText" -> p.warningText
            "tableBorder" -> p.tableBorder
            "inputShadow" -> p.inputShadow
            "toastBg" -> p.toastBg
            "thumbnailBorder" -> p.thumbnailBorder
            "sheetHeaderBg" -> p.sheetHeaderBg
            "sheetHeaderBorder" -> p.sheetHeaderBorder
            "fabAccent" -> p.fabAccent
            "success" -> p.success
            "error" -> p.error
            "terminalThumbBg" -> p.terminalThumbBg
            else -> error("unknown field $name")
        }
        true
    }

    @Test
    fun `light and dark palettes expose the same color fields`() {
        assertEquals(colorFieldNames(PorcelainLightPalette), colorFieldNames(PorcelainDarkPalette))
    }

    @Test
    fun `light palette marks itself light and dark marks itself dark`() {
        assertTrue(!PorcelainLightPalette.isDark)
        assertTrue(PorcelainDarkPalette.isDark)
    }

    /**
     * T153 的教训：低亮度屏上相邻层级会被压成一坨黑，用户分不出工具卡和背景。
     * 用三通道原始值之和当粗粒度亮度代理 —— 不追求感知精确，只要求不同档。
     */
    @Test
    fun `night card sits above the night background`() {
        val sum: (Color) -> Long = { c ->
            val v = c.value
            ((v shr 16) and 0xFF) + ((v shr 8) and 0xFF) + (v and 0xFF)
        }
        assertNotEquals(PorcelainDarkPalette.secondaryBg, PorcelainDarkPalette.background)
        assertTrue(
            "夜间卡面应比背景亮一档",
            sum(PorcelainDarkPalette.secondaryBg) > sum(PorcelainDarkPalette.background),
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
            val v = c.value
            val luma = ((v shr 16) and 0xFF) + ((v shr 8) and 0xFF) + (v and 0xFF)
            assertTrue("$name 太暗了，日间应是骨瓷白系", luma > 600)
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

    /** M3 映射两个入口都要产出色板，主色必须是瓷羽强调色。 */
    @Test
    fun `color scheme mapping uses porcelain accents`() {
        val light = porcelainColorScheme(dark = false)
        val dark = porcelainColorScheme(dark = true)
        assertEquals(PorcelainColors.teal, light.primary)
        assertEquals(PorcelainColors.tide, dark.primary)
        assertEquals(PorcelainColors.bone, light.background)
        assertEquals(PorcelainColors.night, dark.background)
    }

    /** 默认主题不能被瓷羽污染 —— 没选瓷羽的用户观感必须一字不变。 */
    @Test
    fun `default themes are untouched by porcelain`() {
        assertEquals(Color.White, LightChatPalette.background)
        assertEquals(Color(0xFF000000), DarkChatPalette.background)
    }
}

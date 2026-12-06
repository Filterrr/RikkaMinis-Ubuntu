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
 * 这些东西放在测试里而不是注释里，是因为它们都会在「顺手调个颜色」时被破坏：
 * 一个字段漏填会静默落到 ChatPalette 的默认值，两套皮肤里就有一行颜色对不上，
 * 肉眼极难发现。测试是唯一会喊出来的东西。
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

    /**
     * 日间 / 夜间必须覆盖完全相同的字段集。
     *
     * 显式列字段而不是反射：这份工程的 test 配置里没有 kotlin-reflect，
     * 反射版在 CI 上编译不过。多写二十行换来零依赖，值。
     */
    private fun colorFieldNames(p: ChatPalette): List<String> = listOf(
        "background" to p.background,
        "secondaryBg" to p.secondaryBg,
        "inputBg" to p.inputBg,
        "inputIconBg" to p.inputIconBg,
        "inputIconBorder" to p.inputIconBorder,
        "inputBorder" to p.inputBorder,
        "primaryText" to p.primaryText,
        "secondaryText" to p.secondaryText,
        "tertiaryText" to p.tertiaryText,
        "disabledText" to p.disabledText,
        "userBubble" to p.userBubble,
        "toolBg" to p.toolBg,
        "toolBorder" to p.toolBorder,
        "toolCapsuleBg" to p.toolCapsuleBg,
        "separator" to p.separator,
        "sendButton" to p.sendButton,
        "sendButtonDisabled" to p.sendButtonDisabled,
        "sendButtonFill" to p.sendButtonFill,
        "codeBlockBg" to p.codeBlockBg,
        "codeBlockText" to p.codeBlockText,
        "inlineCodeBg" to p.inlineCodeBg,
        "inlineCodeText" to p.inlineCodeText,
        "link" to p.link,
        "blockquoteBar" to p.blockquoteBar,
        "thinking" to p.thinking,
        "warningBg" to p.warningBg,
        "warningText" to p.warningText,
        "tableBorder" to p.tableBorder,
        "inputShadow" to p.inputShadow,
        "toastBg" to p.toastBg,
        "thumbnailBorder" to p.thumbnailBorder,
        "sheetHeaderBg" to p.sheetHeaderBg,
        "sheetHeaderBorder" to p.sheetHeaderBorder,
        "fabAccent" to p.fabAccent,
        "success" to p.success,
        "error" to p.error,
        "terminalThumbBg" to p.terminalThumbBg,
    ).map { it.first }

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
        assertEquals(Color(0xFFFFFFFF), LightChatPalette.background)
        assertEquals(Color(0xFF000000), DarkChatPalette.background)
    }
}
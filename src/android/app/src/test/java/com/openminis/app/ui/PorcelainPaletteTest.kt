import androidx.compose.ui.graphics.Color
import com.openminis.app.ui.theme.ChatPalette
import com.openminis.app.ui.theme.DarkChatPalette
import com.openminis.app.ui.theme.LightChatPalette
import com.openminis.app.ui.theme.PorcelainColors
import com.openminis.app.ui.theme.PorcelainDarkPalette
import com.openminis.app.ui.theme.PorcelainLightPalette
import com.openminis.app.ui.theme.PorcelainStyle
import com.openminis.app.ui.theme.porcelainColorScheme
import org.junit.Test
import kotlin.reflect.full.memberProperties
import kotlin.reflect.jvm.isAccessible
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 瓷羽色板的硬约束。
 *
 * 这些东西放在测试里而不是注释里，是因为它们都会在「顺手调个颜色」时被破坏：
 * 一个字段漏填会静默落到 ChatPalette 的默认值，两套皮肤里就有一行颜色对不上，
 * 肉眼极难发现。测试是唯一会喊出来的东西。
 */
class PorcelainPaletteTest {

    private fun allColors(palette: ChatPalette): Map<String, Long> =
        ChatPalette::class.memberProperties.mapNotNull { p ->
            p.isAccessible = true
            val v = p.get(palette)
            if (v is Color) p.name to v.value else null
        }.toMap()

    /** 日间 / 夜间必须覆盖完全相同的字段集，否则切主题会有一个颜色不跟随。 */
    @Test
    fun `light and dark palettes expose the same color fields`() {
        assertEquals(
            allColors(PorcelainLightPalette).keys,
            allColors(PorcelainDarkPalette).keys,
            "两套瓷羽色板必须覆盖同一组字段",
        )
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
        val sum: (Long) -> Long = { v ->
            ((v shr 16) and 0xFF) + ((v shr 8) and 0xFF) + (v and 0xFF)
        }
        assertTrue(PorcelainDarkPalette.secondaryBg.value != PorcelainDarkPalette.background.value)
        assertTrue(
            sum(PorcelainDarkPalette.secondaryBg.value) > sum(PorcelainDarkPalette.background.value),
            "夜间卡面应比背景亮一档",
        )
    }

    /** 纯黑压暖白会像一层塑料膜。留下限而不是写死值，防止「顺手调深一点」调回去。 */
    @Test
    fun `day primary text is ink not black`() {
        assertEquals(PorcelainColors.ink.value, PorcelainLightPalette.primaryText.value)
        assertTrue(PorcelainLightPalette.primaryText.value != 0xFF000000L)
    }

    /**
     * 发送键填充必须跟「菜单高亮文字」的 sendButton 分开。历史上这两个槽位
     * 是同一个 token，为了按钮好看去改底色时把文字对比度打穿了
     * （ChatColors.kt 的 ui-polish-C 注释记了这次事故）。
     */
    @Test
    fun `send fill is distinct from send text token`() {
        assertTrue(PorcelainLightPalette.sendButtonFill.value != PorcelainLightPalette.sendButton.value)
        assertTrue(PorcelainDarkPalette.sendButtonFill.value != PorcelainDarkPalette.sendButton.value)
    }

    /** 日间底色必须真的是浅色；三条主背景都过一遍。 */
    @Test
    fun `light palette background stays warm instead of near black`() {
        listOf(
            "background" to PorcelainLightPalette.background,
            "secondaryBg" to PorcelainLightPalette.secondaryBg,
            "inputBg" to PorcelainLightPalette.inputBg,
        ).forEach { (name, c) ->
            val v = c.value
            val luma = ((v shr 16) and 0xFF) + ((v shr 8) and 0xFF) + (v and 0xFF)
            assertTrue(luma > 600, "$name 太暗了，日间应是骨瓷白系")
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
        assertEquals(PorcelainColors.teal.value, light.primary.value)
        assertEquals(PorcelainColors.tide.value, dark.primary.value)
        assertEquals(PorcelainColors.bone.value, light.background.value)
        assertEquals(PorcelainColors.night.value, dark.background.value)
    }

    /** 默认主题不能被瓷羽污染 —— 没选瓷羽的用户观感必须一字不变。 */
    @Test
    fun `default themes are untouched by porcelain`() {
        assertEquals(0xFFFFFFFFL, LightChatPalette.background.value)
        assertEquals(0xFF000000L, DarkChatPalette.background.value)
    }
}

package com.openminis.app.ui.theme

import androidx.compose.ui.graphics.Color
import com.openminis.core.design.PorcelainTokens

/**
 * 瓷羽 / Porcelain Feather — 选定的海鸥界面主题。
 *
 * 灵感来自 P2「逸白」图标：骨瓷白底 + 墨蓝灰飞鸟。日间是暖白骨瓷，夜间是同
 * 一套材质的青黛夜釉。两套只换颜色，不换结构、不换间距、不换字体层级。
 *
 * 为什么单独一份文件而不是往 ChatColors.kt 里塞：ChatPalette 有 40 个字段，
 * 两套 palette 就是 80 行。混在一起会让原来那两个「iOS 对齐」的 palette 变
 * 得难读，也说不清哪些值是瓷羽专有的。
 *
 * 可读性：正文及辅助文字一律按 WCAG AA 普通文字 ≥4.5:1 校验，
 * 不存在「≤10sp 辅助标签豁免」；小字同样必须达标。实测由
 * PorcelainPaletteTest 使用 sRGB 线性化及 alpha 合成，覆盖背景、卡面、
 * 输入框、工具卡和用户气泡，而非只检查主背景。
 *
 * mist / mistFaint / moonMist 和原始 teal 保留给装饰、禁用态或非文字图标；
 * 活跃文字使用 slate / moonSecondary / moonAuxiliary / tealText 等可读色。
 */
object PorcelainColors {
    // 底
    val bone = Color(PorcelainTokens.bone)        // 骨瓷白
    val paper = Color(PorcelainTokens.paper)       // 纸白（卡面）
    val sand = Color(PorcelainTokens.sand)        // 沙线（描边）
    val sandSoft = Color(PorcelainTokens.sandSoft)    // 次级分隔线
    val celadon = Color(PorcelainTokens.celadon)     // 瓷青（用户气泡 / 徽章底）
    val celadonLine = Color(PorcelainTokens.celadonLine)
    val ink = Color(PorcelainTokens.ink)         // 深墨（主文字）
    val inkBody = Color(PorcelainTokens.inkBody)     // 正文
    val slate = Color(PorcelainTokens.slate)       // 次要文字
    val mist = Color(PorcelainTokens.mist)        // 装饰 / 禁用态，不能用于活跃文字
    val mistFaint = Color(PorcelainTokens.mistFaint)   // 禁用文字
    val auxiliary = Color(PorcelainTokens.auxiliary)  // 辅助文字，含瓷青气泡上 ≥4.5:1
    val teal = Color(PorcelainTokens.teal)        // 墨青（装饰强调 / 图标）
    val tealText = Color(PorcelainTokens.tealText)    // 链接及正文强调，含瓷青底 ≥4.5:1
    val tealDeep = Color(PorcelainTokens.tealDeep)    // 主按钮填充
    val tealInk = Color(PorcelainTokens.tealInk)     // 墨青文字（chip 选中）
    val chip = Color(PorcelainTokens.chip)
    val search = Color(PorcelainTokens.search)
    val success = Color(PorcelainTokens.success)
    val warning = Color(PorcelainTokens.warning)
    val error = Color(PorcelainTokens.error)
    val errorContainer = Color(PorcelainTokens.errorContainer)
    val onErrorContainer = Color(PorcelainTokens.onErrorContainer)

    // 夜釉
    val night = Color(PorcelainTokens.night)
    val nightCard = Color(PorcelainTokens.nightCard)
    val nightShell = Color(PorcelainTokens.nightShell)
    val nightLine = Color(PorcelainTokens.nightLine)
    val nightLineSoft = Color(PorcelainTokens.nightLineSoft)
    val nightUser = Color(PorcelainTokens.nightUser)
    val nightUserLine = Color(PorcelainTokens.nightUserLine)
    val moon = Color(PorcelainTokens.moon)
    val moonBody = Color(PorcelainTokens.moonBody)
    val moonSlate = Color(PorcelainTokens.moonSlate)   // 装饰灰蓝
    val moonSecondary = Color(PorcelainTokens.moonSecondary) // 次要文字，含夜间气泡上 ≥4.5:1
    val moonAuxiliary = Color(PorcelainTokens.moonSecondary) // 辅助文字；禁用态仍用 moonMist
    val moonMist = Color(PorcelainTokens.moonMist)    // 装饰 / 禁用态
    val nightGold = Color(PorcelainTokens.nightGold)   // 夜间 M3 tertiary / onTertiary 配对
    val tide = Color(PorcelainTokens.tide)        // 潮青
    val tideInk = Color(PorcelainTokens.tideInk)
    val tideDeep = Color(PorcelainTokens.tideDeep)    // 潮青上的字
    val nightChip = Color(PorcelainTokens.nightChip)
    val nightSearch = Color(PorcelainTokens.nightSearch)
    val nightSuccess = Color(PorcelainTokens.nightSuccess)
    val nightWarning = Color(PorcelainTokens.nightWarning)
    val nightError = Color(PorcelainTokens.nightError)
    val nightErrorContainer = Color(PorcelainTokens.nightErrorContainer)
    val nightOnErrorContainer = Color(PorcelainTokens.nightOnErrorContainer)

    // 功能色块（设置行图标底 / 字）
    val tileTealBg = Color(PorcelainTokens.celadon)
    val tileTealInk = Color(PorcelainTokens.teal)
    val tileSlateBg = Color(PorcelainTokens.tileSlateBg)
    val tileSlateInk = Color(PorcelainTokens.tileSlateInk)
    val tilePlumBg = Color(PorcelainTokens.tilePlumBg)
    val tilePlumInk = Color(PorcelainTokens.tilePlumInk)
    val tileSandBg = Color(PorcelainTokens.tileSandBg)
    val tileSandInk = Color(PorcelainTokens.tileSandInk) // 装饰图标色
    val sandText = Color(PorcelainTokens.sandText)    // 日间 M3 金色文字，暖沙容器上 ≥4.5:1
    val tileTealBgNight = Color(PorcelainTokens.tileTealBgNight)
    val tileSlateBgNight = Color(PorcelainTokens.tileSlateBgNight)
    val tilePlumBgNight = Color(PorcelainTokens.tilePlumBgNight)
    val tileSandBgNight = Color(PorcelainTokens.tileSandBgNight)
}

/**
 * 日间骨瓷。字段顺序与 [LightChatPalette] 一致，方便逐个 diff —— 评审时
 * 眼睛可以左右扫，不用在两份 40 行里来回找。
 */
val PorcelainLightPalette = ChatPalette(
    isDark = false,
    background = PorcelainColors.bone,
    secondaryBg = PorcelainColors.paper,
    inputBg = PorcelainColors.paper,
    inputIconBg = PorcelainColors.chip,
    inputIconBorder = PorcelainColors.sand,
    inputBorder = PorcelainColors.sand,
    primaryText = PorcelainColors.ink,
    secondaryText = PorcelainColors.slate,
    // 辅助文字也按普通文字 AA 校验；浅灰绿只保留给禁用态。
    tertiaryText = PorcelainColors.auxiliary,
    disabledText = PorcelainColors.mistFaint,
    userBubble = PorcelainColors.celadon,
    toolBg = PorcelainColors.paper,
    toolBorder = PorcelainColors.sand,
    toolCapsuleBg = PorcelainColors.chip,
    separator = PorcelainColors.sandSoft,
    // sendButton 是「菜单高亮文字」那一份，必须够黑；fill 才是按钮底。
    sendButton = PorcelainColors.ink,
    sendButtonDisabled = PorcelainColors.mist,
    sendButtonFill = PorcelainColors.tealDeep,
    // 代码块在骨瓷上不能是纯黑：纯黑块会像贴上去的补丁。用深墨底 + 瓷青字，
    // 保持同一族色温。对比实测 #DCEFEA on #16343F = 9.6:1。
    codeBlockBg = PorcelainColors.ink,
    codeBlockText = Color(0xFFDCEFEA),
    inlineCodeBg = PorcelainColors.chip,
    inlineCodeText = Color(0xFF9A5B2E),
    link = PorcelainColors.tealText,
    blockquoteBar = Color(0x802E7A82),
    thinking = PorcelainColors.tealText,
    warningBg = Color(0x14B0724A),
    warningText = Color(0xB316343F),
    tableBorder = PorcelainColors.sand,
    inputShadow = Color(0x14163436),
    toastBg = Color(0x2E2E7A82),
    thumbnailBorder = PorcelainColors.sand,
    sheetHeaderBg = PorcelainColors.paper,
    sheetHeaderBorder = PorcelainColors.sand,
    // FAB 用墨青实色而不是原来的暖米：瓷羽里「新建」是主操作，要能一眼看见。
    // 暖米当 FAB 在骨瓷底上几乎融掉（1.2:1）。
    fabAccent = PorcelainColors.teal,
    success = PorcelainColors.success,
    error = PorcelainColors.error,
    terminalThumbBg = PorcelainColors.ink,
)

/**
 * 夜间青黛。不是把日间值反过来——暖白系倒置会得到死黑，字全糊在一起。
 * 这里重新定了一套：底近黑但带青，卡面抬 6%（跟 [DarkChatPalette] 的
 * T153 理由一致：500-nit 屏上相邻层级会被压成一坨黑），强调色提亮到潮青。
 */
val PorcelainDarkPalette = ChatPalette(
    isDark = true,
    background = PorcelainColors.night,
    secondaryBg = PorcelainColors.nightCard,
    inputBg = PorcelainColors.nightCard,
    inputIconBg = PorcelainColors.nightChip,
    inputIconBorder = PorcelainColors.nightLine,
    inputBorder = PorcelainColors.nightLine,
    primaryText = PorcelainColors.moon,
    secondaryText = PorcelainColors.moonSecondary,
    tertiaryText = PorcelainColors.moonAuxiliary,
    disabledText = PorcelainColors.moonMist,
    userBubble = PorcelainColors.nightUser,
    toolBg = PorcelainColors.nightCard,
    toolBorder = PorcelainColors.nightLine,
    toolCapsuleBg = PorcelainColors.nightChip,
    separator = PorcelainColors.nightLineSoft,
    sendButton = PorcelainColors.moon,
    sendButtonDisabled = PorcelainColors.moonMist,
    sendButtonFill = PorcelainColors.tide,
    codeBlockBg = Color(0xFF0B1214),
    codeBlockText = Color(0xFF9FE0D6),
    inlineCodeBg = PorcelainColors.nightChip,
    inlineCodeText = Color(0xFFD2A06A),
    link = PorcelainColors.tide,
    blockquoteBar = Color(0x806FC7C9),
    thinking = PorcelainColors.tide,
    warningBg = Color(0x14D2A06A),
    warningText = Color(0xB3E8EFEE),
    tableBorder = PorcelainColors.nightLine,
    inputShadow = Color(0x99000000),
    toastBg = Color(0x2E6FC7C9),
    thumbnailBorder = PorcelainColors.nightLine,
    sheetHeaderBg = PorcelainColors.nightCard,
    sheetHeaderBorder = PorcelainColors.nightLine,
    fabAccent = PorcelainColors.tide,
    success = PorcelainColors.nightSuccess,
    error = PorcelainColors.nightError,
    terminalThumbBg = Color(0xFF0B1214),
)

/**
 * 瓷羽对 Material3 [androidx.compose.material3.ColorScheme] 的映射。
 *
 * 只显式映射本轮已配对核验的瓷羽槽位。其余槽位仍由
 * [androidx.compose.material3.lightColorScheme] / [darkColorScheme] 的默认值
 * 兜底；保存提示的 inverseSurface 等确有消费者，错误容器及其文字在此成对映射，
 * 不能把「未自定义」说成「无人使用」，也不据此宣称那些界面已经视觉验收。
 */
fun porcelainColorScheme(dark: Boolean) = if (dark) {
    androidx.compose.material3.darkColorScheme(
        primary = PorcelainColors.tide,
        onPrimary = PorcelainColors.tideDeep,
        primaryContainer = PorcelainColors.tileTealBgNight,
        onPrimaryContainer = PorcelainColors.tideInk,
        secondary = PorcelainColors.moonSlate,
        onSecondary = PorcelainColors.night,
        secondaryContainer = PorcelainColors.tileSlateBgNight,
        onSecondaryContainer = PorcelainColors.moon,
        tertiary = PorcelainColors.nightGold,
        onTertiary = PorcelainColors.night,
        tertiaryContainer = PorcelainColors.tileSandBgNight,
        onTertiaryContainer = PorcelainColors.nightWarning,
        background = PorcelainColors.night,
        onBackground = PorcelainColors.moon,
        surface = PorcelainColors.night,
        onSurface = PorcelainColors.moon,
        surfaceVariant = PorcelainColors.nightCard,
        onSurfaceVariant = PorcelainColors.moonSlate,
        surfaceContainerLowest = PorcelainColors.nightShell,
        surfaceContainerLow = PorcelainColors.nightCard,
        surfaceContainer = PorcelainColors.nightCard,
        surfaceContainerHigh = PorcelainColors.nightChip,
        surfaceContainerHighest = PorcelainColors.nightChip,
        outline = PorcelainColors.nightLine,
        outlineVariant = PorcelainColors.nightLineSoft,
        error = PorcelainColors.nightError,
        onError = PorcelainColors.night,
        errorContainer = PorcelainColors.nightErrorContainer,
        onErrorContainer = PorcelainColors.nightOnErrorContainer,
    )
} else {
    androidx.compose.material3.lightColorScheme(
        primary = PorcelainColors.tealText,
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = PorcelainColors.tileTealBg,
        onPrimaryContainer = PorcelainColors.tealInk,
        secondary = PorcelainColors.tileSlateInk,
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = PorcelainColors.tileSlateBg,
        onSecondaryContainer = PorcelainColors.ink,
        tertiary = PorcelainColors.sandText,
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = PorcelainColors.tileSandBg,
        onTertiaryContainer = PorcelainColors.sandText,
        background = PorcelainColors.bone,
        onBackground = PorcelainColors.ink,
        surface = PorcelainColors.bone,
        onSurface = PorcelainColors.ink,
        surfaceVariant = PorcelainColors.paper,
        onSurfaceVariant = PorcelainColors.slate,
        surfaceContainerLowest = PorcelainColors.bone,
        surfaceContainerLow = PorcelainColors.paper,
        surfaceContainer = PorcelainColors.paper,
        surfaceContainerHigh = PorcelainColors.paper,
        surfaceContainerHighest = PorcelainColors.paper,
        outline = PorcelainColors.sand,
        outlineVariant = PorcelainColors.sandSoft,
        error = PorcelainColors.error,
        onError = Color(0xFFFFFFFF),
        errorContainer = PorcelainColors.errorContainer,
        onErrorContainer = PorcelainColors.onErrorContainer,
    )
}

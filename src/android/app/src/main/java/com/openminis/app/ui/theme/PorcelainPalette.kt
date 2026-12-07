package com.openminis.app.ui.theme

import androidx.compose.ui.graphics.Color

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
    val bone = Color(0xFFF4F2EC)        // 骨瓷白
    val paper = Color(0xFFFBFAF6)       // 纸白（卡面）
    val sand = Color(0xFFE9E5D9)        // 沙线（描边）
    val sandSoft = Color(0xFFEFECE1)    // 次级分隔线
    val celadon = Color(0xFFE7EFEC)     // 瓷青（用户气泡 / 徽章底）
    val celadonLine = Color(0xFFDCE7E3)
    val ink = Color(0xFF16343F)         // 深墨（主文字）
    val inkBody = Color(0xFF2A454E)     // 正文
    val slate = Color(0xFF5B6E73)       // 次要文字
    val mist = Color(0xFF93A19F)        // 装饰 / 禁用态，不能用于活跃文字
    val mistFaint = Color(0xFFA3AFAD)   // 禁用文字
    val auxiliary = Color(0xFF55686D)  // 辅助文字，含瓷青气泡上 ≥4.5:1
    val teal = Color(0xFF2E7A82)        // 墨青（装饰强调 / 图标）
    val tealText = Color(0xFF276B73)    // 链接及正文强调，含瓷青底 ≥4.5:1
    val tealDeep = Color(0xFF1E434E)    // 主按钮填充
    val tealInk = Color(0xFF24606B)     // 墨青文字（chip 选中）
    val chip = Color(0xFFF5F3EC)
    val search = Color(0xFFEDEAE2)
    val success = Color(0xFF2E7A5E)
    val warning = Color(0xFFB0724A)

    // 夜釉
    val night = Color(0xFF101719)
    val nightCard = Color(0xFF182124)
    val nightShell = Color(0xFF0C1315)
    val nightLine = Color(0xFF253033)
    val nightLineSoft = Color(0xFF1F2A2D)
    val nightUser = Color(0xFF1C2E33)
    val nightUserLine = Color(0xFF273F45)
    val moon = Color(0xFFE8EFEE)
    val moonBody = Color(0xFFC6D4D3)
    val moonSlate = Color(0xFF7E9295)   // 装饰灰蓝
    val moonSecondary = Color(0xFF8A9B9E) // 次要文字，含夜间气泡上 ≥4.5:1
    val moonAuxiliary = Color(0xFF8A9B9E) // 辅助文字；禁用态仍用 moonMist
    val moonMist = Color(0xFF64787C)    // 装饰 / 禁用态
    val nightGold = Color(0xFFD2B37A)   // 夜间 M3 tertiary / onTertiary 配对
    val tide = Color(0xFF6FC7C9)        // 潮青
    val tideInk = Color(0xFF8ED9DB)
    val tideDeep = Color(0xFF08252A)    // 潮青上的字
    val nightChip = Color(0xFF1B2528)
    val nightSearch = Color(0xFF172023)
    val nightSuccess = Color(0xFF5FC79F)
    val nightWarning = Color(0xFFD2A06A)

    // 功能色块（设置行图标底 / 字）
    val tileTealBg = Color(0xFFE7EFEC)
    val tileTealInk = Color(0xFF2E7A82)
    val tileSlateBg = Color(0xFFEAEFEC)
    val tileSlateInk = Color(0xFF4F6B70)
    val tilePlumBg = Color(0xFFF0E9EE)
    val tilePlumInk = Color(0xFF7A5A72)
    val tileSandBg = Color(0xFFF4EEE1)
    val tileSandInk = Color(0xFF8A6A3B) // 装饰图标色
    val sandText = Color(0xFF806034)    // 日间 M3 金色文字，暖沙容器上 ≥4.5:1
    val tileTealBgNight = Color(0xFF173336)
    val tileSlateBgNight = Color(0xFF1A2B2F)
    val tilePlumBgNight = Color(0xFF2B2027)
    val tileSandBgNight = Color(0xFF2C2619)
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
    error = Color(0xFFB4463F),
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
    error = Color(0xFFE0676B),
    terminalThumbBg = Color(0xFF0B1214),
)

/**
 * 瓷羽对 Material3 [androidx.compose.material3.ColorScheme] 的映射。
 *
 * 只显式映射本轮已配对核验的瓷羽槽位。其余槽位仍由
 * [androidx.compose.material3.lightColorScheme] / [darkColorScheme] 的默认值
 * 兜底；保存提示的 inverseSurface、备份删除的 errorContainer 等确有消费者，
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
        error = Color(0xFFE0676B),
        onError = PorcelainColors.night,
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
        error = Color(0xFFB4463F),
        onError = Color(0xFFFFFFFF),
    )
}

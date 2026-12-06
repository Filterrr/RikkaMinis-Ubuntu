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
 * 对比度（WCAG，实测见 docs/ui/porcelain.md）：
 *   日间  primaryText #16343F on #F4F2EC = 11.75:1
 *         body        #2A454E on #F4F2EC =  9.11:1
 *         accent      #2E7A82 on #F4F2EC =  4.44:1  （仅图标 / ≥14sp 半粗）
 *         secondary   #5B6E73 on #F4F2EC =  4.78:1
 *         tertiary    #93A19F on #F4F2EC =  2.39:1  （仅 ≤10sp 辅助标签）
 *   夜间  primaryText #E8EFEE on #101719 = 15.55:1
 *         body        #C6D4D3 on #101719 = 11.88:1
 *         accent      #6FC7C9 on #101719 =  9.23:1
 *
 * [porcelain-tertiary-guard] 日间 tertiary 只有 2.39:1，这不是手滑：iOS 那套
 * 也是 30% alpha 的系统色。它出现的地方只有占位符、分组微标和分隔标题，全部
 * ≤10sp。任何正文级文本必须用 secondaryText 起步。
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
    val mist = Color(0xFF93A19F)        // 三级 / 辅助
    val mistFaint = Color(0xFFA3AFAD)   // 占位符
    val teal = Color(0xFF2E7A82)        // 墨青（强调）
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
    val moonSlate = Color(0xFF7E9295)
    val moonMist = Color(0xFF64787C)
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
    val tileSandInk = Color(0xFF8A6A3B)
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
    // 0xFFA3AFAD 而不是 0x4D3C3C43：瓷羽的「淡」是实色灰绿，不是半透明黑。
    // 半透明黑落在暖白上会发脏，跟骨瓷的观感正好相反。
    tertiaryText = PorcelainColors.mistFaint,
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
    link = PorcelainColors.teal,
    blockquoteBar = Color(0x802E7A82),
    thinking = PorcelainColors.teal,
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
    secondaryText = PorcelainColors.moonSlate,
    tertiaryText = PorcelainColors.moonMist,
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
 * 只覆盖真正会被设置页 / 弹窗 / 菜单读到的槽位。没列出的项由
 * [androidx.compose.material3.lightColorScheme] / [darkColorScheme] 的默认值
 * 兜底——那些槽位在本 App 里没有引用的地方，硬填反而会造出没人验过的组合。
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
        tertiary = PorcelainColors.tileSandInk,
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
        primary = PorcelainColors.teal,
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = PorcelainColors.tileTealBg,
        onPrimaryContainer = PorcelainColors.tealInk,
        secondary = PorcelainColors.tileSlateInk,
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = PorcelainColors.tileSlateBg,
        onSecondaryContainer = PorcelainColors.ink,
        tertiary = PorcelainColors.tileSandInk,
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = PorcelainColors.tileSandBg,
        onTertiaryContainer = PorcelainColors.tileSandInk,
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

package com.openminis.core.design

/** Single-source brand ARGB tokens used by Android and Desktop. Platform semantic aliases preserve the approved visual design. */
object PorcelainTokens {
    const val bone: Long = 0xFFF4F2ECL
    const val paper: Long = 0xFFFBFAF6L
    const val sand: Long = 0xFFE9E5D9L
    const val sandSoft: Long = 0xFFEFECE1L
    const val celadon: Long = 0xFFE7EFECL
    const val celadonLine: Long = 0xFFDCE7E3L
    const val ink: Long = 0xFF16343FL
    const val inkBody: Long = 0xFF2A454EL
    const val slate: Long = 0xFF5B6E73L
    const val mist: Long = 0xFF93A19FL
    const val mistFaint: Long = 0xFFA3AFADL
    const val auxiliary: Long = 0xFF55686DL
    const val teal: Long = 0xFF2E7A82L
    const val tealText: Long = 0xFF276B73L
    const val tealDeep: Long = 0xFF1E434EL
    const val tealInk: Long = 0xFF24606BL
    const val chip: Long = 0xFFF5F3ECL
    const val search: Long = 0xFFEDEAE2L
    const val success: Long = 0xFF2E7A5EL
    const val warning: Long = 0xFFB0724AL
    const val night: Long = 0xFF101719L
    const val nightCard: Long = 0xFF182124L
    const val nightShell: Long = 0xFF0C1315L
    const val nightLine: Long = 0xFF253033L
    const val nightLineSoft: Long = 0xFF1F2A2DL
    const val nightUser: Long = 0xFF1C2E33L
    const val nightUserLine: Long = 0xFF273F45L
    const val moon: Long = 0xFFE8EFEEL
    const val moonBody: Long = 0xFFC6D4D3L
    const val moonSlate: Long = 0xFF7E9295L
    const val moonSecondary: Long = 0xFF8A9B9EL
    const val moonAuxiliary: Long = 0xFF8A9B9EL
    const val moonMist: Long = 0xFF64787CL
    const val nightGold: Long = 0xFFD2B37AL
    const val tide: Long = 0xFF6FC7C9L
    const val tideInk: Long = 0xFF8ED9DBL
    const val tideDeep: Long = 0xFF08252AL
    const val nightChip: Long = 0xFF1B2528L
    const val nightSearch: Long = 0xFF172023L
    const val nightSuccess: Long = 0xFF5FC79FL
    const val nightWarning: Long = 0xFFD2A06AL
    const val tileTealBg: Long = 0xFFE7EFECL
    const val tileTealInk: Long = 0xFF2E7A82L
    const val tileSlateBg: Long = 0xFFEAEFECL
    const val tileSlateInk: Long = 0xFF4F6B70L
    const val tilePlumBg: Long = 0xFFF0E9EEL
    const val tilePlumInk: Long = 0xFF7A5A72L
    const val tileSandBg: Long = 0xFFF4EEE1L
    const val tileSandInk: Long = 0xFF8A6A3BL
    const val sandText: Long = 0xFF806034L
    const val tileTealBgNight: Long = 0xFF173336L
    const val tileSlateBgNight: Long = 0xFF1A2B2FL
    const val tilePlumBgNight: Long = 0xFF2B2027L
    const val tileSandBgNight: Long = 0xFF2C2619L

    // Destructive actions use the same readable foreground/container pairs on both platforms.
    const val error: Long = 0xFFB4463FL
    const val errorContainer: Long = 0xFFF9E4E0L
    const val onErrorContainer: Long = 0xFF7F2E2AL
    const val nightError: Long = 0xFFE0676BL
    const val nightErrorContainer: Long = 0xFF3A2224L
    const val nightOnErrorContainer: Long = 0xFFFFDAD6L
}

/** Shared shape hierarchy. Density, page width and touch targets stay platform-specific. */
object PorcelainGeometryTokens {
    const val cardRadius = 16
    const val stackRadius = 14
    const val inputRadius = 20
    const val userRadius = 16
    const val userTailRadius = 4
    const val iconRadius = 9
}

object DesktopPorcelainTokens {
    object Light {
        const val bg: Long = PorcelainTokens.bone
        const val surface: Long = PorcelainTokens.paper
        const val sidebar: Long = 0xFFEEECE4L
        const val card: Long = PorcelainTokens.paper
        const val line: Long = 0xFFE3E2D8L
        const val lineSoft: Long = 0xFFEAE8E0L
        const val ink: Long = PorcelainTokens.ink
        const val muted: Long = PorcelainTokens.slate
        const val accent: Long = PorcelainTokens.tealText
        const val accentWash: Long = 0xFFE3ECE6L
        const val accentQuiet: Long = 0xFFD5E3DEL
        const val bubble: Long = 0xFFE7EFEAL
        const val gold: Long = PorcelainTokens.sandText
        const val goldBg: Long = 0xFFF2ECDFL
        const val success: Long = PorcelainTokens.success
        const val violet: Long = PorcelainTokens.tilePlumInk
        const val secondaryText: Long = PorcelainTokens.slate
        const val bubbleBorder: Long = PorcelainTokens.celadonLine
        const val inputBorder: Long = PorcelainTokens.sand
        const val actionFill: Long = PorcelainTokens.tealDeep
        const val onAction: Long = PorcelainTokens.paper
        const val tileTeal: Long = PorcelainTokens.tileTealBg
        const val onTileTeal: Long = PorcelainTokens.tealText
        const val error: Long = PorcelainTokens.error
        const val errorContainer: Long = PorcelainTokens.errorContainer
        const val onErrorContainer: Long = PorcelainTokens.onErrorContainer
        const val userBubble: Long = PorcelainTokens.celadon
    }
    object Dark {
        const val bg: Long = PorcelainTokens.night
        const val surface: Long = PorcelainTokens.nightCard
        const val sidebar: Long = 0xFF131C1FL
        const val card: Long = PorcelainTokens.nightCard
        const val line: Long = 0xFF293538L
        const val lineSoft: Long = 0xFF222E31L
        const val ink: Long = PorcelainTokens.moon
        const val muted: Long = 0xFF9AADB0L
        const val accent: Long = PorcelainTokens.tide
        const val accentWash: Long = 0xFF203538L
        const val accentQuiet: Long = 0xFF2C484BL
        const val bubble: Long = PorcelainTokens.nightUser
        const val gold: Long = PorcelainTokens.nightGold
        const val goldBg: Long = 0xFF2C291EL
        const val success: Long = 0xFF7BCCACL
        const val violet: Long = 0xFFC495B8L
        const val secondaryText: Long = PorcelainTokens.moonSecondary
        const val bubbleBorder: Long = PorcelainTokens.nightUserLine
        const val inputBorder: Long = PorcelainTokens.nightLine
        const val actionFill: Long = PorcelainTokens.tide
        const val onAction: Long = PorcelainTokens.tideDeep
        const val tileTeal: Long = PorcelainTokens.tileTealBgNight
        const val onTileTeal: Long = PorcelainTokens.tide
        const val error: Long = PorcelainTokens.nightError
        const val errorContainer: Long = PorcelainTokens.nightErrorContainer
        const val onErrorContainer: Long = PorcelainTokens.nightOnErrorContainer
        const val userBubble: Long = PorcelainTokens.nightUser
    }
}

/** Correct ARGB -> CSS conversion, including semitransparent colors. */
fun argbToCss(argb: Long): String {
    val rgb = argb and 0x00FFFFFFL
    val alpha = (argb ushr 24) and 0xFFL
    return "#" + rgb.toString(16).padStart(6, '0') + if (alpha == 255L) "" else alpha.toString(16).padStart(2, '0')
}

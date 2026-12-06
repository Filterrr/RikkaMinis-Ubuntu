package com.openminis.app.ui.theme

import androidx.compose.animation.animateColor
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable

/** Only transitions touching Porcelain animate; the old material stays instant. */
internal data class SurfaceThemeTarget(val porcelain: Boolean, val dark: Boolean)

internal fun chatPaletteFor(target: SurfaceThemeTarget): ChatPalette = when {
    target.porcelain && target.dark -> PorcelainDarkPalette
    target.porcelain -> PorcelainLightPalette
    target.dark -> DarkChatPalette
    else -> LightChatPalette
}

@Composable
private fun Transition<SurfaceThemeTarget>.colour(
    label: String,
    value: @Composable (SurfaceThemeTarget) -> androidx.compose.ui.graphics.Color,
): androidx.compose.ui.graphics.Color = animateColor(
    transitionSpec = {
        if (initialState.porcelain || targetState.porcelain)
            tween(260, easing = FastOutSlowInEasing) else snap()
    },
    label = label,
    targetValueByState = value,
).value

@Composable
internal fun animatedChatPalette(transition: Transition<SurfaceThemeTarget>): ChatPalette =
    chatPaletteFor(transition.targetState).copy(
        background = transition.colour("chat.background") { chatPaletteFor(it).background },
        secondaryBg = transition.colour("chat.secondaryBg") { chatPaletteFor(it).secondaryBg },
        inputBg = transition.colour("chat.inputBg") { chatPaletteFor(it).inputBg },
        inputIconBg = transition.colour("chat.inputIconBg") { chatPaletteFor(it).inputIconBg },
        inputIconBorder = transition.colour("chat.inputIconBorder") { chatPaletteFor(it).inputIconBorder },
        inputBorder = transition.colour("chat.inputBorder") { chatPaletteFor(it).inputBorder },
        primaryText = transition.colour("chat.primaryText") { chatPaletteFor(it).primaryText },
        secondaryText = transition.colour("chat.secondaryText") { chatPaletteFor(it).secondaryText },
        tertiaryText = transition.colour("chat.tertiaryText") { chatPaletteFor(it).tertiaryText },
        disabledText = transition.colour("chat.disabledText") { chatPaletteFor(it).disabledText },
        userBubble = transition.colour("chat.userBubble") { chatPaletteFor(it).userBubble },
        toolBg = transition.colour("chat.toolBg") { chatPaletteFor(it).toolBg },
        toolBorder = transition.colour("chat.toolBorder") { chatPaletteFor(it).toolBorder },
        toolCapsuleBg = transition.colour("chat.toolCapsuleBg") { chatPaletteFor(it).toolCapsuleBg },
        separator = transition.colour("chat.separator") { chatPaletteFor(it).separator },
        sendButton = transition.colour("chat.sendButton") { chatPaletteFor(it).sendButton },
        sendButtonDisabled = transition.colour("chat.sendButtonDisabled") { chatPaletteFor(it).sendButtonDisabled },
        sendButtonFill = transition.colour("chat.sendButtonFill") { chatPaletteFor(it).sendButtonFill },
        codeBlockBg = transition.colour("chat.codeBlockBg") { chatPaletteFor(it).codeBlockBg },
        codeBlockText = transition.colour("chat.codeBlockText") { chatPaletteFor(it).codeBlockText },
        inlineCodeBg = transition.colour("chat.inlineCodeBg") { chatPaletteFor(it).inlineCodeBg },
        inlineCodeText = transition.colour("chat.inlineCodeText") { chatPaletteFor(it).inlineCodeText },
        link = transition.colour("chat.link") { chatPaletteFor(it).link },
        blockquoteBar = transition.colour("chat.blockquoteBar") { chatPaletteFor(it).blockquoteBar },
        thinking = transition.colour("chat.thinking") { chatPaletteFor(it).thinking },
        warningBg = transition.colour("chat.warningBg") { chatPaletteFor(it).warningBg },
        warningText = transition.colour("chat.warningText") { chatPaletteFor(it).warningText },
        tableBorder = transition.colour("chat.tableBorder") { chatPaletteFor(it).tableBorder },
        inputShadow = transition.colour("chat.inputShadow") { chatPaletteFor(it).inputShadow },
        toastBg = transition.colour("chat.toastBg") { chatPaletteFor(it).toastBg },
        thumbnailBorder = transition.colour("chat.thumbnailBorder") { chatPaletteFor(it).thumbnailBorder },
        sheetHeaderBg = transition.colour("chat.sheetHeaderBg") { chatPaletteFor(it).sheetHeaderBg },
        sheetHeaderBorder = transition.colour("chat.sheetHeaderBorder") { chatPaletteFor(it).sheetHeaderBorder },
        fabAccent = transition.colour("chat.fabAccent") { chatPaletteFor(it).fabAccent },
        success = transition.colour("chat.success") { chatPaletteFor(it).success },
        error = transition.colour("chat.error") { chatPaletteFor(it).error },
        terminalThumbBg = transition.colour("chat.terminalThumbBg") { chatPaletteFor(it).terminalThumbBg },
    )

@Composable
internal fun animatedMaterialScheme(
    transition: Transition<SurfaceThemeTarget>,
    schemeFor: (SurfaceThemeTarget) -> ColorScheme,
): ColorScheme = schemeFor(transition.targetState).copy(
    primary = transition.colour("material.primary") { schemeFor(it).primary },
    onPrimary = transition.colour("material.onPrimary") { schemeFor(it).onPrimary },
    primaryContainer = transition.colour("material.primaryContainer") { schemeFor(it).primaryContainer },
    onPrimaryContainer = transition.colour("material.onPrimaryContainer") { schemeFor(it).onPrimaryContainer },
    inversePrimary = transition.colour("material.inversePrimary") { schemeFor(it).inversePrimary },
    secondary = transition.colour("material.secondary") { schemeFor(it).secondary },
    onSecondary = transition.colour("material.onSecondary") { schemeFor(it).onSecondary },
    secondaryContainer = transition.colour("material.secondaryContainer") { schemeFor(it).secondaryContainer },
    onSecondaryContainer = transition.colour("material.onSecondaryContainer") { schemeFor(it).onSecondaryContainer },
    tertiary = transition.colour("material.tertiary") { schemeFor(it).tertiary },
    onTertiary = transition.colour("material.onTertiary") { schemeFor(it).onTertiary },
    tertiaryContainer = transition.colour("material.tertiaryContainer") { schemeFor(it).tertiaryContainer },
    onTertiaryContainer = transition.colour("material.onTertiaryContainer") { schemeFor(it).onTertiaryContainer },
    background = transition.colour("material.background") { schemeFor(it).background },
    onBackground = transition.colour("material.onBackground") { schemeFor(it).onBackground },
    surface = transition.colour("material.surface") { schemeFor(it).surface },
    onSurface = transition.colour("material.onSurface") { schemeFor(it).onSurface },
    surfaceVariant = transition.colour("material.surfaceVariant") { schemeFor(it).surfaceVariant },
    onSurfaceVariant = transition.colour("material.onSurfaceVariant") { schemeFor(it).onSurfaceVariant },
    surfaceTint = transition.colour("material.surfaceTint") { schemeFor(it).surfaceTint },
    inverseSurface = transition.colour("material.inverseSurface") { schemeFor(it).inverseSurface },
    inverseOnSurface = transition.colour("material.inverseOnSurface") { schemeFor(it).inverseOnSurface },
    error = transition.colour("material.error") { schemeFor(it).error },
    onError = transition.colour("material.onError") { schemeFor(it).onError },
    errorContainer = transition.colour("material.errorContainer") { schemeFor(it).errorContainer },
    onErrorContainer = transition.colour("material.onErrorContainer") { schemeFor(it).onErrorContainer },
    outline = transition.colour("material.outline") { schemeFor(it).outline },
    outlineVariant = transition.colour("material.outlineVariant") { schemeFor(it).outlineVariant },
    scrim = transition.colour("material.scrim") { schemeFor(it).scrim },
    surfaceBright = transition.colour("material.surfaceBright") { schemeFor(it).surfaceBright },
    surfaceDim = transition.colour("material.surfaceDim") { schemeFor(it).surfaceDim },
    surfaceContainerLowest = transition.colour("material.surfaceContainerLowest") { schemeFor(it).surfaceContainerLowest },
    surfaceContainerLow = transition.colour("material.surfaceContainerLow") { schemeFor(it).surfaceContainerLow },
    surfaceContainer = transition.colour("material.surfaceContainer") { schemeFor(it).surfaceContainer },
    surfaceContainerHigh = transition.colour("material.surfaceContainerHigh") { schemeFor(it).surfaceContainerHigh },
    surfaceContainerHighest = transition.colour("material.surfaceContainerHighest") { schemeFor(it).surfaceContainerHighest },
)

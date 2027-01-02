package com.openminis.core.design

import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Executes the real shared values, independent of Compose or a platform SDK. */
class PorcelainDesignTokensTest {
    private fun luminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val value = ((argb ushr shift) and 255L) / 255.0
            return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return channel(16) * 0.2126 + channel(8) * 0.7152 + channel(0) * 0.0722
    }

    private fun contrast(foreground: Long, background: Long): Double {
        assertEquals(255L, foreground ushr 24)
        assertEquals(255L, background ushr 24)
        val fg = luminance(foreground)
        val bg = luminance(background)
        return (maxOf(fg, bg) + 0.05) / (minOf(fg, bg) + 0.05)
    }

    @Test fun destructiveForegroundAndContainerMeetNormalTextAAInBothModes() {
        listOf(
            "light destructive" to (PorcelainTokens.onErrorContainer to PorcelainTokens.errorContainer),
            "dark destructive" to (PorcelainTokens.nightOnErrorContainer to PorcelainTokens.nightErrorContainer),
            "light error" to (PorcelainTokens.error to PorcelainTokens.paper),
            "dark error" to (PorcelainTokens.nightError to PorcelainTokens.nightCard),
        ).forEach { (name, pair) ->
            assertTrue(contrast(pair.first, pair.second) >= 4.5, "$name must meet 4.5:1")
        }
    }

    @Test fun actionAndActiveCopyPairsRemainReadableWithoutOpacity() {
        listOf(
            DesktopPorcelainTokens.Light.onAction to DesktopPorcelainTokens.Light.actionFill,
            DesktopPorcelainTokens.Dark.onAction to DesktopPorcelainTokens.Dark.actionFill,
            DesktopPorcelainTokens.Light.secondaryText to DesktopPorcelainTokens.Light.surface,
            DesktopPorcelainTokens.Dark.secondaryText to DesktopPorcelainTokens.Dark.surface,
            DesktopPorcelainTokens.Light.onTileTeal to DesktopPorcelainTokens.Light.tileTeal,
            DesktopPorcelainTokens.Dark.onTileTeal to DesktopPorcelainTokens.Dark.tileTeal,
        ).forEach { (foreground, background) -> assertTrue(contrast(foreground, background) >= 4.5) }
    }

    @Test fun desktopSemanticPairsAliasTheSameBrandValuesAsAndroid() {
        assertEquals(PorcelainTokens.celadon, DesktopPorcelainTokens.Light.userBubble)
        assertEquals(PorcelainTokens.nightUser, DesktopPorcelainTokens.Dark.userBubble)
        assertEquals(PorcelainTokens.sand, DesktopPorcelainTokens.Light.inputBorder)
        assertEquals(PorcelainTokens.nightLine, DesktopPorcelainTokens.Dark.inputBorder)
        assertEquals(PorcelainTokens.onErrorContainer, DesktopPorcelainTokens.Light.onErrorContainer)
        assertEquals(PorcelainTokens.nightOnErrorContainer, DesktopPorcelainTokens.Dark.onErrorContainer)
        assertEquals(PorcelainTokens.slate, DesktopPorcelainTokens.Light.secondaryText)
        assertEquals(PorcelainTokens.moonSecondary, DesktopPorcelainTokens.Dark.secondaryText)
    }

    @Test fun sharedShapeHierarchyPreservesTheApprovedRadii() {
        assertEquals(16, PorcelainGeometryTokens.cardRadius)
        assertEquals(14, PorcelainGeometryTokens.stackRadius)
        assertEquals(20, PorcelainGeometryTokens.inputRadius)
        assertEquals(16, PorcelainGeometryTokens.userRadius)
        assertEquals(4, PorcelainGeometryTokens.userTailRadius)
        assertEquals(9, PorcelainGeometryTokens.iconRadius)
        assertTrue(PorcelainGeometryTokens.userTailRadius < PorcelainGeometryTokens.userRadius)
        assertTrue(PorcelainGeometryTokens.cardRadius < PorcelainGeometryTokens.inputRadius)
    }

    @Test fun cssArgbConversionRetainsRgbAndMovesAlphaToTheEnd() {
        assertEquals("#b4463f", argbToCss(PorcelainTokens.error))
        assertEquals("#12345680", argbToCss(0x80123456))
        assertEquals("#00000000", argbToCss(0x00000000))
    }
}

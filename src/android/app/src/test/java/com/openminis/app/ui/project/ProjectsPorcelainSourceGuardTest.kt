package com.openminis.app.ui.project

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SOURCE guards only; no screenshots, Compose measurement or contrast execution here. */
class ProjectsPorcelainSourceGuardTest {
    private val screen = ProductionSources.read("ui/project/ProjectsScreen.kt")
    private val row = screen.substringAfter("private fun ProjectRow(").substringBefore("fun ProjectEditorDialog(")
    private val editor = screen.substringAfter("fun ProjectEditorDialog(")

    @Test fun porcelainIdentityGatesTypographyAndClassicKeepsItsExistingTitle() {
        val appBar = screen.substringAfter("TopAppBar(").substringBefore("navigationIcon =")
        assertTrue(appBar.contains("if (porcelain)"))
        assertTrue(appBar.contains("fontFamily = FontFamily.Serif"))
        assertTrue(appBar.contains("fontSize = MaterialTheme.typography.titleLarge.fontSize * (21f / 22f)"))
        assertFalse(appBar.contains("fontSize = 21.sp"))
        assertTrue(appBar.contains("fontWeight = FontWeight.Bold"))
        assertTrue(appBar.contains("Text(stringResource(R.string.projects_title), fontWeight = FontWeight.SemiBold)"))
        assertTrue(screen.contains("val porcelain = LocalPorcelainStyle.current"))
    }

    @Test fun roundedSwipeContainerAndOpaqueForegroundShareTheCurrentCardSurface() {
        assertTrue(row.contains("val chatPalette = LocalChatPalette.current"))
        assertTrue(row.contains("RoundedCornerShape(PorcelainGeometryTokens.cardRadius.dp)"))
        assertTrue(row.contains("if (porcelain) Modifier\n                    .clip(cardShape)"))
        assertTrue(row.contains(".background(chatPalette.secondaryBg)"))
        assertTrue(row.contains(".border(0.5.dp, chatPalette.inputBorder, cardShape)"))
        assertTrue(row.contains("rowColor = if (porcelain) chatPalette.secondaryBg else palette.background"))
        assertTrue(screen.contains("PaddingValues(16.dp) else PaddingValues(0.dp)"))
        assertTrue(screen.contains("Arrangement.spacedBy(if (porcelain) 16.dp else 0.dp)"))
    }

    @Test fun hierarchyUsesOpaqueCurrentPaletteAndRetainsClassicTypographyAndAlpha() {
        assertTrue(row.contains(".size(if (porcelain) 29.dp else 34.dp)"))
        assertTrue(row.contains("RoundedCornerShape(if (porcelain) PorcelainGeometryTokens.iconRadius.dp else 8.dp)"))
        assertTrue(row.contains("fontSize = MaterialTheme.typography.bodyLarge.fontSize * (13f / 16f)"))
        assertTrue(row.contains("fontWeight = FontWeight.Medium"))
        assertTrue(row.contains("else MaterialTheme.typography.bodyLarge"))
        assertTrue(row.contains("fontSize = MaterialTheme.typography.bodySmall.fontSize * (11f / 12f)"))
        assertTrue(row.contains("style = MaterialTheme.typography.labelSmall"))
        assertTrue(row.contains("if (porcelain) chatPalette.secondaryText else palette.onSurfaceVariant"))
        assertTrue(row.contains("if (porcelain) chatPalette.tertiaryText else palette.onSurfaceVariant.copy(alpha = 0.7f)"))
        assertFalse(row.contains("chatPalette.tertiaryText.copy("))
        assertFalse(row.contains("chatPalette.secondaryText.copy("))
    }

    @Test fun rowsGrowAndTheEditorKeepsClassicDefaultsAndAccessibleModelTouchTarget() {
        assertTrue(row.contains("Modifier.heightIn(min = 72.dp)"))
        assertFalse(row.contains(".height("))
        assertTrue(row.contains("Column(modifier = Modifier.weight(1f)"))
        assertTrue(row.contains("IconButton(onClick = onArchive)"))
        assertTrue(editor.contains("shape = if (porcelain) RoundedCornerShape(PorcelainGeometryTokens.cardRadius.dp) else AlertDialogDefaults.shape"))
        assertTrue(editor.contains("containerColor = if (porcelain) LocalChatPalette.current.secondaryBg else AlertDialogDefaults.containerColor"))
        assertTrue(editor.contains("Text(title, fontFamily = FontFamily.Serif, fontSize = MaterialTheme.typography.titleLarge.fontSize * (21f / 22f)"))
        assertTrue(editor.contains(".heightIn(min = 48.dp)\n                        .clickable { showModelPicker = true }"))
    }

    @Test fun porcelainErrorSlotsAreMappedInPairsWithoutChangingOtherTextTokens() {
        val palette = ProductionSources.read("ui/theme/PorcelainPalette.kt")
        listOf("error", "errorContainer", "onErrorContainer", "nightError", "nightErrorContainer", "nightOnErrorContainer").forEach {
            assertTrue(palette.contains("val $it = Color(PorcelainTokens.$it)"))
        }
        assertTrue(palette.contains("errorContainer = PorcelainColors.errorContainer"))
        assertTrue(palette.contains("onErrorContainer = PorcelainColors.onErrorContainer"))
        assertTrue(palette.contains("errorContainer = PorcelainColors.nightErrorContainer"))
        assertTrue(palette.contains("onErrorContainer = PorcelainColors.nightOnErrorContainer"))
    }
}

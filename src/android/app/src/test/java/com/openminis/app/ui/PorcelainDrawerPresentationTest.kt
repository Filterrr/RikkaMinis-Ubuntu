package com.openminis.app.ui

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source guards only; Compose rendering and timing still require a device. */
class PorcelainDrawerPresentationTest {
    // Lex comments rather than deleting them with a regex: URLs, MIME strings,
    // raw strings, escaped quotes and nested Kotlin comments must survive.
    private fun withoutComments(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith("//", i) -> {
                    while (i < text.length && text[i] != '\n') i++
                    out.append(' ')
                }
                text.startsWith("/*", i) -> {
                    var depth = 1
                    i += 2
                    while (i < text.length && depth > 0) {
                        when {
                            text.startsWith("/*", i) -> { depth++; i += 2 }
                            text.startsWith("*/", i) -> { depth--; i += 2 }
                            else -> { if (text[i] == '\n') out.append('\n'); i++ }
                        }
                    }
                    require(depth == 0) { "Unclosed Kotlin comment" }
                    out.append(' ')
                }
                text.startsWith("\"\"\"", i) -> {
                    val end = text.indexOf("\"\"\"", i + 3)
                    require(end >= 0) { "Unclosed Kotlin raw string" }
                    out.append(text, i, end + 3)
                    i = end + 3
                }
                text[i] == '"' || text[i] == '\'' -> {
                    val quote = text[i]
                    out.append(text[i++])
                    while (i < text.length) {
                        val ch = text[i++]
                        out.append(ch)
                        if (ch == '\\' && i < text.length) out.append(text[i++])
                        else if (ch == quote) break
                    }
                }
                else -> out.append(text[i++])
            }
        }
        return out.toString()
    }

    private fun row(): String {
        val source = withoutComments(ProductionSources.read("ui/chat/ChatHistoryDrawer.kt"))
        val start = source.indexOf("private fun DrawerSessionRow(")
        assertTrue("Production drawer row must exist", start >= 0)
        return source.substring(start).replace(Regex("\\s+"), " ")
    }

    @Test fun `comment lexer preserves literals and rejects comment-only evidence`() {
        val literal = "val mime = \"image/*\"; val url = \"https://example.org\"; " +
            "val raw = \"\"\"// raw /* literal */\"\"\"; val escaped = \"\\\"// literal\"; val slash = '/'"
        assertEquals(literal, withoutComments(literal))
        val clean = withoutComments("/* outer /* nested */ done */ val x = 1 // fake animateColorAsState\n")
        assertTrue(clean.contains("val x = 1"))
        assertFalse(clean.contains("nested"))
        assertFalse(clean.contains("animateColorAsState"))
    }

    @Test fun `12sp preview uses opaque porcelain secondary text and preserves default alpha`() {
        val row = row()
        val start = row.indexOf("text = preview,")
        val end = row.indexOf("overflow = TextOverflow.Ellipsis,", start)
        assertTrue("Preview Text must be present", start >= 0 && end > start)
        val preview = row.substring(start, end)
        assertTrue(preview.contains("fontSize = 12.sp,"))
        assertTrue(preview.contains("color = if (porcelain) palette.secondaryText else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),"))
        assertFalse("Porcelain secondary text must not be alpha-reduced", preview.contains("secondaryText.copy"))
    }

    @Test fun `background target preserves porcelain default and unselected branches`() {
        assertTrue(row().contains("val targetBackground = when { selected && porcelain -> palette.secondaryBg selected -> MaterialTheme.colorScheme.secondaryContainer else -> androidx.compose.ui.graphics.Color.Transparent }"))
    }

    @Test fun `selection background animates only porcelain for 120ms and snaps otherwise`() {
        val row = row()
        assertTrue(row.contains("val animatedBackground by animateColorAsState( targetValue = targetBackground, animationSpec = if (porcelain) tween(durationMillis = 120) else snap(), label = \"drawerSelectionBackground\", )"))
        assertEquals("Only the selection background gets a new animation", 1,
            Regex("animateColorAsState\\(").findAll(row).count())
        assertFalse("Do not write or mirror state during composition", row.contains("mutableStateOf"))
        assertFalse("No effects should change existing row behavior", row.contains("LaunchedEffect"))
    }

    @Test fun `default bypasses in-flight porcelain animation at the painting site`() {
        assertTrue(row().contains(".clip(selectedShape) .background(if (porcelain) animatedBackground else targetBackground) .then("))
    }

    @Test fun `porcelain selection border and stable dot slot remain intact`() {
        val row = row()
        assertTrue(row.contains("if (selected && porcelain) { Modifier.border(0.5.dp, palette.inputBorder, selectedShape) } else Modifier"))
        assertTrue(row.contains("if (porcelain) { Box( modifier = Modifier .size(5.dp) .then( if (selected) Modifier.background( if (palette.isDark) PorcelainColors.tide else PorcelainColors.teal, CircleShape, ) else Modifier,"))
    }
}

package com.openminis.app.ui

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source guards only: these do not compile Compose or replace device/accessibility tests. */
class PorcelainMessagePresentationTest {
    private fun source(path: String) = stripComments(ProductionSources.read(path))
    private fun compact(text: String) = text.replace(Regex("\\s+"), " ").trim()

    // Preserve strings, raw strings and chars; Kotlin block comments can nest.
    private fun stripComments(text: String): String {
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
                    out.append(' ')
                }
                text.startsWith("\"\"\"", i) -> {
                    val end = text.indexOf("\"\"\"", i + 3).let { if (it < 0) text.length else it + 3 }
                    out.append(text, i, end)
                    i = end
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

    private fun header(): String = source("ui/chat/ChatAssistantMessageUI.kt")
        .substringAfter("internal fun AssistantHeader(")
        .substringBefore("internal data class ToolPillActions")

    @Test fun `comment stripping preserves literals and nested comment boundaries`() {
        val literals = "val mime = \"image/*\"; val url = \"https://example.org\"; val quote = '\"'; val escaped = \"\\\"/*kept*/\"; val raw = \"\"\"// kept /* raw */\"\"\""
        val clean = stripComments("$literals // removed\n/* outer /* nested */ removed */ val end = 1")
        assertTrue(clean.startsWith(literals))
        assertFalse(clean.contains("removed"))
        assertFalse(clean.contains("nested"))
        assertTrue(clean.endsWith("val end = 1"))
    }

    @Test fun `porcelain micro label keeps the soul display name and omits the icon`() {
        val text = header()
        assertTrue(text.contains("val porcelain = LocalPorcelainStyle.current"))
        assertTrue(text.contains("SoulStore.cachedMetadata.collectAsState()"))
        assertTrue(text.contains("val displayName = soulMeta.name.ifBlank { com.openminis.app.agent.SoulMetadata.DEFAULT.name }"))
        val micro = compact(text.substringAfter("if (porcelain) {").substringBefore("} else {"))
        assertEquals(compact("""
            Text(
                text = displayName,
                fontSize = 10.sp,
                letterSpacing = 1.5.sp,
                fontWeight = FontWeight.Medium,
                color = ChatColors.secondaryText,
            )
        """), micro)
        assertFalse(text.contains("RIKKAMINIS"))
        assertFalse(text.contains("clearAndSetSemantics"))
    }

    @Test fun `default assistant identity presentation remains the legacy gradient and text`() {
        val legacy = header().substringAfter("if (porcelain) {")
            .substringAfter("} else {").substringBefore("if (actions != null)")
        assertEquals(compact("""
            val sparkleGradient = Brush.linearGradient(
                colors = listOf(SparkleColor1, SparkleColor2),
            )
            Icon(
                imageVector = Icons.Filled.AutoAwesome,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(brush = sparkleGradient, blendMode = BlendMode.SrcIn)
                    },
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = displayName,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        """), compact(legacy))
    }

    @Test fun `message actions remain shared and retain their accessible menu label`() {
        val actions = header().substringAfter("if (actions != null)")
        for (required in listOf(
            "onClick = { menuOpen = true }",
            "contentDescription = stringResource(R.string.message_actions_open)",
            "DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false })",
            "actions.onCopyAll()", "actions.onRegenerate.invoke()",
            "actions.onForkFromHere.invoke()", "actions.onReadAloud.invoke()",
        )) assertTrue(required, actions.contains(required))
        assertFalse(actions.contains("if (porcelain)"))
    }

    @Test fun `thinking foregrounds are solid only for porcelain and the tint remains unchanged`() {
        val thinking = source("ui/chat/ChatAssistantMessageUI.kt")
            .substringAfter("internal fun ThinkingBlock(")
            .substringBefore("private fun ThinkingFullContentDialog(")
        assertTrue(thinking.contains("val porcelain = LocalPorcelainStyle.current"))
        assertTrue(thinking.contains("val thinkingBlue = ChatColors.thinking"))
        for (required in listOf(
            "color = if (porcelain) thinkingBlue else thinkingBlue.copy(alpha = 0.6f)",
            "color = if (porcelain) ChatColors.primaryText else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)",
            "color = if (porcelain) ChatColors.primaryText else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)",
            ".background(thinkingBlue.copy(alpha = 0.06f), RoundedCornerShape(12.dp))",
        )) assertTrue(required, thinking.contains(required))
        assertTrue(thinking.substringAfter("text = charLabel,").substringBefore("Spacer(")
            .contains("color = if (porcelain) thinkingBlue else"))
        assertTrue(thinking.substringAfter("R.string.thinking_truncated_hint,").substringBefore("modifier = Modifier.padding")
            .contains("color = if (porcelain) ChatColors.primaryText else"))
        assertTrue(thinking.substringAfter("text = displayContent,").substringBefore("lineHeight = 19.sp")
            .contains("color = if (porcelain) ChatColors.primaryText else"))
    }

    @Test fun `markdown changes only base metrics and multiplies both by user font scale`() {
        val markdown = source("ui/chat/StreamingMarkdownText.kt")
        assertTrue(markdown.contains("val LocalMarkdownFontScale = compositionLocalOf { 1f }"))
        assertTrue(markdown.contains("private val BaseFontSizeDefault = 16.sp"))
        assertTrue(markdown.contains("private val BaseLineHeightDefault = 24.sp"))
        val base = compact(markdown.substringAfter("private val BaseFontSize: TextUnit")
            .substringBefore("private val InlineCodeCornerRadius"))
        assertEquals(compact("""
            @Composable get() = (if (LocalPorcelainStyle.current) 13.sp else BaseFontSizeDefault) * LocalMarkdownFontScale.current
            private val BaseLineHeight: TextUnit
            @Composable get() = (if (LocalPorcelainStyle.current) 22.75.sp else BaseLineHeightDefault) * LocalMarkdownFontScale.current
        """), base)
        assertEquals(1.75, 22.75 / 13.0, 0.0)
        assertTrue(markdown.contains("fontSize: TextUnit = BaseFontSize"))
        assertTrue(markdown.contains("lineHeight: TextUnit = BaseLineHeight"))
        assertEquals("style branching is limited to the two base metrics", 2,
            Regex("LocalPorcelainStyle\\.current").findAll(markdown).count())
    }
}

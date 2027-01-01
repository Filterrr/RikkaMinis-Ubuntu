package com.openminis.app.ui

import com.openminis.app.ProductionSources
import com.openminis.core.design.PorcelainTokens
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

/** Plain JVM source guards: no Android/Compose stubs and no comment-stripping regex. */
class PorcelainStackPresentationTest {
    private val source = code(ProductionSources.read("ui/chat/SubagentPromptRow.kt"))
    private fun compact(text: String) = text.replace(Regex("\\s+"), " ").trim()
    private fun has(text: String) = assertTrue("Missing: $text", compact(source).contains(compact(text)))

    // Preserve quoted strings (including MIME and URLs); remove only real comments.
    // Nested Kotlin block comments and triple-quoted strings are handled explicitly.
    private fun code(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith("//", i) -> {
                    while (i < text.length && text[i] != '\n') { out.append(' '); i++ }
                }
                text.startsWith("/*", i) -> {
                    var depth = 1
                    out.append("  "); i += 2
                    while (i < text.length && depth > 0) {
                        when {
                            text.startsWith("/*", i) -> { depth++; out.append("  "); i += 2 }
                            text.startsWith("*/", i) -> { depth--; out.append("  "); i += 2 }
                            else -> { out.append(if (text[i] == '\n') '\n' else ' '); i++ }
                        }
                    }
                    require(depth == 0)
                }
                text.startsWith("\"\"\"", i) -> {
                    val end = text.indexOf("\"\"\"", i + 3)
                    require(end >= 0)
                    out.append(text.substring(i, end + 3)); i = end + 3
                }
                text[i] == '"' || text[i] == '\'' -> {
                    val quote = text[i]
                    out.append(text[i++])
                    while (i < text.length) {
                        val c = text[i++]; out.append(c)
                        if (c == '\\' && i < text.length) out.append(text[i++])
                        else if (c == quote) break
                    }
                }
                else -> out.append(text[i++])
            }
        }
        return out.toString()
    }

    private fun section(start: String, end: String): String =
        source.substringAfter(start).substringBefore(end).also { assertTrue(it.isNotBlank()) }

    @Test fun commentScannerPreservesMimeUrlsAndQuotedCommentMarkers() {
        val quoted = "val mime = \"image/*\"; val url = \"https://x\"; val text = \"/* keep */\""
        assertEquals(quoted, code(quoted))
        assertEquals("val x = 1", code("/* outer /* nested */ end */ val x = 1 // end").trim())
        val raw = "val raw = \"\"\"image/* https://x\"\"\""
        assertEquals(raw, code(raw))
    }

    @Test fun porcelainMaterialOwnsRadiusAndPaletteWhileDefaultTokensSurvive() {
        has("if (LocalPorcelainStyle.current) 14.dp else 11.dp")
        has("RoundedCornerShape(topStart = stackCornerRadius, topEnd = stackCornerRadius)")
        has("RoundedCornerShape(bottomStart = stackCornerRadius, bottomEnd = stackCornerRadius)")
        has("RoundedCornerShape(stackCornerRadius)")
        has("if (LocalPorcelainStyle.current) ChatColors.thinking else SubagentAccent")
        has("if (LocalPorcelainStyle.current) ChatColors.success else ToolCheckColor")
        has("if (LocalPorcelainStyle.current) ChatColors.error else ToolErrorColor")
        has("if (LocalPorcelainStyle.current && !ChatColors.isDark)")
        has("ChatColors.primaryText.copy(alpha = 0.12f).compositeOver(ChatColors.success)")
        has("Bucket.COMPLETED -> stackSuccessText")
        has("ChatColors.primaryText.copy(alpha = if (ChatColors.isDark) 0.12f else 0.08f).compositeOver(ChatColors.error)")
        has("Bucket.QUEUED -> if (LocalPorcelainStyle.current) ChatColors.tertiaryText else ChatColors.secondaryText")
        has("Bucket.FAILED -> stackErrorText")
        has("Activity.Failed -> stackErrorText")
        has("counts.anyFailed -> stackError.copy(alpha = 0.35f)")
        has("counts.allClean -> stackSuccess.copy(alpha = 0.30f)")
    }

    @Test fun rowDotReplacesOnlyPorcelainRailAndQueuedNeverBreathes() {
        val row = section("private fun StackRunRow(", "private fun StackStatusDot(")
        assertTrue(compact(row).contains("if (LocalPorcelainStyle.current) { StackStatusDot(tint = status, running = run.isExecuting) } else {"))
        assertTrue(row.contains(".width(3.dp)"))
        assertTrue(row.contains(".height(26.dp)"))
        assertTrue(row.contains(".fillMaxHeight(progress ?: if (run.isActive) 0.08f else 1f)"))
        has("run.isQueued -> ChatColors.tertiaryText")
        has("run.isExecuting -> stackAccent")
        has("run.status == SubagentRunRegistry.RunStatus.SUCCESS -> stackSuccess")
        has("run.status == SubagentRunRegistry.RunStatus.FAILED -> stackError")
        has("run.status == SubagentRunRegistry.RunStatus.TIMED_OUT -> stackError")
        assertFalse(row.contains("running = run.isActive"))
    }

    @Test fun haloIsSixDpCoreThreeDpRingAndFullTwoPointFourSecondCycle() {
        val dot = section("private fun StackStatusDot(", "private fun StackStateGlyph(")
        assertTrue(compact(dot).contains("Box(modifier = Modifier.size(12.dp), contentAlignment = Alignment.Center)"))
        assertTrue(compact(dot).contains("if (running) { val halo = rememberInfiniteTransition"))
        assertTrue(dot.contains("initialValue = 0.14f"))
        assertTrue(dot.contains("targetValue = 0.28f"))
        assertTrue(dot.contains("animation = tween(1200, easing = LinearEasing)"))
        assertTrue(dot.contains("repeatMode = RepeatMode.Reverse"))
        assertTrue(compact(dot).contains(".size(12.dp) .background(tint.copy(alpha = halo.value), CircleShape)"))
        assertTrue(dot.contains("Modifier.size(6.dp).background(tint, CircleShape)"))
        assertEquals(3, (12 - 6) / 2)
        assertFalse(dot.contains("tween(2400"))
    }

    @Test fun collapsedPorcelainUsesSameDotButDefaultKeepsRadarCycle() {
        val glyph = section("private fun StackStateGlyph(", "private fun headerTint(")
        assertTrue(compact(glyph).contains("counts.running > 0 -> if (LocalPorcelainStyle.current) { StackStatusDot(tint = tint, running = true) } else {"))
        assertTrue(glyph.contains("Icons.Default.Radar"))
        assertTrue(glyph.contains("initialValue = 0.55f"))
        assertTrue(glyph.contains("targetValue = 1f"))
        assertTrue(glyph.contains("tween(900, easing = LinearEasing)"))
        assertTrue(glyph.contains("RepeatMode.Reverse"))
        assertTrue(glyph.contains("counts.queued > 0 -> Icon("))
        assertTrue(glyph.contains("Icons.Default.HourglassEmpty"))
        assertTrue(glyph.contains("counts.anyFailed -> Icon("))
        assertTrue(glyph.contains("Icons.Default.Error"))
    }

    @Test fun expansionScrollAndSummaryRemainPresentationInputs() {
        has("var expanded by rememberSaveable(expansionKey) { mutableStateOf(counts.active > 0) }")
        has("onToggle = { expanded = !expanded }")
        assertEquals(1, Regex("expanded\\s*=").findAll(source).count { !source.substring(it.range.first).startsWith("expanded = expanded") })
        has("val counts = SubagentStackSummary.counts(runs)")
        has("val sections = SubagentStackSummary.sections(runs)")
        has(".coerceAtMost(SubagentStackSummary.MAX_VISIBLE_ROWS)")
        has("SubagentStackSummary.EXPANDED_MAX_HEIGHT_DP.dp")
        has(".verticalScroll(rememberScrollState())")
        has("val parts = SubagentStackSummary.parts(counts)")
        has("progress = SubagentStackSummary.aggregateProgress(runs)")
        assertFalse(source.contains("LaunchedEffect"))
    }

    private fun rgb(hex: String): List<Double> = listOf(0, 2, 4).map {
        hex.substring(it, it + 2).toInt(16) / 255.0
    }
    private fun blend(fg: List<Double>, bg: List<Double>, alpha: Double) =
        fg.indices.map { fg[it] * alpha + bg[it] * (1 - alpha) }
    private fun luminance(c: List<Double>) = c.zip(listOf(.2126, .7152, .0722)).sumOf { (v, w) ->
        w * if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
    }
    private fun contrast(fg: List<Double>, bg: List<Double>): Double {
        val a = luminance(fg); val b = luminance(bg)
        return (maxOf(a, b) + .05) / (minOf(a, b) + .05)
    }

    @Test fun actualPaletteStatusTextPassesAaOnRowAndTintedHeaderSurfaces() {
        val palette = code(ProductionSources.read("ui/theme/PorcelainPalette.kt"))
        fun token(name: String): List<Double> {
            val argument = Regex("val $name = Color\\(([^)]+)\\)")
                .find(palette)?.groupValues?.get(1) ?: error("Missing color token $name")
            val literal = Regex("0xFF([0-9A-Fa-f]{6})").matchEntire(argument)?.groupValues?.get(1)
            if (literal != null) return rgb(literal)
            require(argument.startsWith("PorcelainTokens.")) { "Unsupported color token $name: $argument" }
            // Read the canonical compiled Long, including semantic aliases such as moonAuxiliary.
            val field = PorcelainTokens::class.java.getField(argument.substringAfter('.'))
            require(field.type == java.lang.Long.TYPE) { "Non-ARGB shared color token $name" }
            val argb = field.getLong(null)
            require((argb ushr 24) == 0xFFL) { "Status contrast requires an opaque token: $name" }
            return rgb((argb and 0xFFFFFFL).toString(16).padStart(6, '0'))
        }
        fun color(block: String, field: String): List<Double> {
            val value = Regex("\\b$field = ([^,\\n]+)").find(block)?.groupValues?.get(1)
                ?: error("Missing palette field $field")
            return if (value.startsWith("PorcelainColors.")) token(value.substringAfter('.'))
            else rgb(Regex("Color\\(0xFF([0-9A-Fa-f]{6})\\)").find(value)!!.groupValues[1])
        }
        listOf(false, true).forEach { dark ->
            val name = if (dark) "PorcelainDarkPalette" else "PorcelainLightPalette"
            val block = palette.substringAfter("val $name = ChatPalette(").substringBefore("\n)")
            val base = color(block, "background")
            val input = color(block, "inputBg")
            val accent = color(block, "thinking")
            val success = color(block, "success")
            val error = color(block, "error")
            val textSuccess = if (dark) success else blend(color(block, "primaryText"), success, .12)
            val textError = blend(color(block, "primaryText"), error, if (dark) .12 else .08)
            val rowSurface = blend(color(block, "toolCapsuleBg"), base, if (dark) 1.0 else .6)
            val badgeSurface = blend(color(block, "toolBorder"), rowSurface, .35)
            assertTrue("Nested built-in badge dark=$dark",
                contrast(color(block, "tertiaryText"), badgeSurface) >= 4.5)
            val surfaces = listOf(
                base, input, rowSurface,
                blend(accent, base, if (dark) .10 else .06),
                blend(error, base, if (dark) .10 else .05),
                blend(accent, input, if (dark) .10 else .06),
                blend(error, input, if (dark) .10 else .05),
            )
            if (!dark) {
                assertEquals(rgb("2E7A5E"), success)
                // The unmodified green is borderline on a pale, tinted surface.
                assertTrue(contrast(success, token("celadon")) < 4.5)
            }
            surfaces.forEachIndexed { index, bg ->
                listOf(
                    "running" to accent,
                    "success" to textSuccess,
                    "failure" to textError,
                    "queued" to color(block, "tertiaryText"),
                    "auxiliary" to color(block, "tertiaryText"),
                    "primary" to color(block, "primaryText"),
                ).forEach { (label, fg) ->
                    val ratio = contrast(fg, bg)
                    assertTrue("dark=$dark $label surface=$index contrast=$ratio", ratio >= 4.5)
                }
            }
        }
    }
}

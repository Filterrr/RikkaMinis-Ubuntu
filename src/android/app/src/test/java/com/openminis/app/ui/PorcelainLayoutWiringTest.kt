package com.openminis.app.ui

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source wiring guards, not screenshots or a substitute for Compose/device tests. */
class PorcelainLayoutWiringTest {
    private fun source(path: String): String = stripComments(ProductionSources.read(path))

    // Preserve string literals: a MIME wildcard such as "image/*" is not a comment.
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

    @Test fun `comment stripper preserves MIME strings and handles nested comments`() {
        val input = "val mime = \"image/*\" // ignore\n/* outer /* nested */ done */ val url = \"https://example.org\""
        val clean = stripComments(input)
        assertTrue(clean.contains("\"image/*\""))
        assertTrue(clean.contains("\"https://example.org\""))
        assertFalse(clean.contains("ignore"))
        assertFalse(clean.contains("nested"))
    }

    @Test fun `material identity does not depend on interpolated colours`() {
        val theme = source("ui/theme/Theme.kt")
        assertTrue(theme.contains("LocalPorcelainStyle provides porcelain"))
        for (path in listOf("ui/chat/ChatScreen.kt", "ui/chat/ChatUserMessageUI.kt",
            "ui/chat/ChatHistoryDrawer.kt", "ui/settings/SettingsComponents.kt",
            "ui/settings/SettingsScreen.kt", "ui/theme/PorcelainWatermark.kt")) {
            val text = source(path)
            assertTrue(path, text.contains("LocalPorcelainStyle.current"))
            assertFalse(path, Regex("background\\s*==\\s*PorcelainColors").containsMatchIn(text))
        }
    }

    @Test fun `settings main and reusable sections both receive porcelain layout`() {
        for (path in listOf("ui/settings/SettingsScreen.kt", "ui/settings/SettingsComponents.kt")) {
            val text = source(path)
            assertTrue(path, text.contains("FontFamily.Serif"))
            assertTrue(path, text.contains(".border("))
            assertTrue(path, text.contains("0.5.dp"))
            assertTrue(path, text.contains("16.dp"))
        }
        assertTrue(source("ui/settings/SettingsScreen.kt").contains("R.string.settings_preferences_micro_label"))
    }

    @Test fun `chat eyebrow bubble width and composer border are actually wired`() {
        val chat = source("ui/chat/ChatScreen.kt")
        assertTrue(chat.contains("R.string.porcelain_conversation_eyebrow"))
        assertTrue(chat.contains("val composerBorder = ChatColors.inputBorder"))
        assertTrue(chat.contains("color = composerBorder,"))
        val drawBehindStart = chat.indexOf(".drawBehind", chat.indexOf("val composerBorder"))
        val borderStart = chat.indexOf("if (porcelain) Modifier.border(", drawBehindStart)
        val nextPadding = chat.indexOf(".padding(", borderStart)
        assertTrue("draw border outside drawBehind and before content padding",
            drawBehindStart >= 0 && borderStart > drawBehindStart && nextPadding > borderStart)
        assertFalse("do not paint the border behind opaque status content",
            chat.contains("android.graphics.Paint.Style.STROKE"))
        val topBar = chat.substringAfter("val porcelain = LocalPorcelainStyle.current\n            TopAppBar(")
            .substringBefore("bottomBar =")
        org.junit.Assert.assertEquals("no duplicated height argument", 1,
            Regex("expandedHeight\\s*=").findAll(topBar).count())
        assertTrue(topBar.contains("} else 68.dp,"))
        val bubble = source("ui/chat/ChatUserMessageUI.kt")
        assertTrue(bubble.contains("this.maxWidth * if (porcelain) 0.74f else 0.8f"))
        assertTrue(bubble.contains("if (porcelain && !isQueued) Modifier.border("))
    }

    @Test fun `drawer header uses real repository facts and draws its watermark`() {
        val drawer = source("ui/chat/ChatHistoryDrawer.kt")
        assertTrue(drawer.contains("PorcelainWatermark("))
        assertTrue(drawer.contains("width = 128.dp,"))
        assertTrue(drawer.contains("alphaOverride = if (palette.isDark) 0.05f else 0.07f"))
        assertTrue(drawer.contains("R.string.porcelain_drawer_summary"))
        assertTrue(drawer.contains("visibleSessions.maxOfOrNull { it.updatedAt }"))
        assertTrue(drawer.contains("relativeDate(context, latestUpdate)"))
        assertTrue(drawer.contains("if (selected && porcelain)"))
        assertTrue(drawer.contains(".size(5.dp)"))
    }

    @Test fun `compact search is not a clipped material field`() {
        val drawer = source("ui/chat/ChatHistoryDrawer.kt")
        assertTrue(drawer.contains("BasicTextField("))
        assertTrue(drawer.contains(".focusRequester(searchFocus)"))
        assertTrue(drawer.contains(".heightIn(min = 48.dp)"))
        assertFalse(drawer.contains(".height(32.dp)"))
    }

    @Test fun `watermark is original raster with specified rotation`() {
        val watermark = source("ui/theme/PorcelainWatermark.kt")
        assertTrue(watermark.contains("painterResource(R.drawable.porcelain_gull_watermark)"))
        assertTrue(watermark.contains(".rotate(-7f)"))
        assertTrue(watermark.contains("contentDescription = null"))
        assertFalse(watermark.contains("PathParser"))
    }

    @Test fun `send press observes real interactions and scales only active porcelain buttons`() {
        val chat = source("ui/chat/ChatScreen.kt")
        val send = chat.substringAfter("val canActivate = hasContent")
        assertTrue(send.contains("val sendInteraction = remember { MutableInteractionSource() }"))
        assertTrue(send.contains("val sendPressed by sendInteraction.collectIsPressedAsState()"))
        assertTrue(send.contains("targetValue = if (porcelain && canActivate && sendPressed) 0.94f else 1f"))
        assertTrue(send.contains("animationSpec = tween(120)"))
        assertTrue(send.contains("if (porcelain) Modifier.graphicsLayer {"))
        assertTrue(send.contains("scaleX = sendPressScale"))
        assertTrue(send.contains("scaleY = sendPressScale"))
        assertTrue(send.contains("} else Modifier,"))
    }

    @Test fun `send click keeps enabled gate legacy indication and live owner dispatch`() {
        val chat = source("ui/chat/ChatScreen.kt").replace(Regex("\\s+"), " ")
        val send = chat.substringAfter("val canActivate = hasContent")
        assertTrue(send.contains("val sendAction: () -> Unit = { performSendOrEnqueue() }"))
        assertTrue("saved gestures read authoritative text, not the composing frame",
            chat.contains("val performSendOrEnqueue: () -> Unit = { submit(viewModel.inputText.value, null) }"))
        assertTrue("submit still flushes delayed persistence before the production adapter",
            chat.contains("val submit: (String, String?) -> Unit = { raw, menu -> viewModel.flushComposerInputEffects() projectSubmit(raw, menu) }"))
        assertTrue(chat.contains("rememberProjectSubmit(viewModel, sendNow, onMoveToSession)"))
        assertFalse("captured composing text must never be passed back by a saved click",
            send.contains("performSendOrEnqueue(inputText)"))
        assertTrue(send.contains("val sendClickModifier = if (porcelain) { Modifier.clickable( interactionSource = sendInteraction, indication = androidx.compose.foundation.LocalIndication.current, enabled = canActivate, onClick = sendAction, ) } else { Modifier.clickable(enabled = canActivate, onClick = sendAction) }"))
        assertTrue(send.contains(".clip(CircleShape) .then(sendClickModifier)"))
        assertFalse(send.contains("onLongClick"))
    }

    @Test fun `porcelain settings subtitle keeps an eight dp gutter before chevron`() {
        val settings = source("ui/settings/SettingsScreen.kt").substringAfter("private fun SettingsItem(")
            .substringBefore("private fun TokenBudgetSetting(")
            .replace(Regex("\\s+"), " ")
        assertTrue(settings.contains("Column( modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp), )"))
        assertTrue(settings.contains("if (porcelain) Spacer(Modifier.width(8.dp)) Icon("))
        assertTrue(settings.contains("modifier = Modifier.size(20.dp)"))
    }

    @Test fun `surface preference startup and listeners share the porcelain resolver`() {
        val activity = source("MainActivity.kt").replace(Regex("\\s+"), " ")
        val appearance = source("ui/settings/AppearanceScreen.kt").replace(Regex("\\s+"), " ")
        for ((name, text) in listOf("activity" to activity, "appearance" to appearance)) {
            assertTrue(name, text.contains("mutableStateOf(PorcelainStyle.resolve(prefs.getString(KEY_SURFACE_STYLE, null)))"))
            assertTrue(name, text.contains("KEY_SURFACE_STYLE -> surfaceStyle = PorcelainStyle.resolve("))
            org.junit.Assert.assertEquals(name, 2, Regex("PorcelainStyle\\.resolve\\(").findAll(text).count())
            assertFalse(name, text.contains("?: PorcelainStyle.DEFAULT"))
            assertFalse(name, text.contains("getString(KEY_SURFACE_STYLE, PorcelainStyle.DEFAULT)"))
        }
        assertTrue(activity.contains("sp.getString(KEY_SURFACE_STYLE, null),"))
        assertTrue(appearance.contains("prefs.getString(KEY_SURFACE_STYLE, null),"))
        assertTrue(activity.contains("MinisTheme(darkTheme = darkTheme, fontScale = fontScale, surfaceStyle = surfaceStyle)"))
        assertTrue(activity.contains("1 -> false 2 -> true else -> isSystemInDarkTheme()"))
        assertTrue(appearance.contains("prefs.edit().putString(KEY_SURFACE_STYLE, row.value).apply()"))
    }

    @Test fun `theme fallback and surface picker expose porcelain without removing classic`() {
        val theme = source("ui/theme/Theme.kt").replace(Regex("\\s+"), " ")
        assertTrue(theme.contains("surfaceStyle: String? = PorcelainStyle.FALLBACK,"))
        assertTrue(theme.contains("val porcelain = PorcelainStyle.resolve(surfaceStyle) == PorcelainStyle.PORCELAIN"))
        assertTrue(theme.contains("LocalPorcelainStyle provides porcelain"))
        val rows = source("ui/settings/AppearanceScreen.kt")
            .substringAfter("val surfaceRows = listOf(").substringBefore("surfaceRows.forEachIndexed")
        val porcelainIndex = rows.indexOf("PorcelainStyle.PORCELAIN")
        val classicIndex = rows.indexOf("PorcelainStyle.DEFAULT")
        assertTrue("porcelain is first and classic remains", porcelainIndex >= 0 && classicIndex > porcelainIndex)
    }

    @Test fun `every chat colour is mapped into the same 260ms transition`() {
        val palette = source("ui/theme/ChatColors.kt").substringBefore("val LightChatPalette")
        val fields = Regex("val (\\w+): Color").findAll(palette).map { it.groupValues[1] }.toSet()
        val transition = source("ui/theme/PorcelainTransitions.kt")
        val mapped = Regex("(\\w+) = transition.colour\\(\"chat\\.").findAll(transition)
            .map { it.groupValues[1] }.toSet()
        org.junit.Assert.assertEquals(fields, mapped)
        assertTrue(transition.contains("tween(260, easing = FastOutSlowInEasing) else snap()"))
        assertTrue(source("ui/theme/Theme.kt").contains("if (porcelainTransition) animatedPalette else chatPalette"))
    }
}

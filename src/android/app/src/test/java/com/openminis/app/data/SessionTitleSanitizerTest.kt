package com.openminis.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [fix/session-title-garbled] JVM tests for the session title sanitizer.
 * Covers every garbled-title class reported: U+FFFD from a surrogate-split
 * truncation, literal \uXXXX escapes from double-escaped JSON, UTF-8-as-Latin-1
 * mojibake, control/zero-width chars, leaked attachment/system XML, and
 * titles that are just punctuation.
 */
class SessionTitleSanitizerTest {

    // ── surrogate-safe truncation ───────────────────────────────────

    @Test
    fun `truncate never splits a surrogate pair`() {
        // 10 emoji = 20 UTF-16 units; a naive take(5) would leave a lone high
        // surrogate, which renders as U+FFFD.
        val emoji = "😀".repeat(10)
        val out = SessionTitleSanitizer.truncateCodePoints(emoji, 5)
        assertEquals("😀".repeat(4) + "…", out)
        assertEquals(5, out.codePointCount(0, out.length))
        assertFalse(out.contains('\uFFFD'))
    }

    @Test
    fun `truncate output including ellipsis never exceeds limit`() {
        assertEquals("…", SessionTitleSanitizer.truncateCodePoints("abcdef", 1))
        assertEquals("ab…", SessionTitleSanitizer.truncateCodePoints("abcdef", 3))
        assertEquals("abcdef", SessionTitleSanitizer.truncateCodePoints("abcdef", 6))
    }

    @Test
    fun `truncate keeps text within limit untouched`() {
        assertEquals("短标题", SessionTitleSanitizer.truncateCodePoints("短标题", 30))
    }

    // ── U+FFFD / control / invisible chars ──────────────────────────

    @Test
    fun `replacement char is stripped`() {
        assertEquals("修复标题", SessionTitleSanitizer.sanitize("修复标\uFFFD题"))
    }

    @Test
    fun `control and zero width chars are stripped`() {
        val raw = "标题\u0007\u200B\u202E测试\uFEFF"
        val out = SessionTitleSanitizer.sanitize(raw)
        assertEquals("标题测试", out)
    }

    @Test
    fun `blank or punctuation-only titles are rejected`() {
        assertNull(SessionTitleSanitizer.sanitize("   "))
        assertNull(SessionTitleSanitizer.sanitize("...!!!"))
        assertNull(SessionTitleSanitizer.sanitize("\uFFFD\uFFFD"))
    }

    // ── literal unicode escapes from double-escaped JSON ────────────

    @Test
    fun `literal unicode escapes are decoded`() {
        val raw = "\\u4fee\\u590d\\u6807\\u9898"
        assertEquals("修复标题", SessionTitleSanitizer.sanitize(raw))
    }

    @Test
    fun `lone surrogate escape is dropped not emitted`() {
        val raw = "标题\\ud83d"
        val out = SessionTitleSanitizer.sanitize(raw)
        assertEquals("标题", out)
    }

    // ── mojibake ────────────────────────────────────────────────────

    @Test
    fun `utf8 decoded as latin1 is repaired`() {
        // "文件" UTF-8 bytes decoded as ISO-8859-1 → "æ–‡ä»¶"
        val mojibake = "æ–‡ä»¶"
        assertEquals("文件", SessionTitleSanitizer.sanitize(mojibake))
    }

    @Test
    fun `utf8 decoded as windows1252 is repaired`() {
        // "café" UTF-8 bytes decoded as CP1252 → "cafÃ©"
        assertEquals("café", SessionTitleSanitizer.sanitize("cafÃ©"))
    }

    @Test
    fun `normal ascii text is left alone`() {
        assertEquals("Debug Login Issue", SessionTitleSanitizer.sanitize("Debug Login Issue"))
    }

    // ── leaked message XML / markers ────────────────────────────────

    @Test
    fun `attached files xml is stripped`() {
        val raw = "帮我看看这个\n<user-attached-files>\n<file path=\"/tmp/a.png\" size=\"12\"/>\n</user-attached-files>"
        assertEquals("帮我看看这个", SessionTitleSanitizer.sanitize(raw))
    }

    @Test
    fun `system reminder is stripped`() {
        val raw = "分析日志 <system-reminder>Privacy mode is ON</system-reminder> 谢谢"
        assertEquals("分析日志 谢谢", SessionTitleSanitizer.sanitize(raw))
    }

    @Test
    fun `attached image path marker is stripped`() {
        val raw = "[attached image: /var/minis/attachments/uploads/a.png]"
        assertNull(SessionTitleSanitizer.sanitize(raw))
    }

    @Test
    fun `reasoning block is stripped`() {
        val raw = "<think>let me think about the topic</think>网络排查"
        assertEquals("网络排查", SessionTitleSanitizer.sanitize(raw))
    }

    // ── decorations ─────────────────────────────────────────────────

    @Test
    fun `wrapping quotes and markdown are stripped`() {
        assertEquals("My Title", SessionTitleSanitizer.sanitize("\"My Title\""))
        assertEquals("My Title", SessionTitleSanitizer.sanitize("**My Title**"))
        assertEquals("My Title", SessionTitleSanitizer.sanitize("# My Title"))
        assertEquals("My Title", SessionTitleSanitizer.sanitize("Title: My Title"))
    }

    @Test
    fun `newlines collapse into single spaces`() {
        assertEquals("第一行 第二行", SessionTitleSanitizer.sanitize("第一行\n\n第二行"))
    }

    // ── display / fallback helpers ──────────────────────────────────

    @Test
    fun `display falls back when nothing usable remains`() {
        assertEquals("New Chat", SessionTitleSanitizer.display(null, "New Chat"))
        assertEquals("New Chat", SessionTitleSanitizer.display("\uFFFD", "New Chat"))
        assertEquals("干净标题", SessionTitleSanitizer.display(" 干净标题 ", "New Chat"))
    }

    @Test
    fun `fallback title skips attachment-only text`() {
        assertNull(SessionTitleSanitizer.deriveFallbackTitle("[attached image: /tmp/a.png]"))
        assertEquals("帮我看看", SessionTitleSanitizer.deriveFallbackTitle("帮我看看\n<user-attached-files></user-attached-files>"))
    }

    @Test
    fun `fallback title is code-point safe and ellipsized`() {
        val long = "这是一个非常长的标题".repeat(10)
        val out = SessionTitleSanitizer.deriveFallbackTitle(long, maxLength = 10)!!
        assertTrue(out.endsWith("…"))
        assertFalse(out.contains('\uFFFD'))
    }

    @Test
    fun `excerpt strips model-facing xml so the prompt sees user words`() {
        val raw = "用户正文 <user-attached-files><file/></user-attached-files>"
        assertEquals("用户正文", SessionTitleSanitizer.excerpt(raw))
    }

    // ── category ────────────────────────────────────────────────────

    @Test
    fun `category is sanitized and junk rejected`() {
        assertEquals("Code", SessionTitleSanitizer.sanitizeCategory(" Code "))
        assertNull(SessionTitleSanitizer.sanitizeCategory("{\"x\":1}"))
        assertNull(SessionTitleSanitizer.sanitizeCategory(""))
    }
}

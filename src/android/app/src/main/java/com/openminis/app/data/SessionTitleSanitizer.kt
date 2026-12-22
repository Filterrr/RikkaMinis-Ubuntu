package com.openminis.app.data

/**
 * [fix/session-title-garbled] Single source of truth for cleaning a session
 * title before it is persisted, shown, exported or fed to the title prompt.
 *
 * What it removes (all real causes of "乱码 / 不准确标题" seen in the wild):
 *  - U+FFFD replacement chars left behind when a truncation split a surrogate
 *    pair (emoji/CJK-ext title cut mid-codepoint)
 *  - literal `\uXXXX` escapes emitted by a model that double-escaped JSON and
 *    were copied verbatim by the old regex title fallback
 *  - UTF-8-read-as-Latin-1 mojibake (`æ–‡ä»¶` → `文件`, `cafÃ©` → `café`)
 *  - C0/C1 control chars, zero-width joiners, BOM, bidi override chars
 *  - `<system-reminder>`, `<user-attached-files>` XML and `[attached image: …]`
 *    path markers that leaked from the first user message into the title
 *  - surrounding quotes/backticks/markdown prefixes and "Title:" labels
 *
 * Pure JVM: no Android imports, JVM-unit-testable.
 */
object SessionTitleSanitizer {

    const val DEFAULT_MAX_LENGTH: Int = 80
    const val FALLBACK_MAX_LENGTH: Int = 30
    const val PROMPT_EXCERPT_MAX_LENGTH: Int = 200

    private const val ELLIPSIS = "…"

    private val attachedFilesRegex =
        Regex("<user-attached-files>.*?(?:</user-attached-files>|$)", RegexOption.DOT_MATCHES_ALL)
    private val systemReminderRegex =
        Regex("<system-reminder>.*?(?:</system-reminder>|$)", RegexOption.DOT_MATCHES_ALL)
    private val reasoningBlockRegex =
        Regex("<(?:think|thinking|reasoning)>.*?(?:</(?:think|thinking|reasoning)>|$)",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val attachedMarkerRegex =
        Regex("\\[attached (?:image|file|audio|video):[^\\]]*]", RegexOption.IGNORE_CASE)
    private val unicodeEscapeRegex = Regex("\\\\u([0-9a-fA-F]{4})")
    private val whitespaceRegex = Regex("[\\s\\u00A0\\u3000]+")
    private val leadingLabelRegex =
        Regex("^(?:title|session\\s*title|会话标题|标题)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)
    private val leadingHeadingRegex = Regex("^#{1,6}\\s+")
    private val leadingBulletRegex = Regex("^[-*•]\\s+")
    private val wrappingChars = charArrayOf('"', '\'', '`', '*', '_', '“', '”', '‘', '’', '「', '」')

    /** CP1252 0x80..0x9F → Unicode reverse map (what Windows-1252 shows for those bytes). */
    private val cp1252Reverse: Map<Char, Int> = mapOf(
        '€' to 0x80, '‚' to 0x82, 'ƒ' to 0x83, '„' to 0x84, '…' to 0x85, '†' to 0x86,
        '‡' to 0x87, 'ˆ' to 0x88, '‰' to 0x89, 'Š' to 0x8A, '‹' to 0x8B, 'Œ' to 0x8C,
        'Ž' to 0x8E, '‘' to 0x91, '’' to 0x92, '“' to 0x93, '”' to 0x94, '•' to 0x95,
        '–' to 0x96, '—' to 0x97, '˜' to 0x98, '™' to 0x99, 'š' to 0x9A, '›' to 0x9B,
        'œ' to 0x9C, 'ž' to 0x9E, 'Ÿ' to 0x9F,
    )

    /**
     * Clean a title candidate. Returns null when nothing usable remains, so
     * callers can fall back to a localized "New Chat"/"Untitled" label.
     */
    fun sanitize(
        raw: String?,
        maxLength: Int = DEFAULT_MAX_LENGTH,
        ellipsis: Boolean = true,
    ): String? {
        if (raw.isNullOrEmpty()) return null
        var s = raw.replace("\uFEFF", "")
        if (s.isBlank()) return null
        s = reasoningBlockRegex.replace(s, " ")
        s = systemReminderRegex.replace(s, " ")
        s = attachedFilesRegex.replace(s, " ")
        s = attachedMarkerRegex.replace(s, " ")
        s = repairMojibake(s)
        s = decodeLiteralUnicodeEscapes(s)
        s = whitespaceRegex.replace(s, " ").trim()
        s = stripInvisible(s)
        s = stripDecorations(s)
        s = whitespaceRegex.replace(s, " ").trim()
        if (s.isEmpty() || !hasMeaningfulContent(s)) return null
        return truncateCodePoints(s, maxLength, ellipsis)
    }

    /**
     * Sanitized title for UI/export rendering. Rows written before this fix
     * (or restored from an old backup) may already contain garbled bytes, so
     * every display site cleans on read and falls back to the localized label
     * when nothing usable remains.
     */
    fun display(raw: String?, fallback: String): String = sanitize(raw) ?: fallback

    /**
     * Clean a message excerpt for the title-generation prompt. Keeps the full
     * text but strips model-facing XML/markers and invisible junk, so the
     * 200-char budget is spent on what the user actually typed.
     */
    fun excerpt(raw: String?, maxCodePoints: Int = PROMPT_EXCERPT_MAX_LENGTH): String {
        if (raw.isNullOrEmpty()) return ""
        var s = raw.replace("\uFEFF", "")
        s = reasoningBlockRegex.replace(s, " ")
        s = systemReminderRegex.replace(s, " ")
        s = attachedFilesRegex.replace(s, " ")
        s = attachedMarkerRegex.replace(s, " ")
        s = repairMojibake(s)
        s = s.replace("\uFFFD", "")
        s = whitespaceRegex.replace(s, " ").trim()
        s = stripInvisible(s)
        s = whitespaceRegex.replace(s, " ").trim()
        return truncateCodePoints(s, maxCodePoints, ellipsis = false)
    }

    /**
     * Derive a title from the first user message when LLM title generation
     * failed. Returns null for attachment-only / empty messages so the caller
     * can try the next usable user message or leave the default label.
     */
    fun deriveFallbackTitle(
        raw: String?,
        maxLength: Int = FALLBACK_MAX_LENGTH,
    ): String? {
        val cleaned = excerpt(raw, maxCodePoints = 400)
        if (cleaned.isBlank()) return null
        val stripped = stripDecorations(cleaned)
        if (stripped.isBlank() || !hasMeaningfulContent(stripped)) return null
        return truncateCodePoints(stripped, maxLength, ellipsis = true)
    }

    /** Clean a model-provided category label. Case is preserved (UI lowercases). */
    fun sanitizeCategory(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        var s = repairMojibake(raw.replace("\uFEFF", ""))
        s = decodeLiteralUnicodeEscapes(s)
        s = whitespaceRegex.replace(s, " ").trim()
        s = stripInvisible(s)
        s = s.trim(*wrappingChars).trim()
        if (s.isEmpty() || s.length > 32) return null
        if (!s.all { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' }) return null
        return s
    }

    /**
     * Code-point-safe truncation: never splits a surrogate pair (which is
     * what produced U+FFFD "乱码" at the end of long CJK/emoji titles).
     */
    fun truncateCodePoints(
        text: String,
        maxCodePoints: Int,
        ellipsis: Boolean = true,
    ): String {
        if (maxCodePoints <= 0) return ""
        val count = text.codePointCount(0, text.length)
        if (count <= maxCodePoints) return text
        // The ellipsis is part of the output budget, not an extra character.
        // Keep at most maxCodePoints - 1 source code points when truncating.
        val contentLimit = if (ellipsis) (maxCodePoints - 1).coerceAtLeast(0) else maxCodePoints
        val end = text.offsetByCodePoints(0, contentLimit)
        val cut = text.substring(0, end).trimEnd()
        return if (ellipsis) cut + ELLIPSIS else cut
    }

    /** Best-effort reversal of UTF-8 bytes decoded as Latin-1/Windows-1252. */
    internal fun repairMojibake(text: String): String {
        if (text.isEmpty()) return text
        var hasLead = false
        var hasContinuation = false
        for (ch in text) {
            val code = ch.code
            if (code in 0xC2..0xF4) hasLead = true
            if (code in 0x80..0xBF) hasContinuation = true
            val mapped = cp1252Reverse[ch]
            if (mapped != null) {
                if (mapped in 0xC2..0xF4) hasLead = true
                if (mapped in 0x80..0xBF) hasContinuation = true
            }
        }
        if (!hasLead || !hasContinuation) return text
        val bytes = ByteArray(text.length)
        for (i in text.indices) {
            val ch = text[i]
            val code = ch.code
            val b = when {
                code <= 0xFF -> code
                else -> cp1252Reverse[ch] ?: return text
            }
            bytes[i] = b.toByte()
        }
        return try {
            val decoded = String(bytes, Charsets.UTF_8)
            if (decoded.contains('\uFFFD') || decoded == text) text else decoded
        } catch (_: Exception) {
            text
        }
    }

    private fun decodeLiteralUnicodeEscapes(text: String): String {
        if (!text.contains("\\u")) return text
        val matches = unicodeEscapeRegex.findAll(text).toList()
        if (matches.isEmpty()) return text
        val sb = StringBuilder(text.length)
        var cursor = 0
        var i = 0
        while (i < matches.size) {
            val m = matches[i]
            sb.append(text, cursor, m.range.first)
            val code = m.groupValues[1].toInt(16)
            if (code in 0xD800..0xDBFF && i + 1 < matches.size) {
                // High surrogate: pair with the immediately following low
                // surrogate escape when it is adjacent and in range.
                val next = matches[i + 1]
                val low = next.groupValues[1].toInt(16)
                if (next.range.first == m.range.last + 1 && low in 0xDC00..0xDFFF) {
                    sb.appendCodePoint(Character.toCodePoint(code.toChar(), low.toChar()))
                    cursor = next.range.last + 1
                    i += 2
                    continue
                }
            }
            // Lone surrogate escape can't be represented as a CharSequence and
            // would render as U+FFFD — drop it instead of keeping the literal.
            if (code !in 0xD800..0xDFFF) sb.appendCodePoint(code)
            cursor = m.range.last + 1
            i++
        }
        sb.append(text, cursor, text.length)
        return sb.toString()
    }

    private fun stripInvisible(text: String): String {
        if (text.isEmpty()) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!isInvisibleCodePoint(cp)) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    private fun isInvisibleCodePoint(cp: Int): Boolean {
        if (cp == '\uFFFD'.code) return true
        if (cp < 0x20) return true
        if (cp in 0x7F..0x9F) return true
        if (cp == 0x00AD) return true
        if (cp == 0xFEFF) return true
        if (cp in 0x200B..0x200F) return true
        if (cp in 0x202A..0x202E) return true
        if (cp in 0x2060..0x2064) return true
        if (cp in 0x2066..0x2069) return true
        return false
    }

    private fun stripDecorations(input: String): String {
        var s = input.trim()
        s = leadingLabelRegex.replace(s, "")
        s = stripWrapping(s)
        s = leadingHeadingRegex.replace(s, "")
        s = leadingBulletRegex.replace(s, "")
        s = stripWrapping(s)
        return s
    }

    /**
     * Remove a MATCHED pair of wrapping quotes/markdown markers (`"Title"`,
     * `**Title**`, `「标题」`). Only a pair is removed — trimming every
     * trailing quote would turn `Say "hi"` into `Say "hi`.
     */
    private fun stripWrapping(input: String): String {
        var s = input.trim()
        while (s.length >= 2) {
            val first = s.first()
            val last = s.last()
            val matched = when {
                first == last && first in wrappingChars -> true
                first == '“' && last == '”' -> true
                first == '‘' && last == '’' -> true
                first == '「' && last == '」' -> true
                first == '『' && last == '』' -> true
                (first == '*' || first == '_') && last == first && s.length > 2 -> true
                else -> false
            }
            if (!matched) break
            s = s.substring(1, s.length - 1).trim()
        }
        return s
    }

    private fun hasMeaningfulContent(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) return true
            if (Character.getType(cp) == Character.OTHER_SYMBOL.toInt()) return true
            if (cp >= 0x1F000) return true
            i += Character.charCount(cp)
        }
        return false
    }
}

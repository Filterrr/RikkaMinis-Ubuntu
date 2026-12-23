package com.openminis.app.tools

/**
 * Minimal HTML → readable text for the web_fetch tool. Pure JVM (no jsoup —
 * avoids a new dependency); good enough for article pages and search results.
 */
object HtmlText {

    private val TITLE = Regex("(?is)<title\\b[^>]*>(.*?)</title\\s*>")
    private val HIDDEN = setOf("script", "style", "noscript", "template")
    private val BLOCK_END = Regex("(?i)</(p|div|li|tr|h[1-6]|section|article|header|footer|blockquote|pre|table|ul|ol)\\s*>")
    private val BR = Regex("(?i)<br\\s*/?>")
    private val TAG = Regex("(?s)<[^>]+>")
    private val ENTITY = Regex("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);")
    private val SPACES = Regex("[ \\t\\x0B\\f\\r]+")
    private val NEWLINES = Regex("\\n\\s*\\n\\s*\\n+")

    /** Remove hidden content before either title extraction or tag stripping.
     * A truncated comment/hidden element consumes the remaining input. Script
     * and style are raw text: apparent tags in their contents are not markup.
     */
    private fun visibleHtml(html: String): String {
        val out = StringBuilder(html.length)
        val hidden = ArrayList<String>()
        var pos = 0
        while (pos < html.length) {
            val rawTag = hidden.lastOrNull()?.takeIf { it != "template" }
            val start = if (rawTag != null) html.indexOf("</$rawTag", pos, ignoreCase = true)
                else html.indexOf('<', pos)
            if (start < 0) {
                if (hidden.isEmpty()) out.append(html, pos, html.length)
                break
            }
            if (hidden.isEmpty()) out.append(html, pos, start)
            if (rawTag == null && html.startsWith("<!--", start)) {
                val end = html.indexOf("-->", start + 4)
                if (end < 0) break
                if (hidden.isEmpty()) out.append(' ')
                pos = end + 3
                continue
            }
            var nameStart = start + 1
            val closing = html.getOrNull(nameStart) == '/'
            if (closing) nameStart++
            var nameEnd = nameStart
            while (nameEnd < html.length && html[nameEnd].isLetterOrDigit()) nameEnd++
            // Do not mistake </scripture> or <script-extra> for a hidden tag.
            val boundary = html.getOrNull(nameEnd)
            val valid = nameEnd > nameStart && (boundary == null || boundary.isWhitespace() || boundary == '>' || boundary == '/')
            if (!valid) {
                if (hidden.isEmpty()) out.append('<')
                pos = start + 1
                continue
            }
            val name = html.substring(nameStart, nameEnd).lowercase()
            var end = nameEnd
            var quote: Char? = null
            while (end < html.length) {
                val ch = html[end]
                if (quote != null) {
                    if (ch == quote) quote = null
                } else if (ch == '\'' || ch == '"') quote = ch
                else if (ch == '>') break
                end++
            }
            if (end == html.length) break // Incomplete markup is not readable text.
            if (name in HIDDEN) {
                if (!closing) {
                    hidden.add(name)
                } else if (hidden.lastOrNull() == name) {
                    hidden.removeAt(hidden.lastIndex)
                }
                if (hidden.isEmpty()) out.append(' ')
            } else if (hidden.isEmpty()) {
                out.append(html, start, end + 1)
            }
            pos = end + 1
        }
        return out.toString()
    }

    fun title(html: String): String =
        TITLE.find(visibleHtml(html))?.groupValues?.get(1)?.let { decodeEntities(it).trim() }.orEmpty()

    /** Strip tags/scripts and collapse whitespace into readable paragraphs. */
    fun strip(html: String): String {
        var s = visibleHtml(html)
        s = BR.replace(s, "\n")
        s = BLOCK_END.replace(s, "\n")
        s = TAG.replace(s, " ")
        s = decodeEntities(s)
        // Normalise line-by-line: trim, collapse runs of spaces.
        val out = StringBuilder(s.length)
        for (raw in s.split('\n')) {
            val line = SPACES.replace(raw, " ").trim()
            if (line.isEmpty()) {
                if (out.isNotEmpty() && !out.endsWith("\n\n")) out.append('\n')
            } else {
                out.append(line).append('\n')
            }
        }
        return NEWLINES.replace(out.toString(), "\n\n").trim()
    }

    fun decodeEntities(s: String): String = ENTITY.replace(s) { m ->
        val body = m.groupValues[1]
        when {
            body.startsWith("#x", ignoreCase = true) ->
                body.substring(2).toIntOrNull(16)?.let { safeChar(it) } ?: m.value
            body.startsWith("#") ->
                body.substring(1).toIntOrNull()?.let { safeChar(it) } ?: m.value
            else -> when (body.lowercase()) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                "mdash" -> "—"
                "ndash" -> "–"
                "hellip" -> "…"
                "copy" -> "©"
                "reg" -> "®"
                "trade" -> "™"
                else -> m.value
            }
        }
    }

    private fun safeChar(cp: Int): String? =
        if (cp in 0..0x10FFFF && !(cp in 0xD800..0xDFFF)) String(Character.toChars(cp)) else null
}

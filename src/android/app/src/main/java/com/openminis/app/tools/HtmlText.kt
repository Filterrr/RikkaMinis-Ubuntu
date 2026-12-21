package com.openminis.app.tools

/**
 * Minimal HTML → readable text for the web_fetch tool. Pure JVM (no jsoup —
 * avoids a new dependency); good enough for article pages and search results.
 */
object HtmlText {

    private val SCRIPT = Regex("(?is)<(script|style|noscript|template)\\b[^>]*>.*?</\\1\\s*>")
    private val COMMENT = Regex("(?s)<!--.*?-->")
    private val TITLE = Regex("(?is)<title[^>]*>(.*?)</title\\s*>")
    private val BLOCK_END = Regex("(?i)</(p|div|li|tr|h[1-6]|section|article|header|footer|blockquote|pre|table|ul|ol)\\s*>")
    private val BR = Regex("(?i)<br\\s*/?>")
    private val TAG = Regex("(?s)<[^>]+>")
    private val ENTITY = Regex("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);")
    private val SPACES = Regex("[ \\t\\x0B\\f\\r]+")
    private val NEWLINES = Regex("\\n\\s*\\n\\s*\\n+")

    fun title(html: String): String =
        TITLE.find(html)?.groupValues?.get(1)?.let { decodeEntities(it).trim() }.orEmpty()

    /** Strip tags/scripts and collapse whitespace into readable paragraphs. */
    fun strip(html: String): String {
        var s = html
        s = COMMENT.replace(s, " ")
        s = SCRIPT.replace(s, " ")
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

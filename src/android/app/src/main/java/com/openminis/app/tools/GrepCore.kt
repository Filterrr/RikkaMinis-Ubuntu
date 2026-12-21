package com.openminis.app.tools

import com.google.re2j.Pattern

/**
 * Pure line-scanning core for grep_search. RE2J (linear-time, no
 * catastrophic backtracking) because the pattern comes from the model.
 * No Android, no IO.
 */
object GrepCore {

    data class Match(val line: Int, val text: String)

    /** Compile the model-supplied pattern; null = invalid regex. */
    fun compile(pattern: String, caseSensitive: Boolean = true): Pattern? = try {
        val opts = if (caseSensitive) 0 else Pattern.CASE_INSENSITIVE
        Pattern.compile(pattern, opts)
    } catch (_: Exception) {
        null
    }

    /**
     * Scan [content] line by line. Stops after [maxMatches]. Returns the
     * matches plus whether the cap was hit.
     */
    fun scan(
        content: String,
        pattern: Pattern,
        maxMatches: Int,
        contextLines: Int = 0,
    ): Pair<List<String>, Boolean> {
        if (maxMatches <= 0) return emptyList<String>() to false
        val lines = content.split('\n')
        val out = ArrayList<String>()
        var hitCap = false
        for (idx in lines.indices) {
            if (pattern.matcher(lines[idx]).find()) {
                if (out.size >= maxMatches) {
                    hitCap = true
                    break
                }
                if (contextLines > 0) {
                    val from = (idx - contextLines).coerceAtLeast(0)
                    val to = (idx + contextLines).coerceAtMost(lines.lastIndex)
                    for (j in from..to) {
                        val marker = if (j == idx) ":" else "-"
                        out.add("${j + 1}$marker ${lines[j].trimEnd()}")
                    }
                } else {
                    out.add("${idx + 1}: ${lines[idx].trimEnd()}")
                }
            }
        }
        return out to hitCap
    }

    /** Cheap binary sniff: a NUL byte in the first 8 KB means "don't grep". */
    fun looksBinary(bytes: ByteArray, sniff: Int = 8192): Boolean {
        val limit = minOf(bytes.size, sniff)
        for (i in 0 until limit) if (bytes[i] == 0.toByte()) return true
        return false
    }
}

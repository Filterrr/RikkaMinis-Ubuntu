package com.openminis.app.tools

/**
 * Pure glob matching for the file_glob tool. No Android, no IO — JVM tests
 * compile this file directly.
 *
 * Semantics (kept deliberately small, like .gitignore-lite):
 *  - `*` matches any run of characters EXCEPT `/`
 *  - `?` matches one character except `/`
 *  - `**` matches across directories (`a/**/b` also matches `a/b`)
 *  - `{a,b}` alternation
 *  - a pattern WITHOUT a slash is matched against the file NAME only
 *  - a pattern WITH a slash is matched against the path relative to the base
 */
object GlobCore {

    /** True when the pattern is anchored to the path (contains a slash). */
    fun matchesPathOnly(pattern: String): Boolean = pattern.contains('/')

    /** Convert a glob to a regex string (anchored). Exposed for tests. */
    fun toRegex(pattern: String): String = "^" + toRegexBody(pattern) + "$"

    /** Unanchored regex body — braces recurse through here so `{*.kt,*.md}` works. */
    private fun toRegexBody(pattern: String): String {
        val sb = StringBuilder()
        var i = 0
        val n = pattern.length
        while (i < n) {
            val c = pattern[i]
            when (c) {
                '*' -> {
                    if (i + 1 < n && pattern[i + 1] == '*') {
                        // `**` — allow zero or more path segments
                        if (i + 2 < n && pattern[i + 2] == '/') {
                            sb.append("(?:.*/)?")
                            i += 3
                            continue
                        }
                        sb.append(".*")
                        i += 2
                        continue
                    }
                    sb.append("[^/]*")
                }
                '?' -> sb.append("[^/]")
                '{' -> {
                    val close = pattern.indexOf('}', i)
                    if (close > i) {
                        val alts = pattern.substring(i + 1, close).split(',')
                        sb.append("(?:")
                        alts.forEachIndexed { idx, alt ->
                            if (idx > 0) sb.append('|')
                            sb.append(toRegexBody(alt))
                        }
                        sb.append(')')
                        i = close
                    } else sb.append("\\{")
                }
                else -> sb.append(Regex.escape(c.toString()))
            }
            i++
        }
        return sb.toString()
    }

    /**
     * A glob compiled once and matched many times — the tools walk thousands
     * of files, and recompiling the regex per path was pure waste.
     */
    class Compiled(pattern: String) {
        private val pathOnly = matchesPathOnly(pattern)
        private val regex = Regex(toRegex(pattern))

        fun matches(relPath: String): Boolean {
            val normalized = relPath.trimStart('/')
            val target = if (pathOnly) normalized else normalized.substringAfterLast('/')
            return regex.matches(target)
        }
    }

    fun compile(pattern: String): Compiled = Compiled(pattern)

    /**
     * Does [relPath] (slash-separated, relative to the search root) match
     * [pattern]? A slash-free pattern is matched against the basename only,
     * so `*.kt` finds `src/deep/Main.kt`.
     */
    fun matches(pattern: String, relPath: String): Boolean = compile(pattern).matches(relPath)

    /** Quick case-insensitive check for a pattern that matches everything. */
    fun isMatchAll(pattern: String): Boolean = pattern.isEmpty() || pattern == "*" || pattern == "**" || pattern == "**/*"
}

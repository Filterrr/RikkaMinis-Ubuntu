package com.openminis.app.agent

/**
 * [PAR-261116-02] Raw-text editing of SOUL.md (the memory directory's file
 * editor and the Settings → Memory viewer) must not destroy the user-profile
 * frontmatter lines that Settings → Soul and minis-config own.
 *
 * The profile is six lines inside the `---` frontmatter block:
 *
 *     user_name: "Mia"          user_name_at: 1794650000123
 *     user_call: "Mi"           user_call_at: 1794650000456
 *     user_icon: "SOUL.user.icon.png"   user_icon_at: 1794650000789
 *
 * [hidden] strips them before a raw editor sees the text, [restored] puts the
 * ones that are on disk back at the end of the frontmatter when the edited
 * text is saved. Lines the user typed for the same keys are dropped in favour
 * of the stored ones — the profile is changed in Settings → Soul or through
 * minis-config, where each change gets its timestamp.
 *
 * Pure: no file, no clock, no Android class — testable on a plain JVM.
 */
object SoulRawEdit {
    private val PROFILE_KEYS: Set<String> = setOf(
        "user_name", "user_name_at",
        "user_call", "user_call_at",
        "user_icon", "user_icon_at",
    )

    private fun keyOf(line: String): String? {
        val colon = line.indexOf(':')
        if (colon <= 0) return null
        return line.substring(0, colon).trim().lowercase()
    }

    /** Index of the opening and the closing `---`, or null without a frontmatter block. */
    private fun fence(lines: List<String>): Pair<Int, Int>? {
        val open = lines.indexOfFirst { it.isNotBlank() }
        if (open < 0 || lines[open].trim() != "---") return null
        val close = (open + 1 until lines.size).firstOrNull { lines[it].trim() == "---" } ?: return null
        return open to close
    }

    private fun isProfileLine(line: String) = keyOf(line.trim()) in PROFILE_KEYS

    /** [text] without the profile's lines. Unchanged when it has none. */
    fun hidden(text: String): String {
        val lines = text.split("\n")
        val (open, close) = fence(lines) ?: return text
        val kept = lines.filterIndexed { i, line -> !(i in (open + 1) until close && isProfileLine(line)) }
        return if (kept.size == lines.size) text else kept.joinToString("\n")
    }

    /** The profile's lines of [text], as written. */
    internal fun profileLines(text: String): List<String> {
        val lines = text.split("\n")
        val (open, close) = fence(lines) ?: return emptyList()
        return lines.subList(open + 1, close).filter(::isProfileLine)
    }

    /**
     * [edited] as it is saved: with the profile lines [onDisk] holds now, at
     * the end of the frontmatter. Lines the user typed for the same keys are
     * dropped in favour of the stored ones.
     */
    fun restored(edited: String, onDisk: String): String {
        val keep = profileLines(onDisk)
        val clean = hidden(edited)
        if (keep.isEmpty()) return clean
        val lines = clean.split("\n").toMutableList()
        val fence = fence(lines)
        if (fence == null) {
            return "---\n" + keep.joinToString("\n") + "\n---\n\n" + clean.trimStart('\n', '\r')
        }
        lines.addAll(fence.second, keep)
        return lines.joinToString("\n")
    }
}

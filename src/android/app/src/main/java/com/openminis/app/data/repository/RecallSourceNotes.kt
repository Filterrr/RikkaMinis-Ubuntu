package com.openminis.app.data.repository

import java.text.Normalizer

/** Closed, non-answer ancillary fields. This is NOT a free-form note classifier.
 * Recognized text can lose a broad substring-based veto for an unrelated typed
 * question; it never gains proof or display rights. Original record lifecycle,
 * external withdrawal predicates and date checks still inspect the full source. */
internal object RecallSourceNotes {
    private const val STATE = "未定|待确认|尚未确定|暂未确定"
    private const val FIELD = "装订方式|排版样式|包装方案"
    private const val ACTION = "请(?:核对|确认|检查)"
    private const val ITEM = "包装事项|装订事项|排版事项"
    private val label = Regex("^(?:(?:备注|附记|便笺)\\s*:\\s*|([\\p{IsHan}]{2,12})便笺\\s*:?\\s*)")
    private val fieldState = Regex("(?:$ACTION)?($FIELD)(?:$STATE)")
    private val checks = Regex("(?:$ACTION(?:$STATE)(?:$ITEM))+")
    private val boundary = Regex("(?<=[。.!！?？;；])|\\r?\\n")
    private val whitespace = Regex("\\s+")
    private val domains = listOf("装订", "排版", "包装")

    private fun normalize(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)

    private fun nonAnswer(text: String, query: String): Boolean {
        val body = normalize(text.trim()).trimEnd('。', '.', '!', '！', '?', '？', ';', '；').trimEnd()
        val prefix = label.find(body) ?: return false
        val payload = body.substring(prefix.range.last + 1)
        if (!fieldState.matches(payload) && !checks.matches(payload)) return false
        // No exemption when the note's declared domain or literal owner is part
        // of the requested identity. Missing scope never means unrelated scope.
        val request = normalize(query).replace(whitespace, "")
        if (domains.any { it in payload && it in request }) return false
        val owner = prefix.groupValues[1]
        if (owner.isNotEmpty() && (owner in request || owner.windowed(2).any { it in request })) return false
        return true
    }

    /** Only the broad query-frame eligibility check may consume this view. It
     * retains every unknown segment verbatim; it cannot erase a record control,
     * answer qualifier, instruction, quantity, arbitrary tail or date field. */
    fun eligibility(original: String, query: String): String {
        val result = StringBuilder(original.length)
        var from = 0
        for (split in boundary.findAll(original)) {
            val until = split.range.first
            val segment = original.substring(from, until)
            if (!nonAnswer(segment, query)) result.append(segment)
            // Preserve original separators and line endings exactly. Changing
            // an unknown segment's line structure can defeat statusOnly().
            if (split.value.isNotEmpty()) result.append(split.value)
            from = split.range.last + 1
        }
        val tail = original.substring(from)
        if (!nonAnswer(tail, query)) result.append(tail)
        return result.toString()
    }
}

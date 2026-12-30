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
    // A single explicit owner + 的 + one typed attribute + one closed unknown
    // status. No quantities, instructions, conjunctions or arbitrary tails.
    private val unknownAttribute = Regex("([\\p{IsHan}a-zA-Z0-9][\\p{IsHan}a-zA-Z0-9_-]{1,63})的(?:厚度|长度|宽度|高度|深度|重量|容量|功率|电压|电流)(?:尚未记录|暂未记录|未记录|尚未确定|暂未确定|未确定|尚未确认|暂未确认|未确认|待确认|未定)")
    private val ambiguousOwner = Regex("^(?:其|它|他|她|这|那|该|本|此|上述|以上|前述|另|其他|全部|所有|未知|不明|某|对方|同一)|记录|数据|数值|和|与|及|或|以及|并且")
    private val genericOwners = setOf("设备", "仪器", "物品", "商品", "对象", "电池", "主机", "探针", "量规")

    private fun distinctUnknown(body: String, query: String): Boolean {
        val owner = unknownAttribute.matchEntire(body)?.groupValues?.get(1) ?: return false
        if (owner in genericOwners || ambiguousOwner.containsMatchIn(owner)) return false
        val subject = RecallRelation.forQuery(normalize(query))?.subject ?: return false
        // Compare both sides in the same identity space. The query can already
        // be lowercase even when the source names the same owner in capitals.
        val ownerKey = owner.lowercase(java.util.Locale.ROOT)
        val subjectKey = subject.lowercase(java.util.Locale.ROOT)
        // Partial shared identity is ambiguous, not an independently named owner.
        return ownerKey !in subjectKey && subjectKey !in ownerKey && ownerKey.windowed(2).none { it in subjectKey }
    }

    private fun normalize(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)

    private fun nonAnswer(text: String, query: String): Boolean {
        val body = normalize(text.trim()).trimEnd('。', '.', '!', '！', '?', '？', ';', '；').trimEnd()
        if (distinctUnknown(body, query)) return true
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

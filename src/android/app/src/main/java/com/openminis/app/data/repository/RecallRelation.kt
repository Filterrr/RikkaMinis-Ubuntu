package com.openminis.app.data.repository

/**
 * Bounded explicit subject–property–quantity grammar, not general NLU.
 * The subject is a literal whole phrase (including codes / quoted names).
 * A witness is one complete local assertion; no token bags, inheritance or joins.
 * Matching operates on the caller's NFKC scoring copy; display stays source-only.
 */
internal class RecallRelation private constructor(
    val subject: String,
    private val field: Field,
) {
    internal data class Field(val names: String, val ask: String, val units: String)
    data class Witness(val value: String, val letters: Set<Char>)

    companion object {
        private const val NUMBER = "(?:[0-9]+(?:\\.[0-9]+)?|[零〇一二两三四五六七八九十百千万半]+)"
        private val fields = listOf(
            Field("厚度", "多厚", "毫米|厘米|米|mm|cm|m"),
            Field("长度", "多长", "毫米|厘米|千米|公里|米|mm|cm|km|m"),
            Field("宽度", "多宽", "毫米|厘米|米|mm|cm|m"),
            Field("高度", "多高", "毫米|厘米|米|mm|cm|m"),
            Field("深度", "多深", "毫米|厘米|米|mm|cm|m"),
            Field("重量", "多重", "千克|公斤|毫克|克|吨|斤|kg|mg|g"),
            Field("容量", "", "毫升|升|ml|l"),
            Field("功率", "", "千瓦|毫瓦|瓦特|瓦|kw|mw|w"),
            Field("电压", "", "千伏|毫伏|伏特|伏|kv|mv|v"),
            Field("电流", "", "毫安|安培|安|ma|a"),
        )
        private val badSubject = Regex("[，,；;。！？?\\n\\r]|什么|多少|多久|哪|^(?:其|它|这个|那个|他们|它们)$")
        private val generic = setOf("电池", "主机", "物品", "商品", "设备", "长度", "宽度", "厚度", "容量", "功率", "电压", "电流")
        fun forQuery(query: String): RecallRelation? {
            if (query.length !in 4..96) return null
            val q = query.removePrefix("请问").trim().trimEnd('?', '？')
            for (field in fields) {
                val suffix = "(?:的)?(?:${field.names})(?:是|为)?(?:多少|几)(?:${field.units})?"
                val shape = if (field.ask.isEmpty()) suffix else "(?:$suffix|${field.ask})"
                val m = Regex("^(.{2,64}?)$shape$").matchEntire(q) ?: continue
                val subject = m.groupValues[1].trim().trimEnd('的').trim()
                if (subject.length < 2 || subject in generic || badSubject.containsMatchIn(subject)) return null
                // Measures per area, coordinated scopes and multi-token model
                // descriptions keep their established dedicated proof path.
                if (Regex("每|各自|分别|对照|对比|比较|和|与|跟|型\\s|\\b[a-z0-9][a-z0-9_.+:/-]*\\s+[a-z0-9][a-z0-9_.+:/-]*\\b", RegexOption.IGNORE_CASE)
                        .containsMatchIn(subject)) return null
                // A compound component property is deliberately outside this grammar.
                // Never reinterpret 电池容量 as the volume of an item called 电池.
                if (field.names == "容量" && Regex("电池|电源").containsMatchIn(subject)) return null
                return RecallRelation(subject, field)
            }
            return null
        }
    }

    private val amount = "($NUMBER\\s*(?:${field.units}))"
    private val name = Regex.escape(subject)
    private val property = "(?:${field.names})"
    private val forward = Regex("^(?:[-*+]\\s+)?(?:当前|现行|现在|目前)?$name\\s*(?:的)?$property\\s*(?:为|是|[:：])?\\s*$amount[。.!！]?$", RegexOption.IGNORE_CASE)
    private val reverse = Regex("^(?:[-*+]\\s+)?$property\\s*(?:为|是|[:：])?\\s*${amount}的$name[。.!！]?$", RegexOption.IGNORE_CASE)

    fun inspect(assertion: String): Witness? {
        if ('\n' in assertion || '\r' in assertion) return null
        val match = forward.matchEntire(assertion.trim()) ?: reverse.matchEntire(assertion.trim()) ?: return null
        return Witness(match.groupValues[1].replace(Regex("\\s+"), "").lowercase(),
            (subject + field.names).toSet())
    }
}

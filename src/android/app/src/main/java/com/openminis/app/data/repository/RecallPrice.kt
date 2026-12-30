package com.openminis.app.data.repository

/** Dedicated literal price proof, including short/repeated-character names.
 * Never infer price from weight, a neighbour, an accessory or a unit rate. */
internal class RecallPrice private constructor(val subject: String, private val property: String) {
    companion object {
        // A malformed monetary field is not permission to use loose lexical
        // fallback. This is rejection, not repeated-character auto-correction.
        fun rejectsQuestion(query: String): Boolean =
            Regex("(?:价格格+|售价价格|单价格)(?:是|为|要)?(?:多少|几元|多少钱)").containsMatchIn(query)

        fun forQuery(query: String): RecallPrice? {
            if (query.length !in 5..96) return null
            val q = query.removePrefix("请问").trim().trimEnd('?', '？')
            val match = Regex("^(.{2,64}?)(?:的)?(价格|售价|票价|单价|租金|房价|费用)?(?:是|为|要)?(?:多少钱|多少元|几元|多少)$").matchEntire(q) ?: return null
            val subject = match.groupValues[1].trim().trimEnd('的').trim()
            if (subject.length < 2 || Regex("[，,；;。！？?\\n\\r]|什么|多少|哪|每|分别|各自|比较|对比|和|与|跟").containsMatchIn(subject)) return null
            val property = match.groupValues[2]
            // Bare 多少 isn't a monetary question without an explicit property.
            if (property.isEmpty() && !Regex("多少钱|多少元|几元").containsMatchIn(q)) return null
            return RecallPrice(subject, property)
        }
    }

    // Explicit price fields and bare whole-subject money questions use ONLY
    // literal proof, including institutional names. Legacy possessive/scope
    // paraphrases remain on the established grounded recall path.
    val strict: Boolean = property in setOf("价格", "售价", "单价") ||
        property.isEmpty() && !subject.contains("的")
    private val name = Regex.escape(subject)
    private val field = if (property.isEmpty()) "(?:价格|售价|票价|单价|租金|房价|费用)" else Regex.escape(property)
    private val number = "(?:[0-9]+(?:\\.[0-9]+)?|[零〇一二两三四五六七八九十百千万亿半]+)"
    private val amount = "($number\\s*(?:万元|元|块钱|块|角)|免费)"
    private val forward = Regex("^(?:[-*+]\\s+)?(?:当前|现行|现在|目前)?$name\\s*(?:的)?(?:$field\\s*(?:为|是|[:：])?|售价|售|卖|为|是|要)\\s*$amount[。.!！]?$")

    /** A literal subject immediately extended into another item cannot use the
     * fallback path. Keep unrelated legacy paraphrases on their original path. */
    fun contradicts(assertion: String): Boolean {
        val text = assertion.trim().removePrefix("当前").removePrefix("现行")
        if (text.startsWith(subject)) {
            val tail = text.removePrefix(subject).trimStart().removePrefix("的")
            if (Regex("^(?:包装盒|配件|备用|乙|甲|丙|新版|旧版)").containsMatchIn(tail)) return true
        }
        return Regex("(?:元|块|角)\\s*(?:[/／]|每|一(?:件|个|张|套|千克|公斤|平方米|米))|每(?:件|个|张|套|千克|公斤|平方米|米)\\s*$number\\s*(?:元|块|角)").containsMatchIn(text)
    }

    fun inspect(assertion: String): RecallRelation.Witness? {
        val match = forward.matchEntire(assertion.trim()) ?: return null
        return RecallRelation.Witness(match.groupValues[1].replace(Regex("\\s+"), ""),
            (subject + property).toSet())
    }
}

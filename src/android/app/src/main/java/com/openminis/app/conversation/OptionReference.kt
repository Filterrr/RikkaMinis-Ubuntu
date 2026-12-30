package com.openminis.app.conversation

/** Narrow, local guard for bare ordinal choices, not a general intent classifier. */
internal object OptionReference {
    private val chinese = Regex("(?:请)?(?:那就|就)?(?:选|选择|用|采用|执行|按|走)(?:用)?\\s*(?:第\\s*)?(10|[1-9]|[一二两三四五六七八九十])(?:个|项|号)?(?:方案|选项|做法)?(?:来|做|执行)?")
    // Accept a complete bare choice or a whole correction, not arbitrary mentions of a number.
    private val ordinal = Regex("第\\s*(10|[1-9]|[一二两三四五六七八九十])\\s*(?:个|项|号)(?:方案|选项|做法)?")
    private val correction = Regex("(?:我说的是|(?:不是第\\s*(?:10|[1-9]|[一二两三四五六七八九十])\\s*(?:个|项|号)(?:方案|选项|做法)?\\s*[,，]\\s*)而?是)\\s*(.+)")
    private val english = Regex("(?:please\\s+)?(?:use|pick|choose|go with|run)\\s+(?:the\\s+)?(?:option\\s+|plan\\s+)?(10|[1-9]|first|second|third|fourth|fifth)(?:\\s+(?:option|plan|one))?", RegexOption.IGNORE_CASE)
    private val line = Regex("^\\s*(?:[-*]\\s+)?(?:\\*\\*)?(?:(?:方案|选项|option|plan)\\s*)?(10|[1-9]|[一二三四五六七八九十])\\s*[.、:：)）]\\s*\\S.*$", RegexOption.IGNORE_CASE)
    private val named = Regex("^\\s*(?:[-*]\\s+)?(?:\\*\\*)?(?:方案|选项|option|plan)\\s*(10|[1-9]|[一二三四五六七八九十])(?:\\s+|\\*\\*).+$", RegexOption.IGNORE_CASE)
    private val topic = Regex("[\\p{L}\\p{N}_ -]{2,36}")
    private fun number(text: String): Int? = text.toIntOrNull() ?: when (text.lowercase(java.util.Locale.ROOT)) {
        "一", "first" -> 1
        "二", "两", "second" -> 2
        "三", "third" -> 3
        "四", "fourth" -> 4
        "五", "fifth" -> 5
        "六" -> 6
        "七" -> 7
        "八" -> 8
        "九" -> 9
        "十" -> 10
        else -> null
    }
    private data class Group(val heading: String?, val numbers: Set<Int>)
    fun needsClarification(text: String, assistantAnswers: List<String>): Boolean {
        if (text.length > 120 || '\n' in text || '\r' in text) return false
        val phrase = text.trim().trimEnd('。', '！', '!', '？', '?', '.').trimEnd()
        val colon = phrase.indexOfAny(charArrayOf(':', '：'))
        val qualifier = if (colon > 0) phrase.substring(0, colon).trim().takeIf(topic::matches) ?: return false else null
        val choice = if (qualifier != null) phrase.substring(colon + 1).trim() else phrase
        val corrected = correction.matchEntire(choice)?.groupValues?.get(1) ?: choice
        val index = (chinese.matchEntire(corrected) ?: ordinal.matchEntire(corrected) ?: english.matchEntire(corrected))
            ?.groupValues?.get(1)?.let(::number) ?: return false
        // Unknown evidence is never treated as proof of a unique group.
        if (assistantAnswers.takeLast(4).any { it.length > 10_000 }) return true
        val groups = assistantAnswers.takeLast(4).flatMap(::groups)
        val matching = if (qualifier == null) groups else groups.filter { it.heading?.equals(qualifier, true) == true }
        return matching.singleOrNull()?.numbers?.contains(index) != true
    }

    // Only a known, uniquely addressable topic is safe to offer as draft text.
    // Never reflect arbitrary model-generated headings, option bodies or numbers.
    private val topics = setOf("打包", "发布", "测试", "构建", "界面", "性能", "存储", "记忆", "召回", "队列",
        "诊断", "调研", "分析", "方案", "设计", "build", "release", "testing", "storage", "memory", "design")
    fun choices(text: String, answers: List<String>): List<String> {
        if (text.length !in 1..80 || ':' in text || '：' in text || !needsClarification(text, emptyList()) ||
            answers.size > 4 || answers.any { it.length > 10_000 }) return emptyList()
        val candidates = answers.flatMap(::groups)
        if (candidates.size !in 2..6) return emptyList()
        return candidates.map { group ->
            val heading = group.heading?.takeIf { it.lowercase() in topics } ?: return emptyList()
            if (needsClarification("$heading：$text", answers)) return emptyList()
            heading
        }
    }

    private fun groups(answer: String): List<Group> {
        val result = mutableListOf<Group>()
        var heading: String? = null
        val candidates = linkedSetOf<Int>()
        var fence: Char? = null
        fun finish() {
            if (candidates.size > 1 && candidates.first() == 1) result += Group(heading, candidates.toSet())
            candidates.clear()
        }
        for (raw in answer.lineSequence()) {
            val trimmed = raw.trim()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                if (fence == null) fence = trimmed[0] else if (fence == trimmed[0]) fence = null
                continue
            }
            if (fence != null || trimmed.startsWith('>') || trimmed.isBlank()) continue
            val choice = (line.matchEntire(raw) ?: named.matchEntire(raw))?.groupValues?.get(1)?.let(::number)
            if (choice != null) {
                if (choice <= (candidates.lastOrNull() ?: 0)) finish()
                candidates += choice
            } else if (trimmed.startsWith('#') || trimmed.endsWith(':') || trimmed.endsWith('：')) {
                finish()
                heading = trimmed.trim('#', '*', ':', '：', ' ').takeIf(topic::matches)
            } else if (candidates.isNotEmpty() && raw.firstOrNull()?.isWhitespace() != true) {
                finish()
            }
        }
        finish()
        return result
    }
}

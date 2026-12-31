package com.openminis.app.conversation

/** Local, bounded selection grammar. No model-generated labels are copied to the request. */
internal object OptionReference {
    private val chinese = Regex("(?:请)?(?:那就|就)?(?:选|选择|用|采用|执行|按|走)(?:用)?\\s*(?:第\\s*)?(10|[1-9]|[一二两三四五六七八九十])(?:个|项|号)?(?:方案|选项|做法)?(?:来|做|执行)?")
    // Accept a complete bare choice or a whole correction, not arbitrary mentions of a number.
    private val ordinal = Regex("第\\s*(10|[1-9]|[一二两三四五六七八九十])\\s*(?:个|项|号)(?:方案|选项|做法)?")
    private val correction = Regex("(?:我说的是|不是(第\\s*(?:10|[1-9]|[一二两三四五六七八九十])\\s*(?:个|项|号)(?:方案|选项|做法)?|前者|后者)\\s*[,，]\\s*而?是)\\s*(.+)")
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
    enum class Resolution { NOT_A_CHOICE, UNIQUE, ASK_TOPIC, HIGH_IMPACT, CONFLICT }
    private enum class Relation { ORDINAL, FORMER, LATTER, FROM_END, SAME, OTHER }
    private data class Pointer(val kind: Relation, val n: Int = 1) {
        val historical get() = kind == Relation.SAME || kind == Relation.OTHER
        fun index(size: Int, previous: Int? = null): Int? = when (kind) {
            Relation.ORDINAL -> n
            Relation.FORMER -> 1.takeIf { size == 2 }
            Relation.LATTER -> 2.takeIf { size == 2 }
            Relation.FROM_END -> size + 1 - n
            Relation.SAME -> previous
            Relation.OTHER -> previous?.takeIf { size == 2 }?.let { 3 - it }
        }?.takeIf { it in 1..size }
    }
    private val relative = Regex(
        "(?:请)?(?:那就|就|还是)?(?:选择|选|改用|采用|换成|换个|换|用|按|走)?" +
            "(前者|后者|最后一[个项]|倒数第(10|[1-9一二两三四五六七八九十])[个项]|另一个|另外一个|上次那个|刚才那个|刚才选的那个|上次选的那个)" +
            "(?:方案|选项)?(?:来|吧)?|(?:please +)?(?:pick |use |choose |go with )?(?:the )?" +
            "(former|latter|last one|other one|same one)", RegexOption.IGNORE_CASE)
    private val alternatives = Regex("(?:选|用)?(?:前者|后者)(?:或|还是|和|或者|、)(?:前者|后者)")
    private fun pointer(match: MatchResult): Pointer {
        val key = match.groupValues[1].ifEmpty { match.groupValues[3] }.lowercase()
        return when (key) {
            "前者", "former" -> Pointer(Relation.FORMER)
            "后者", "latter" -> Pointer(Relation.LATTER)
            "另一个", "另外一个", "other one" -> Pointer(Relation.OTHER)
            "上次那个", "刚才那个", "刚才选的那个", "上次选的那个", "same one" -> Pointer(Relation.SAME)
            else -> Pointer(Relation.FROM_END, number(match.groupValues[2]) ?: 1)
        }
    }
    private data class Reference(val heading: String?, val pointer: Pointer, val dangerous: Boolean,
        val edit: TaskRevision.Delta? = null, val rejected: Pointer? = null)
    private data class Group(val heading: String?, val risks: List<Boolean>)
    private val separator = Regex("[，,；;。\\r\\n]+")
    private val impact = Regex(
        "删除|删掉|清空|清除|覆盖|移除|卸载|安装|推送|提交|发布|发版|发出去|发给|外发|上线|部署|合并|付款|支付|转账|上传|" +
            "\\b(?:delete|remove|wipe|overwrite|uninstall|install|publish|deploy|push|merge|upload|send|pay|transfer)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val gap = Regex("[ \\t　]+")
    private fun risky(text: String): Boolean {
        // A label can only *increase* caution. No option body is returned or executed.
        if (text.length > 1500) return true
        val key = gap.replace(text, "")
        if (key in TaskRevision.restrictions || TaskRevision.adviceOnly(key)) return false
        return impact.containsMatchIn(text) || impact.containsMatchIn(key)
    }
    private fun ordinalOf(text: String): Int? =
        (chinese.matchEntire(text) ?: ordinal.matchEntire(text) ?: english.matchEntire(text))
            ?.groupValues?.get(1)?.let(::number)

    private fun reference(text: String): Reference? {
        if (text.length !in 1..320) return null
        val phrase = text.trim().trimEnd('。', '！', '!', '？', '?', '.').trimEnd()
        val colon = phrase.indexOfAny(charArrayOf(':', '：'))
        // The existing versioned plan chooser owns explicit historical plans.
        if ("上次那个方案" in phrase && TaskPlan.parse(phrase) != null) return null
        val natural = phrase.substringBefore('的', "").takeIf { it.lowercase() in topics }
        val qualifier = if (colon > 0) phrase.substring(0, colon).trim().takeIf(topic::matches) else natural
        val choice = if (qualifier != null) phrase.substring(if (colon > 0) colon + 1 else qualifier.length + 1).trim() else phrase
        val opposing = correction.matchEntire(choice)?.groupValues
        val rejected = opposing?.get(1)?.takeIf { it.isNotEmpty() }?.let { denied ->
            ordinalOf(denied)?.let { Pointer(Relation.ORDINAL, it) } ?: relative.matchEntire(denied)?.let(::pointer)
        }
        val corrected = opposing?.get(2) ?: choice
        val clauses = separator.split(corrected).map(String::trim)
        val first = clauses.first()
        if (alternatives.matches(first)) return Reference(qualifier, Pointer(Relation.FORMER), clauses.drop(1).any(::risky))
        val selected = ordinalOf(first)?.let { Pointer(Relation.ORDINAL, it) } ?: relative.matchEntire(first)?.let(::pointer)
        if (selected != null) {
            val tail = clauses.drop(1)
            val dangerous = tail.any(::risky)
            val formats = tail.filter { TaskFrame.presentation(it) }
            val edit = if (formats.size > 1) null else TaskRevision.delta(tail - formats.toSet())
            // Preserve both explicit ends. Equality is already a conflict without
            // a list; mixed ordinal/relative references are checked again against it.
            fun Pointer.fixed(): Int? = when (kind) {
                Relation.ORDINAL -> n; Relation.FORMER -> 1; Relation.LATTER -> 2; else -> null
            }
            val valid = rejected == null || rejected != selected &&
                (rejected.fixed() == null || rejected.fixed() != selected.fixed())
            return Reference(qualifier, selected, dangerous, edit.takeIf { valid }, rejected)
        }
        // Adjacent effect, e.g. 第二个并推送 or "use option 2 and publish".
        // Do not reinterpret a mention such as “第二个文件” as a selection.
        relative.matchAt(first, 0)?.let { match ->
            if (risky(corrected.drop(match.value.length))) return Reference(qualifier, pointer(match), true)
        }
        val prefix = sequenceOf(chinese, ordinal, english).mapNotNull { it.matchAt(first, 0) }
            .maxByOrNull { it.value.length } ?: return null
        val suffix = corrected.drop(prefix.value.length)
        if (suffix.firstOrNull()?.isDigit() == true || !risky(suffix)) return null
        return Reference(qualifier, Pointer(Relation.ORDINAL, number(prefix.groupValues[1]) ?: return null), true)
    }

    // Only explicit user clauses can change the task. Never infer a target,
    // version, or authorization from the selected answer or its heading.
    fun amendment(text: String): TaskRevision.Delta? = reference(text)?.takeUnless { it.dangerous }?.edit
    fun isReference(text: String) = reference(text) != null
    fun readOnly(text: String) = reference(text)?.edit?.readOnly == true

    /** Closed coordinates only. Neither headings nor answer content become instructions. */
    data class Coordinate(val group: Int, val item: Int, val size: Int)
    data class Decision(val resolution: Resolution, val at: Coordinate? = null)
    fun historical(text: String) = reference(text)?.pointer?.historical == true
    fun resolve(text: String, answers: List<String>) = decide(text, answers).resolution
    fun decide(text: String, answers: List<String>, priorText: String? = null): Decision {
        val ask = Decision(Resolution.ASK_TOPIC)
        val ref = reference(text) ?: return Decision(Resolution.NOT_A_CHOICE)
        if (ref.dangerous) return Decision(Resolution.HIGH_IMPACT)
        if (ref.edit == null) return Decision(Resolution.CONFLICT)
        val all = evidence(answers) ?: return ask
        val prior = if (ref.pointer.historical) {
            if (priorText == null || historical(priorText)) return ask
            decide(priorText, answers).at ?: return ask
        } else null
        val position = all.indices.singleOrNull { i ->
            (prior == null || i + 1 == prior.group) && (ref.heading == null || all[i].heading?.equals(ref.heading, true) == true)
        } ?: return ask
        val risks = all[position].risks
        val item = ref.pointer.index(risks.size, prior?.item) ?: return ask
        ref.rejected?.let { denied ->
            val excluded = denied.index(risks.size, prior?.item) ?: return ask
            if (excluded == item) return Decision(Resolution.CONFLICT)
        }
        if (risks[item - 1]) return Decision(Resolution.HIGH_IMPACT)
        return Decision(Resolution.UNIQUE, Coordinate(position + 1, item, risks.size))
    }

    // Only a short acknowledgement can bridge an explicit selection. Free prose
    // may introduce a new unnumbered choice (e.g. 红、蓝，二选一) or change task.
    private val acknowledgement = Regex(
        "(?:好(?:的)?|收到|了解(?:了)?|明白(?:了)?|知道了|可以|没问题|已确认|已收到|已记录|" +
            "已(?:列出|整理|给出)(?:对应的)?(?:构建|测试|分析|排查|验证)?(?:步骤|结果|说明|建议)|" +
            "ok(?:ay)?|understood|got it|confirmed|noted)[。！!.]?", RegexOption.IGNORE_CASE)
    fun plainReply(answers: List<String>): Boolean = answers.singleOrNull()?.let {
        it.length in 1..80 && acknowledgement.matches(it.trim())
    } == true

    fun needsClarification(text: String, assistantAnswers: List<String>): Boolean =
        when (resolve(text, assistantAnswers)) {
            Resolution.ASK_TOPIC, Resolution.HIGH_IMPACT, Resolution.CONFLICT -> true
            else -> false
        }

    // Only a known, uniquely addressable topic is safe to offer as draft text.
    // Never reflect arbitrary model-generated headings, option bodies or numbers.
    private val topics = setOf("打包", "发布", "测试", "构建", "界面", "性能", "存储", "记忆", "召回", "队列",
        "诊断", "调研", "分析", "方案", "设计", "build", "release", "testing", "storage", "memory", "design")
    fun choices(text: String, answers: List<String>): List<String> {
        if (text.length !in 1..80) return emptyList()
        val ref = reference(text) ?: return emptyList()
        if (ref.pointer.historical || ref.heading != null || ref.dangerous || ref.edit == null) return emptyList()
        val candidates = evidence(answers) ?: return emptyList()
        if (candidates.size !in 2..6) return emptyList()
        val seen = mutableSetOf<String>()
        return candidates.map { group ->
            val heading = group.heading ?: return emptyList()
            val key = heading.lowercase()
            if (key !in topics || !seen.add(key) || ref.pointer.index(group.risks.size)?.let { group.risks[it - 1] } != false) return emptyList()
            heading
        }
    }

    /** Ignore code and quotations as evidence. Incomplete lists and overflow are
     * not a reason to pick the only other visible group. Never keep body text. */
    private val emptyItem = Regex("(?:[-*] *)?(?:[*]{2})?(?:(?:方案|选项|option|plan) *)?(?:[0-9]+|[一二三四五六七八九十]+) *[.、:：)）][*_` \t]*", RegexOption.IGNORE_CASE)
    private val malformed = Regex("(?:[-*]\\s+)?(?:\\*\\*)?(?:(?:方案|选项|option|plan)\\s*)?(?:[0-9]+|[一二三四五六七八九十]+)\\s*[.、:：)）].*", RegexOption.IGNORE_CASE)
    private fun evidence(answers: List<String>): List<Group>? {
        if (answers.size > 4 || answers.any { it.length > 10_000 }) return null
        val result = mutableListOf<Group>()
        for (answer in answers) {
            var heading: String? = null
            val flags = mutableListOf<Boolean>()
            var fence: Char? = null
            fun finish(): Boolean {
                if (flags.isEmpty()) return true
                if (flags.size < 2 || result.size >= 6) return false
                result += Group(heading, flags.toList())
                flags.clear()
                return true
            }
            for (raw in answer.lineSequence()) {
                val trimmed = raw.trim()
                if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                    if (fence == null) fence = trimmed[0] else if (fence == trimmed[0]) fence = null
                    continue
                }
                if (trimmed.isBlank()) continue
                if (trimmed.startsWith('>')) {
                    if (flags.isNotEmpty() && risky(trimmed)) flags[flags.lastIndex] = true
                    continue
                }
                if (fence != null) {
                    if (flags.isNotEmpty() && risky(trimmed)) flags[flags.lastIndex] = true
                    continue
                }
                val choice = (line.matchEntire(raw) ?: named.matchEntire(raw))?.groupValues?.get(1)?.let(::number)
                if (choice != null) {
                    if (emptyItem.matches(trimmed)) return null
                    if (choice == 1 && !finish()) return null
                    if (choice != flags.size + 1) return null
                    flags += risky(trimmed)
                } else if (malformed.matches(trimmed)) {
                    return null // including a truncated last line or an eleventh option
                } else if (flags.isNotEmpty() && raw.firstOrNull()?.isWhitespace() == true) {
                    // A colon on an indented continuation is not another group.
                    if (risky(trimmed)) flags[flags.lastIndex] = true
                } else if (trimmed.startsWith('#') || trimmed.endsWith(':') || trimmed.endsWith('：')) {
                    if (!finish()) return null
                    heading = trimmed.trim('#', '*', ':', '：', ' ').takeIf(topic::matches)
                } else if (flags.isNotEmpty()) {
                    if (risky(trimmed)) flags[flags.lastIndex] = true
                    if (raw.firstOrNull()?.isWhitespace() != true && !finish()) return null
                }
            }
            if (fence != null || !finish()) return null
        }
        return result
    }
}

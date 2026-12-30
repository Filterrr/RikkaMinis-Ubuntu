package com.openminis.app.data.repository

import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate

/** Natural-question guard, evaluated on the ORIGINAL record before assertion
 * splitting. A comma/colon must not launder a withdrawn or prospective value.
 * This is bounded status syntax, not a general temporal-language interpreter. */
internal object RecallValidity {
    private const val STATE = "已(?:经)?(?:撤回|撤销|过期|失效|作废|废止|废弃|停用|取消执行|被替代)|不再(?:适用|执行|有效)|尚未(?:确定|确认|核准|公布|生效)?|未生效|暂未(?:确定|确认)?|待(?:定|确认|核准|公布)|未(?:确定|确认|敲定|核准|公开|发布)|暂定|计划|提议|备选|有待|仅供讨论|草案|征求意见|不确定|不保证|可能(?:不准确)?|也许|或许|大概|估计|预计|推测|未经确认|无效|并非正式记录|不是最终值|不是实测值|revoked|withdrawn|expired|void|cancelled|canceled|tentative|uncertain|proposed|not yet effective"
    private val retired = Regex("(?:$STATE)[。.!！]?", RegexOption.IGNORE_CASE)
    private val statusPrefix = Regex("^(?:[-*+]\\s+)?(?:(?:状态|status|本条记录|本记录|该记录|此记录|记录状态|数据状态)\\s*[:：]?\\s*)?", RegexOption.IGNORE_CASE)
    private val fields = Regex("[，,；;。！？!?:：]\\s*")
    private val versionControl = Regex("(?:旧版|旧规|原规定|前版|旧版本)已(?:经)?(?:撤回|作废|失效|撤销|废止|停用)[,;。]\\s*(?:本条记录|本条|本记录|当前版本|新版)(?:仍然|仍|继续)?有效[。.!]?$")
    private const val DATE = "([0-9]{4}-[0-9]{2}-[0-9]{2}|[0-9]{4}年[0-9]{1,2}月[0-9]{1,2}日)"
    private val start = Regex("(?:生效日期|生效时间|开始执行日期|有效期\\s*(?:起始|开始)(?:日期)?|effective (?:from|date)|valid from)\\s*[:：为]?\\s*$DATE|(?:自|从|将于|于)?\\s*$DATE\\s*(?:起|开始)?\\s*(?:正式)?(?:生效|执行|启用|实施)", RegexOption.IGNORE_CASE)
    private val end = Regex("(?:有效期\\s*(?:截止(?:日期|到)?|截至|至|到)|有效至|到期日期|valid (?:until|through)|expires(?: on)?)\\s*[:：为]?\\s*$DATE", RegexOption.IGNORE_CASE)
    // Plain record dates are controls only with the complete 日期: label.
    // Literal names such as 日期牌 must not become date declarations.
    private val recordDate = Regex("日期\\s*[:：]\\s*$DATE")
    private val relativeFuture = Regex("(?:明天|明日|后天|下周|下星期|下月|下个月|明年).{0,12}(?:生效|执行|实施|启用)|(?:将于|将从|将自).{0,24}(?:生效|执行|实施|启用)")
    // Require a complete, colon-terminated control phrase. A subject such as
    // 示例灯/引用牌/以下示例器 is data, not a presentation directive.
    private const val EXAMPLE_LABEL = "示例|例子|举例|例如|样例|假设|假如|example|quotation|原文引用|引用|引文"
    private const val PRESENTATION_LABEL = "示例|例子|样例|举例|引用|引文|假设|假如"
    private const val PRESENTATION_VERB = "仅(?:仅)?(?:为|是|供|作(?:为)?)?|为|是|作为"
    private const val SOURCE_STATEMENT = "(?:引用|转引|转述)[\\p{L}\\p{N}·]{1,24}(?:说法|陈述|表述|原话|观点|内容)"
    private val example = Regex(
        "^(?:[-*+]\\s*)?(?:(?:$EXAMPLE_LABEL)|(?:以下|下面|下列|如下)(?:内容)?\\s*(?:$PRESENTATION_VERB)?\\s*(?:$PRESENTATION_LABEL)|(?:$PRESENTATION_VERB)\\s*(?:$PRESENTATION_LABEL)|$SOURCE_STATEMENT|(?:引用|转引|转述)(?:他人|别人|他|她|对方|原文|作者)(?:的)?|(?:他人|别人|对方)(?:的)?(?:说法|陈述|原话)|(?:for example|example only|quoted (?:text|statement)))\\s*[:：]",
        RegexOption.IGNORE_CASE,
    )
    private val quotePairs = mapOf('“' to '”', '「' to '」', '『' to '』', '"' to '"', '\'' to '\'')
    private val trailingBoundary = Regex("^\\s*(?:[，,；;。.!？?！:：]|$)")
    private val declaration = Regex("(?:日期(?=\\s*[:：])|生效日期|生效时间|开始执行日期|有效期|有效至|到期日期|effective (?:from|date)|valid (?:from|until|through)|expires(?: on)?)", RegexOption.IGNORE_CASE)
    // A complete implicit control is still a declaration when its date is
    // unknown or malformed. Literal subject names must not match a prefix alone.
    private val implicitStart = Regex("(?:(?:自|从|将于|于)\\s*|(?=[0-9]))[^，,；;。.!！？?:：\\r\\n]{1,128}?(?:生效|执行|启用|实施)(?=\\s*(?:[，,；;。.!！？?:：]|$))")
    private val bullet = Regex("^(?:[-*+]\\s+)")

    private fun presentationPrefix(text: String): MatchResult? = example.find(text)

    private fun quotedProposition(text: String): Boolean {
        val body = text.replaceFirst(bullet, "").trimEnd()
            .trimEnd('。', '.', '!', '！', ';', '；', ',', '，', '?', '？').trimEnd()
        val close = quotePairs[body.firstOrNull()] ?: return false
        // The FIRST closing quote must finish the proposition: quoted names
        // followed by an attribute, even another quoted value, remain data.
        return body.indexOf(close, 1) == body.lastIndex && body.length > 2
    }

    /** Quoted propositions/examples aren't observations. Quoted SUBJECTS are fine.
     * Call on original lines, never on fragments after punctuation splitting. */
    fun observation(line: String): Boolean {
        val text = Normalizer.normalize(line.trim(), Normalizer.Form.NFKC)
        return !text.startsWith('>') && presentationPrefix(text) == null && !quotedProposition(text)
    }

    /** True only for one complete, valid absolute-date control fragment.
     * No assertion or unknown tail is accepted. This does NOT check whether
     * the date is current: call inactive(originalRecord, today) first.
     * Display callers can retain the ORIGINAL fragment without making it a
     * proof-bearing assertion. Never strip before observation filtering. */
    fun dateControl(text: String): Boolean {
        val value = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC)
            .trimEnd('。', '.', ';', '；', ',', '，').trimEnd()
        val match = start.matchEntire(value) ?: end.matchEntire(value) ?: recordDate.matchEntire(value) ?: return false
        return parse(match.groupValues[1].ifEmpty { match.groupValues.getOrElse(2) { "" } }) != null
    }

    private fun controlBoundary(text: String, index: Int): Boolean =
        text.substring(0, index).trimEnd().lastOrNull().let { it == null || it in "，,；;。.!！?？:：" }

    /** Exclude presentation-only blocks before status inspection as well as
     * before proving assertions. A quoted status cannot retire an observation. */
    fun observations(section: String): String {
        var fence: Char? = null
        var fenceSize = 0
        var exampleBlock = false
        return section.lineSequence().filter { raw ->
            val line = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
            val mark = line.firstOrNull()
            val size = if (mark == '`' || mark == '~') line.takeWhile { it == mark }.length else 0
            when {
                fence != null -> {
                    if (mark == fence && size >= fenceSize && line.drop(size).isBlank()) fence = null
                    false
                }
                size >= 3 -> { fence = mark; fenceSize = size; false }
                line.isBlank() -> { exampleBlock = false; true }
                exampleBlock -> false
                raw.startsWith("    ") || raw.startsWith('\t') -> false
                presentationPrefix(line) != null -> {
                    exampleBlock = line.substring(presentationPrefix(line)!!.range.last + 1).isBlank()
                    false
                }
                else -> observation(line)
            }
        }.joinToString("\n")
    }

    /** Built once from the entire, unmodified record. No caller can pass a
     * pre-split assertion as a replacement for the observed text on this instance. */
    class ObservedRecord(section: String) {
        val text = observations(section)
        fun inactive(today: LocalDate): Boolean = inactiveObserved(text, today)
    }

    fun inactive(section: String, today: LocalDate): Boolean = ObservedRecord(section).inactive(today)

    private fun inactiveObserved(observed: String, today: LocalDate): Boolean {
        var first: LocalDate? = null
        var last: LocalDate? = null
        for (raw in observed.lineSequence()) {
            val line = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
            if (line.isEmpty()) continue
            val status = line.replaceFirst(bullet, "")
            if (versionControl.matches(status)) continue
            if (fields.split(status).any { retired.matches(it.replaceFirst(statusPrefix, "").trim()) } ||
                relativeFuture.containsMatchIn(status)) return true
            val starts = (start.findAll(status) + recordDate.findAll(status))
                .filter { controlBoundary(status, it.range.first) }.toList()
            val ends = end.findAll(status).filter { controlBoundary(status, it.range.first) }.toList()
            // Validate EVERY declaration, not merely the presence of one good
            // date elsewhere on the line. Never accept a well-formed prefix of
            // a malformed date or silently ignore an unknown declared value.
            for (cue in declaration.findAll(status).filter { controlBoundary(status, it.range.first) }) {
                if ((starts + ends).none { it.range.first == cue.range.first }) return true
            }
            for (cue in implicitStart.findAll(status).filter { controlBoundary(status, it.range.first) }) {
                if (start.matchEntire(cue.value) == null) return true
            }
            for (match in starts + ends) {
                val tail = status.substring(match.range.last + 1)
                if (!trailingBoundary.containsMatchIn(tail)) return true
            }
            for (match in starts) {
                val date = parse(match.groupValues[1].ifEmpty { match.groupValues[2] }) ?: return true
                // A record date need not equal a separate effective-from date.
                // Both must be calendar-valid and not in the future.
                if (today < date) return true
                if (recordDate.matches(match.value)) continue
                if (first != null && first != date) return true
                first = date
            }
            for (match in ends) {
                val date = parse(match.groupValues[1]) ?: return true
                if (last != null && last != date || today > date) return true
                last = date
            }
        }
        return first != null && last != null && first > last
    }

    private fun parse(raw: String): LocalDate? = try {
        if (raw.startsWith("0000")) null else if ('年' !in raw) LocalDate.parse(raw) else LocalDate.of(
            raw.substringBefore('年').toInt(), raw.substringAfter('年').substringBefore('月').toInt(),
            raw.substringAfter('月').substringBefore('日').toInt())
    } catch (_: DateTimeException) { null }
}

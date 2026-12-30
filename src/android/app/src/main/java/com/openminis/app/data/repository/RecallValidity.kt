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
    private val relativeFuture = Regex("(?:明天|明日|后天|下周|下星期|下月|下个月|明年).{0,12}(?:生效|执行|实施|启用)|(?:将于|将从|将自).{0,24}(?:生效|执行|实施|启用)")
    private val example = Regex("^(?:[-*+]\\s*)?(?:示例|例子|举例|引用|引文|假设|假如|例如|样例|example|quotation)\\s*[:：]", RegexOption.IGNORE_CASE)
    private val quoted = Regex("^[“「\"].+[”」\"][。.!！]?$")

    /** Quoted propositions/examples aren't observations. Quoted SUBJECTS are fine. */
    fun observation(line: String): Boolean {
        val text = line.trim()
        return !text.startsWith('>') && !example.containsMatchIn(text) && !quoted.matches(text)
    }

    /** Exclude presentation-only blocks before status inspection as well as
     * before proving assertions. A quoted status cannot retire an observation. */
    fun observations(section: String): String {
        var fence: Char? = null
        var fenceSize = 0
        var exampleBlock = false
        return section.lineSequence().filter { raw ->
            val line = raw.trim()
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
                example.containsMatchIn(line) -> {
                    exampleBlock = line.substringAfter(':', line.substringAfter('：', "")).isBlank()
                    false
                }
                else -> observation(line)
            }
        }.joinToString("\n")
    }

    fun inactive(section: String, today: LocalDate): Boolean {
        var first: LocalDate? = null
        var last: LocalDate? = null
        for (raw in observations(section).lineSequence()) {
            val line = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
            val status = line.removePrefix("- ").removePrefix("* ")
            if (versionControl.matches(status)) continue
            if (fields.split(status).any { retired.matches(it.replaceFirst(statusPrefix, "").trim()) } ||
                relativeFuture.containsMatchIn(status)) return true
            val starts = start.findAll(status).toList()
            val ends = end.findAll(status).toList()
            // Validate EVERY declaration, not merely the presence of one good
            // date elsewhere on the line. Never accept a well-formed prefix of
            // a malformed date or silently ignore an unknown declared value.
            val declaration = Regex("(?:生效日期|生效时间|开始执行日期|有效期|有效至|到期日期|effective (?:from|date)|valid (?:from|until|through)|expires(?: on)?)", RegexOption.IGNORE_CASE)
            for (cue in declaration.findAll(status)) {
                val match = (starts + ends).firstOrNull { it.range.first == cue.range.first } ?: return true
                val tail = status.substring(match.range.last + 1)
                if (tail.isNotEmpty() && !Regex("^[\\s，,；;。！？!]").containsMatchIn(tail)) return true
            }
            for (match in starts) {
                val date = parse(match.groupValues[1].ifEmpty { match.groupValues[2] }) ?: return true
                if (first != null && first != date || today < date) return true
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

package com.openminis.app.conversation

/** One atomic preference. Existing choices retain their exact database names and wire codes. */
internal sealed interface ReplyValue { val key: ReplyKey }

internal val ReplyValue.wireName: String get() = when (this) {
    is ReplyChoice -> name
    is AnalysisOrder -> "order1:$code"
}

internal fun readReplyValue(name: String): ReplyValue = ReplyChoice.entries.singleOrNull { it.name == name }
    ?: AnalysisOrder.decode(name) ?: error("Invalid project analysis order or unknown reply choice")

/** Closed vocabulary only. Never persist a request, path or command as an order. */
internal enum class AnalysisStep(val code: Char, val input: Regex, val hint: String, val label: String) {
    HISTORY('H', Regex("(?:检查|查看|核对|看)(?:项目的?)?(?:历史版本|版本历史|版本记录)"), "check version history", "检查历史版本"),
    SOURCE('S', Regex("(?:检查|查看|阅读|看)(?:项目的?)?(?:源码|源代码)"), "inspect source code", "查看源码"),
    ASSESS('A', Regex("(?:判断|分析|定位)问题"), "assess the problem", "判断问题"),
    MINIMAL('M', Regex("(?:提供|给出|提出)最小(?:修改|改动)方案"), "suggest a minimal change", "提供最小修改方案"),
}

internal object ProjectAnalysis {
    private const val target = "(?:本|这个|当前|该)?(?:项目|工程)"
    private val task = Regex("(?:这次|本次)?请?(?:帮我|帮忙)?(?:分析|研究|评估)(?:一下)?$target[。！!.]?")
    private val start = Regex("(?:分析|研究|评估)$target(?:时|的时候)[，,]? *都?请?先(.+)")
    private val correction = Regex("纠正一下[，,] *(.+)")
    private val separator = Regex("[，,]? *(再|然后|最后)")
    private val old = mapOf(
        ReplyChoice.HISTORY_ASSESS to "HA", ReplyChoice.SOURCE_ASSESS to "SA",
        ReplyChoice.HISTORY_SOURCE to "HS", ReplyChoice.SOURCE_HISTORY to "SH",
        ReplyChoice.HISTORY_ASSESS_MINIMAL to "HAM", ReplyChoice.SOURCE_ASSESS_MINIMAL to "SAM",
        ReplyChoice.HISTORY_SOURCE_ASSESS to "HSA", ReplyChoice.SOURCE_HISTORY_ASSESS to "SHA",
    )
    fun legacy(code: String) = old.entries.singleOrNull { it.value == code }?.key
    fun matches(text: String) = text.length <= 96 && task.matches(text.trim())
    fun steps(value: ReplyValue?): List<AnalysisStep>? = when (value) {
        is ReplyChoice -> old[value]?.let(::fragment)
        is AnalysisOrder -> fragment(value.code)
        null -> null
    }

    fun fragment(code: String): List<AnalysisStep>? {
        if (code.length !in 2..4 || code.toSet().size != code.length) return null
        return code.map { c -> AnalysisStep.entries.singleOrNull { it.code == c } ?: return null }
    }

    private fun parseSteps(body: String): List<AnalysisStep>? {
        if (body.length !in 1..96) return null
        val words = start.matchEntire(body)?.groupValues?.get(1) ?: return null
        val separators = separator.findAll(words).toList()
        if (separators.size !in 1..3 || separators.dropLast(1).any { it.groupValues[1] == "最后" }) return null
        val steps = separator.split(words).map { part ->
            AnalysisStep.entries.singleOrNull { it.input.matches(part) } ?: return null
        }
        return steps.takeIf { it.distinct().size == it.size }
    }

    fun parse(body: String): ReplyValue? = parseSteps(body)?.let { AnalysisOrder.of(it) }

    // A partial correction may contradict a plan. It must be counted as a constraint,
    // not silently discarded because it is not a complete admissible final plan.
    fun correctionCode(line: String): String? {
        val body = correction.matchEntire(line)?.groupValues?.get(1) ?: return null
        val steps = parseSteps(body) ?: return null
        return steps.joinToString("") { it.code.toString() }
    }
}

/** A sequence has exactly one representation. In particular order1:HA is NOT an alias for HISTORY_ASSESS. */
internal class AnalysisOrder private constructor(val code: String) : ReplyValue {
    override val key = ReplyKey.RESEARCH
    override fun equals(other: Any?) = other is AnalysisOrder && code == other.code
    override fun hashCode() = code.hashCode()

    companion object {
        fun of(steps: List<AnalysisStep>): ReplyValue? {
            if (steps.size !in 2..4 || steps.distinct().size != steps.size) return null
            if (AnalysisStep.MINIMAL in steps &&
                (steps.last() != AnalysisStep.MINIMAL || AnalysisStep.ASSESS !in steps)) return null
            val code = steps.joinToString("") { it.code.toString() }
            return ProjectAnalysis.legacy(code) ?: AnalysisOrder(code)
        }
        fun decode(text: String): AnalysisOrder? {
            if (!text.startsWith("order1:")) return null
            val steps = ProjectAnalysis.fragment(text.removePrefix("order1:")) ?: return null
            return of(steps) as? AnalysisOrder
        }
    }
}

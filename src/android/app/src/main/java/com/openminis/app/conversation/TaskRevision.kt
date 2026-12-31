package com.openminis.app.conversation

/** Closed edits from the submitted user row. null outputs means inherit, never erase.
 * A version label is not a module; an unknown clause invalidates the entire edit. */
internal object TaskRevision {
    data class Delta(
        val limits: Set<TaskFrame.Limit>, val outputs: Set<TaskFrame.Output>?, val readOnly: Boolean,
    )
    data class Edit(val version: String?, val delta: Delta?)
    private val split = Regex("[，,；;。]")
    private val space = Regex("[ \\t　]+")
    private val change = Regex("(?:请)?(?:改为|换成|切到|换到)\\s*(${TaskPlan.version.pattern})", RegexOption.IGNORE_CASE)
    private val output = mapOf(
        "报告" to TaskFrame.Output.REPORT, "补丁" to TaskFrame.Output.PATCH,
        "测试结果" to TaskFrame.Output.TEST_RESULTS, "apk" to TaskFrame.Output.APK,
        "验签" to TaskFrame.Output.SIGNATURE_CHECK,
    )
    private val replace = listOf("交付改为", "交付物改为", "输出改为", "改成交付", "只要", "只给")
    private val join = Regex("和|及|、|并")
    private val advice = setOf("先别修改", "先别改", "只读", "只分析", "先别改代码", "只给方案", "不要修改", "只给建议", "先别动手")
    val restrictions = mapOf(
        "不动main" to TaskFrame.Limit.KEEP_MAIN, "不要动main" to TaskFrame.Limit.KEEP_MAIN,
        "不改main" to TaskFrame.Limit.KEEP_MAIN, "不污染main" to TaskFrame.Limit.KEEP_MAIN,
        "不发布" to TaskFrame.Limit.KEEP_RELEASE, "不要发布" to TaskFrame.Limit.KEEP_RELEASE,
        "不发版" to TaskFrame.Limit.KEEP_RELEASE, "只在本地" to TaskFrame.Limit.NO_PUSH,
        "不推送" to TaskFrame.Limit.NO_PUSH, "别推送" to TaskFrame.Limit.NO_PUSH,
        "不要推送" to TaskFrame.Limit.NO_PUSH, "不安装" to TaskFrame.Limit.NO_INSTALL,
        "别安装" to TaskFrame.Limit.NO_INSTALL, "不要安装" to TaskFrame.Limit.NO_INSTALL,
        "独立分支" to TaskFrame.Limit.SEPARATE_BRANCH, "单独建分支" to TaskFrame.Limit.SEPARATE_BRANCH,
    )
    fun compact(text: String) = space.replace(text, "").lowercase()
    fun adviceOnly(clause: String) = compact(clause) in advice
    fun delta(clauses: List<String>): Delta? {
        if (clauses.size > 5) return null
        val limits = linkedSetOf<TaskFrame.Limit>()
        var outputs: Set<TaskFrame.Output>? = null
        var readOnly = false
        for (clause in clauses) {
            val key = compact(clause)
            when {
                key in restrictions -> limits += restrictions.getValue(key)
                key in advice -> readOnly = true
                else -> {
                    if (outputs != null) return null
                    val prefix = replace.firstOrNull { key.startsWith(it) } ?: return null
                    val parts = join.split(key.removePrefix(prefix))
                    val next = parts.mapTo(linkedSetOf()) { output[it] ?: return null }
                    if (next.size != parts.size) return null
                    if (prefix.startsWith("只") && next == setOf(TaskFrame.Output.REPORT)) readOnly = true
                    outputs = next
                }
            }
        }
        return Delta(limits, outputs, readOnly)
    }
    fun parse(raw: String): Edit? {
        if (raw.length !in 2..480) return null
        val text = raw.trim().trimEnd('。', '！', '!', '.')
        val clauses = split.split(text)
        val first = clauses.first().trim()
        val changePrefix = change.matchAt(first, 0)
        if (changePrefix != null) {
            // Never reinterpret an unparsed version tail as a target such as V23.
            val valid = changePrefix.value == first && text.length <= 240 && '\n' !in text && '\r' !in text
            return Edit(changePrefix.groupValues[1], if (valid) delta(clauses.drop(1)) else null)
        }
        if (text.length > 240 || '\n' in text || '\r' in text) return null
        val edit = delta(clauses)
        if (edit != null) return Edit(null, edit)
        // Only explicit deliverable edits have a closed grammar. Do not treat
        // ordinary questions starting with 只要 or 只给 as a task amendment.
        val key = compact(first)
        val explicit = replace.take(4).any { key.startsWith(it) }
        val conflicting = clauses.size > 1 && clauses.all { delta(listOf(it)) != null }
        return if (explicit || conflicting) Edit(null, null) else null
    }
}

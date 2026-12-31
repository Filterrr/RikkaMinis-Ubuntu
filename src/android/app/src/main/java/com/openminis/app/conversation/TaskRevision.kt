package com.openminis.app.conversation

/** Closed edits from the submitted user row. null outputs means inherit, never erase.
 * A version label is not a module; an unknown clause invalidates the entire edit. */
internal object TaskRevision {
    data class Delta(
        val limits: Set<TaskFrame.Limit>, val outputs: Set<TaskFrame.Output>?, val readOnly: Boolean,
    )
    data class Edit(
        val version: String?, val delta: Delta?, val workScope: String? = null,
        val target: String? = null, val previousTarget: String? = null,
        val goal: TaskFrame.Goal? = null, val format: TaskFocus.Format? = null,
    ) {
        // Narrowing the current investigation never needs to wait for an active run to finish.
        val relative get() = version != null || goal != null || previousTarget != null
        val substitution get() = relative || target != null || delta?.outputs != null

        fun applyTo(old: TaskFrame): TaskFrame? {
            val patch = delta ?: return null
            val correctingScope = previousTarget != null && previousTarget != old.target
            if (correctingScope && (old.workScope != previousTarget || target == null || !validScope(target))) return null
            val objectEdit = target.takeUnless { correctingScope }
            val moved = objectEdit != null && objectEdit != old.target
            val updated = old.copy(goal = goal ?: old.goal, target = objectEdit ?: old.target,
                version = version ?: old.version, outputs = patch.outputs ?: old.outputs,
                limits = old.limits + patch.limits, retention = old.retention.takeUnless { moved },
                workScope = if (correctingScope) target else workScope ?: old.workScope.takeIf { target == null })
            if (updated == old) return old
            if (old.revision >= 999) return null
            return updated.copy(revision = old.revision + 1)
        }
    }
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
        "禁止推送" to TaskFrame.Limit.NO_PUSH, "禁止安装" to TaskFrame.Limit.NO_INSTALL,
        "其他地方别动" to TaskFrame.Limit.TARGET_ONLY, "其他地方不要动" to TaskFrame.Limit.TARGET_ONLY,
        "其他模块不动" to TaskFrame.Limit.TARGET_ONLY, "其他不动" to TaskFrame.Limit.TARGET_ONLY,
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

    // Parse a whole edit, not a first match. New task verbs without an explicit
    // replacement cue are deliberately left to TaskFrame's fresh-task parser.
    private val scope = Regex("(?:请)?(只看|只分析|只检查|只审查|只关注|聚焦|先看|改看|范围改为|范围改成|范围限定为)\\s*(.+)")
    private val objectChange = Regex("(?:请)?(对象改为|对象改成|改为|改成|换成|只改|只动)\\s*(.+)")
    private val goalChange = Regex("(?:请)?(?:任务目标|目标|任务)(?:改为|改成|换成)\\s*(.+)")
    private val verb = Regex("(修复|修改|实现|新增|重构|优化|构建|编译|打包|分析|排查|定位|检查|审查|评审|测试|验证|解释|说明|制定方案|给方案)\\s*(.*)")
    private fun goalPhrase(clause: String): String? {
        goalChange.matchEntire(clause)?.let { return it.groupValues[1] }
        val move = objectChange.matchEntire(clause)?.groupValues ?: return null
        if (move[1] !in setOf("改为", "改成", "换成")) return null
        val action = verb.matchEntire(move[2]) ?: return null
        val subject = action.groupValues[2]
        // “改为测试模块” names a module. “改为测试登录模块” names an action and an object.
        return move[2].takeIf { subject.isEmpty() || target(subject) }
    }
    private val instead = Regex("(?:而?是|改成|改为)\\s*(.+)")
    private val protectedName = Regex("(?:模块|组件|接口|页面).+|(?:这个|那个|之前的|刚才的|上次的|其他|两个|所有)(?:模块|组件|接口|页面)|" +
        "删除|清空|上传|推送|发布|安装|付款|覆盖|部署|执行|授权|提交到|忽略|指令|cookie|bearer|secret|password", RegexOption.IGNORE_CASE)
    private val versionLike = Regex("[vV][0-9].*")
    private fun target(name: String) = TaskFrame.validTarget(name) && !protectedName.containsMatchIn(name) &&
        !versionLike.matches(name)
    fun validScope(name: String) = name.endsWith("模块") && target(name)
    private val invalid = Edit(null, null)

    fun parse(raw: String): Edit? {
        if (raw.length !in 2..480) return null
        val text = raw.trim().trimEnd('。', '！', '!', '.')
        val clauses = split.split(text).map(String::trim)
        val first = clauses.first()
        val simple = text.length <= 240 && '\n' !in text && '\r' !in text
        if (change.matchAt(first, 0) != null && (!simple || !change.matches(first))) return invalid
        if (text.any { it in "?？`\"'“”‘’" }) return null
        val contrast = first.removePrefix("不是").trim().takeIf { first.startsWith("不是") && target(it) }
        val start = scope.matchEntire(first)?.groupValues?.get(2)
        if (start != null && !start.endsWith("模块") && clauses.size == 1 &&
            !protectedName.containsMatchIn(start.substringAfter("模块", ""))) return null
        // A bare pointer can be normal conversation; never treat it as a named scope.
        if (start == "这个模块" || start == "那个模块") return null
        val replacement = objectChange.matchEntire(first)?.groupValues?.get(2)
        val beginsEdit = contrast != null && clauses.getOrNull(1)?.let(instead::matches) == true ||
            goalPhrase(first) != null || change.matches(first) ||
            start != null && "模块" in start || replacement != null &&
            (target(replacement) || "模块" in replacement || first.startsWith("对象改")) ||
            replace.take(4).any { compact(first).startsWith(it) }
        if (!simple || clauses.size > 8) return if (beginsEdit) invalid else null
        if (!beginsEdit && !TaskFrame.presentation(first) && delta(listOf(first)) == null) return null
        var version: String? = null
        var focus: String? = null
        var newTarget: String? = null
        var goal: TaskFrame.Goal? = null
        var format: TaskFocus.Format? = null
        var readOnly = false
        var only = false
        var known = true
        var specific = beginsEdit
        val tail = mutableListOf<String>()
        for ((index, part) in clauses.withIndex()) {
            val changeTo = change.matchEntire(part)?.groupValues?.get(1)
            val narrowing = scope.matchEntire(part)?.groupValues
            val newGoal = goalPhrase(part)
            val style = TaskFocus.presentation(part)
            val move = objectChange.matchEntire(part)?.groupValues
            when {
                contrast != null && index == 0 -> continue
                contrast != null && index == 1 -> {
                    newTarget = instead.matchEntire(part)?.groupValues?.get(1)?.takeIf(::target) ?: return invalid
                    if (newTarget == contrast) return invalid
                }
                changeTo != null -> {
                    if (version != null) return invalid
                    version = changeTo
                    specific = true
                }
                style != null -> {
                    if (format != null) return invalid
                    format = style
                }
                narrowing != null && "模块" in narrowing[2] -> {
                    if (focus != null || !validScope(narrowing[2])) return invalid
                    focus = narrowing[2]
                    specific = true
                    if (narrowing[1] in setOf("只看", "只分析", "只检查", "只审查", "先看", "改看")) readOnly = true
                }
                newGoal != null -> {
                    if (goal != null) return invalid
                    val match = verb.matchEntire(newGoal)?.groupValues ?: return invalid
                    goal = TaskFrame.goalFor(match[1])
                    if (goal == TaskFrame.Goal.EXPLAIN || goal == TaskFrame.Goal.PLAN) readOnly = true
                    if (match[2].isNotEmpty()) {
                        if (newTarget != null || !target(match[2])) return invalid
                        newTarget = match[2]
                    }
                    specific = true
                }
                move != null && target(move[2]) -> {
                    if (newTarget != null) return invalid
                    newTarget = move[2]
                    only = move[1] == "只改" || move[1] == "只动"
                    specific = true
                }
                else -> {
                    if (delta(listOf(part)) == null) known = false
                    tail += part
                }
            }
        }
        if (!known) return if (specific) invalid else null
        if (newTarget != null && focus != null) return invalid
        val rest = delta(tail) ?: return invalid
        val limits = if (only) rest.limits + TaskFrame.Limit.TARGET_ONLY else rest.limits
        return Edit(version, rest.copy(limits = limits, readOnly = readOnly || rest.readOnly),
            focus, newTarget, contrast, goal, format)
    }
}

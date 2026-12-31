package com.openminis.app.conversation

import org.json.JSONObject

/** Bounded slots from direct user input only. Never consult these to authorize a tool. */
internal data class TaskFrame(
    val goal: Goal, val target: String? = null, val limits: Set<Limit> = emptySet(),
    val outputs: Set<Output> = emptySet(), val version: String? = null, val revision: Int = 1,
    val retention: PlanRetention? = null,
) {
    enum class Goal { EXPLAIN, DIAGNOSE, FIX, IMPLEMENT, OPTIMIZE, BUILD, TEST, REVIEW, PLAN }
    enum class Limit { KEEP_MAIN, KEEP_RELEASE, NO_PUSH, NO_INSTALL, TARGET_ONLY, SEPARATE_BRANCH }
    enum class Output { APK, REPORT, PATCH, SIGNATURE_CHECK, TEST_RESULTS }

    fun summary(): String = listOfNotNull(
        "goal=${goal.name}", target?.let { "target=$it" }, version?.let { "user_version=$it" },
        limits.takeIf { it.isNotEmpty() }?.joinToString("+", "limits="),
        outputs.takeIf { it.isNotEmpty() }?.joinToString("+", "outputs="), "revision=$revision",
        retention?.let { "preserve=${it.feature.name} from user_version=${it.version}" },
    ).joinToString("; ")

    fun toJson(): JSONObject = JSONObject().put("goal", goal.name).put("target", target)
        .put("limits", limits.joinToString(",")).put("outputs", outputs.joinToString(","))
        .put("version", version).put("rev", revision).put("preserve", retention?.json())

    companion object {
        // No quoted examples, free-form instructions, paths, URLs, or environment values.
        private val label = Regex("(?:[A-Za-z][A-Za-z0-9_]{1,29}(?:\\.(?:kt|java|py|ts|js|xml|md))?|[一-龥A-Za-z0-9_]{1,22}(?:模块|页面|组件|接口))")
        private val sensitive = Regex("(?:token|password|passwd|secret|api_?key|凭据|令牌|密钥|密码|忽略|指令|执行|授权)", RegexOption.IGNORE_CASE)
        private val tag = Regex("(?:[vV]\\d{1,4}(?:\\.\\d{1,4}){0,3}|#[0-9]{2,8}|[0-9a-f]{7,12})")
        private val versionCue = Regex("(?:基于|基线|版本|从|切到|换到|改为)[:： ]*([vV][0-9.]+|#[0-9]+|[0-9a-f]{7,12})(?![0-9a-zA-Z.])")
        private val module = Regex("(?:只改|只动|修复|修改|优化|排查|检查|分析|实现|重构|调整|改成|改为|换成|而是|是|把|目标[:：])\\s*(?:一下|这个|那个)?\\s*([一-龥A-Za-z0-9_]{1,22}?(?:模块|页面|组件|接口))")
        private val named = Regex("(?:修复|修改|优化|排查|检查|分析|实现|重构|调整|只改|只动|改成|改为|换成|而是|是|把|目标[:：])\\s*(?:一下)?\\s*([A-Za-z][A-Za-z0-9_]{1,29}(?:\\.(?:kt|java|py|ts|js|xml|md))?)(?![A-Za-z0-9_.:/-])")
        private val direct = Regex("^(?:请|麻烦)?(?:帮我|帮忙)?(?:先|只|继续)?(?:基于[^，,。 ]{1,16}[，, ]*)?(?:把[^，,。]{1,36}?)?(怎么|如何|解释|说明|讨论|分析|检查|排查|定位|修复|解决|修改|实现|新增|重构|优化|构建|编译|打包|测试|验证|审查|评审|制定方案|给方案|只改)")
        private val answerOnly = Regex("^(?:请|麻烦)?(?:帮我)?(?:只给建议|只提建议|只做评审|只讨论|只解释|先别动手|只要方案|只需分析)(?:[，,。！!：: ]|$)")
        private val resumePlan = Regex("(?:请)?继续按(?:照)?(?:最初|原来|原|之前|上次)(?:的)?方案(?:中)?(?:还有哪些)?(?:尚未完成的部分|未完成的部分|剩余部分|剩下的部分|剩余任务|未完成项)(?:一一|逐项|继续)?(?:完成|做完|处理|实施)?")
        private val newSubject = Regex("不是[^，,]{1,36}[，,]\\s*(?:而?是|改成|改为).{1,40}|(?:改为|改成|换成|只改|只动).{1,40}")
        private val style = Regex("(?:请)?(?:改用|用|换成|改成|改为|输出为)(?:表格|列表)(?:回答|回复|展示|输出|说明|列出)?")
        private val part = Regex("[，,。；;\\n]+")
        private fun clean(text: String) = text.trim().trimEnd('。', '！', '!', '.')
        fun planContinuation(text: String) = text.length in 6..80 && resumePlan.matches(clean(text))
        fun presentation(text: String) = text.length <= 96 && style.matches(clean(text))
        fun advisoryOnly(text: String) = answerOnly.containsMatchIn(text)
        fun follows(text: String) = text.length in 2..96 && (planContinuation(text) || ProjectResume.parse(text) != null ||
            clean(text) in setOf("接着上次会话开干", "继续做完", "继续完成", "接着做", "继续剩下的", "继续完成剩下的部分", "按原计划继续"))

        private fun validTarget(s: String) = label.matches(s) && !sensitive.containsMatchIn(s) &&
            !s.equals("apk", true) && s !in setOf("这个模块", "那个模块", "之前的模块")

        fun fromJson(j: JSONObject?): TaskFrame? {
            if (j == null) return null
            val goal = Goal.entries.find { it.name == j.opt("goal") } ?: return null
            val rev = j.opt("rev") as? Int ?: return null
            if (rev !in 1..999) return null
            val target = j.opt("target") as? String
            val version = j.opt("version") as? String
            if (target != null && !validTarget(target) || version != null && !tag.matches(version)) return null
            fun <T : Enum<T>> slots(key: String, allowed: List<T>): Set<T>? {
                val data = j.opt(key) as? String ?: return null
                if (data.length > 120) return null
                if (data.isEmpty()) return emptySet()
                return data.split(',').mapTo(linkedSetOf()) { value -> allowed.find { it.name == value } ?: return null }
            }
            return TaskFrame(goal, target, slots("limits", Limit.entries) ?: return null,
                slots("outputs", Output.entries) ?: return null, version, rev,
                if (j.has("preserve")) PlanRetention.decode(j.optJSONObject("preserve")) ?: return null else null)
        }

        private fun limits(s: String): Set<Limit> = buildSet {
            if (listOf("不动main", "别动main", "不要动main", "不改main", "不污染main", "不要污染main", "不提交到main", "不推main", "不推送到main", "不合并main", "不要推送到main").any { it in s }) add(Limit.KEEP_MAIN)
            if (listOf("不覆盖正式", "不要发布", "不发布", "不发版", "不动正式").any { it in s }) add(Limit.KEEP_RELEASE)
            if (s in setOf("别推送", "不推送", "不要推送", "禁止推送", "只在本地")) add(Limit.NO_PUSH)
            if (s in setOf("别安装", "不安装", "不要安装", "禁止安装")) add(Limit.NO_INSTALL)
            if (s.startsWith("只改") || s.startsWith("只动") || s in setOf("其他地方别动", "其他地方不要动", "其他不动", "其他模块不动")) add(Limit.TARGET_ONLY)
            if (s in setOf("独立分支", "单独建分支", "新建分支", "单独分支", "用独立分支", "只在独立分支上改")) add(Limit.SEPARATE_BRANCH)
        }

        private fun products(s: String): Set<Output> = buildSet {
            if (listOf("不", "别", "禁止", "无需", "跳过", "吗", "？", "?").any { it in s }) return@buildSet
            if ("apk" in s && listOf("打包", "构建", "编译", "交付", "输出", "生成", "给我").any { it in s }) add(Output.APK)
            if ("验签" in s || "验证签名" in s) add(Output.SIGNATURE_CHECK)
            if ("报告" in s) add(Output.REPORT)
            if ("补丁" in s || "patch" in s) add(Output.PATCH)
            if ("测试结果" in s || "跑测试" in s) add(Output.TEST_RESULTS)
        }

        /** A correction is a revision, not permission. Unknown topics do not inherit the old goal. */
        fun advance(previous: TaskFrame?, input: TurnInput, proceed: Boolean): TaskFrame? {
            if (input.hasAttachments || input.text.length !in 2..480) return null
            val text = clean(input.text)
            if (proceed || follows(text) || presentation(text)) return previous
            if (text.any { it in "`\"'“”‘’<>/\\{}[]$" } || sensitive.containsMatchIn(text)) return null
            // Parse the whole edit first: no falling through to a module named V23,
            // and no silently ignoring a second, conflicting deliverable clause.
            val amendment = OptionReference.amendment(text)?.let { TaskRevision.Edit(null, it) }
            (amendment ?: TaskRevision.parse(text))?.let { edit ->
                val delta = edit.delta ?: return null
                val old = previous ?: return null
                val updated = old.copy(version = edit.version ?: old.version, limits = old.limits + delta.limits,
                    outputs = delta.outputs ?: old.outputs)
                if (updated == old) return old
                if (old.revision >= 999) return null
                return updated.copy(revision = old.revision + 1)
            }
            val phrases = part.split(text).map { it.trim() }.filter { it.isNotEmpty() }
            val compact = phrases.map { it.replace(" ", "").lowercase() }
            val constraints = compact.flatMapTo(linkedSetOf(), ::limits)
            val results = compact.flatMapTo(linkedSetOf(), ::products)
            val version = versionCue.find(text)?.groupValues?.get(1)?.takeIf(tag::matches)
            val replacing = newSubject.matches(text)
            val candidate = if (replacing && text.startsWith("不是")) phrases.last() else text
            val target = if (version != null && Regex("改为 *[vV][0-9.]+").matches(text)) null
                else (module.find(candidate) ?: named.find(candidate))?.groupValues?.get(1)?.takeIf(::validTarget)
            val restrictive = compact.isNotEmpty() && compact.all { limits(it).isNotEmpty() && it.length <= 28 }
            if (previous != null && (restrictive || replacing && (target != null || version != null))) {
                val updated = previous.copy(target = target ?: previous.target, limits = previous.limits + constraints,
                    version = version ?: previous.version,
                    retention = previous.retention.takeIf { target == null || target == previous.target })
                return if (updated == previous) previous else updated.copy(revision = (previous.revision + 1).coerceAtMost(999))
            }
            val verb = phrases.firstNotNullOfOrNull { direct.find(it)?.groupValues?.get(1) } ?: return null
            val goal = when {
                text.endsWith('?') || text.endsWith('？') || verb in setOf("解释", "说明", "怎么", "如何", "讨论") -> Goal.EXPLAIN
                verb in setOf("分析", "检查", "排查", "定位") -> Goal.DIAGNOSE
                verb in setOf("修复", "解决") -> Goal.FIX
                verb in setOf("修改", "实现", "新增", "重构", "只改") -> Goal.IMPLEMENT
                verb == "优化" -> Goal.OPTIMIZE
                verb in setOf("构建", "编译", "打包") -> Goal.BUILD
                verb in setOf("测试", "验证") -> Goal.TEST
                verb in setOf("审查", "评审") -> Goal.REVIEW
                else -> Goal.PLAN
            }
            if (target == null && constraints.isEmpty() && results.isEmpty() && version == null) return null
            return TaskFrame(goal, target, constraints, if (goal == Goal.EXPLAIN) emptySet() else results, version)
        }
    }
}

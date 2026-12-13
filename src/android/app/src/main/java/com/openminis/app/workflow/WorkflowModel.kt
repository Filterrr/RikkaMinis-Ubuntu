package com.openminis.app.workflow

/**
 * [P3-workflow] 模板定义与运行状态机的**纯逻辑**。没有 Android、没有 DB。
 *
 * 两套状态机绝不混用（这是本批最重要的设计）：
 *
 *   执行：PENDING → READY → RUNNING → SUCCEEDED | FAILED | CANCELLED | INTERRUPTED
 *                       └→ WAITING_USER（人工节点，释放执行槽）
 *
 *   验收：NOT_RUN → CHECKING → PASS | FAIL | ERROR
 *
 * 「执行 SUCCEEDED」只说明步骤跑完了；「验收 PASS」才说明产物达标。
 * 流水线推进只看验收，不看执行。
 */
object WorkflowModel {

    // ---- 执行状态 --------------------------------------------------------

    enum class RunState(val wire: String) {
        PENDING("PENDING"),
        READY("READY"),
        RUNNING("RUNNING"),
        WAITING_USER("WAITING_USER"),
        SUCCEEDED("SUCCEEDED"),
        FAILED("FAILED"),
        CANCELLED("CANCELLED"),
        INTERRUPTED("INTERRUPTED");

        val isTerminal: Boolean
            get() = this == SUCCEEDED || this == FAILED || this == CANCELLED || this == INTERRUPTED

        companion object {
            fun fromWire(raw: String?): RunState =
                entries.firstOrNull { it.wire == raw?.trim()?.uppercase() } ?: PENDING
        }
    }

    // ---- 验收状态 --------------------------------------------------------

    enum class AcceptanceState(val wire: String) {
        NOT_RUN("NOT_RUN"),
        CHECKING("CHECKING"),
        PASS("PASS"),
        FAIL("FAIL"),
        ERROR("ERROR");

        val isTerminal: Boolean get() = this == PASS || this == FAIL || this == ERROR

        companion object {
            fun fromWire(raw: String?): AcceptanceState =
                entries.firstOrNull { it.wire == raw?.trim()?.uppercase() } ?: NOT_RUN
        }
    }

    // ---- 模板定义 --------------------------------------------------------

    /**
     * 一个步骤。v1 **只串行**：`dependsOn` 只表达"先后"，不表达并行。
     * 为什么不做并行：并行 DAG 的调度正确性（分支合并、部分失败、取消传播）
     * 是另一个量级的问题，而用户真正需要的是"按顺序把事做完"。
     */
    data class Step(
        val id: String,
        val title: String,
        /** 交给子代理的任务模板；`{{param}}` 会被运行参数替换。 */
        val queryTemplate: String,
        val agent: String? = null,
        val capabilities: String? = null,
        /** 人工确认节点：执行到这里停下等用户，不自动继续。 */
        val manual: Boolean = false,
        val checks: List<AcceptanceEngine.Check> = emptyList(),
        /** 必需步骤失败 → 整个 run 停下。非必需失败只记 FAIL，继续。 */
        val required: Boolean = true,
    )

    data class Definition(
        val steps: List<Step>,
        val params: List<String> = emptyList(),
    ) {
        /** 结构校验：id 非空且唯一、参数都被模板覆盖、步骤不为空。 */
        fun validate(): List<String> {
            val problems = ArrayList<String>()
            if (steps.isEmpty()) problems += "template has no steps"
            val ids = HashSet<String>()
            for (step in steps) {
                if (step.id.isBlank()) problems += "a step has an empty id"
                if (!ids.add(step.id)) problems += "duplicate step id: ${step.id}"
                if (step.queryTemplate.isBlank()) problems += "step ${step.id} has an empty query"
                if (step.manual && step.checks.isNotEmpty()) {
                    // 人工节点上挂自动验收没有意义：没人执行就没产物。
                    problems += "manual step ${step.id} must not declare checks"
                }
            }
            for (param in params) {
                if (param.isBlank()) problems += "empty param name"
                val token = "{{$param}}"
                if (steps.none { it.queryTemplate.contains(token) }) {
                    problems += "param '$param' is never used by any step"
                }
            }
            return problems
        }
    }

    /**
     * 参数替换。**只替换声明过的参数**，未声明的 `{{x}}` 原样留着：
     * 静默替换成空串会让子代理收到一句没头没尾的任务，而且用户不知道
     * 自己漏填了什么。
     */
    fun render(template: String, params: Map<String, String>): String {
        var out = template
        for ((key, value) in params) {
            out = out.replace("{{$key}}", value)
        }
        return out
    }

    /** 参数没填全时列出来（调用方据此拒绝启动，而不是带着空值跑）。 */
    fun missingParams(definition: Definition, supplied: Map<String, String>): List<String> =
        definition.params.filter { supplied[it].isNullOrBlank() }

    /** 模板内容哈希：用于"改模板不影响在途 run"的判定。 */
    fun definitionSha256(definition: Definition): String {
        val canonical = buildString {
            append("steps:")
            for (step in definition.steps) {
                append(step.id).append('|')
                append(step.agent ?: "").append('|')
                append(step.capabilities ?: "").append('|')
                append(if (step.manual) "M" else "A").append('|')
                append(if (step.required) "R" else "O").append('|')
                append(step.queryTemplate).append('\u0001')
                for (check in step.checks) {
                    append(check.checkId).append('=')
                    append(check.kind.wire).append('=')
                    append(check.spec).append('=')
                    append(check.relPath ?: "").append('=')
                    append(if (check.required) "R" else "O").append(';')
                }
                append('\u0002')
            }
            append("params:").append(definition.params.joinToString(","))
        }
        return AcceptanceEngine.sha256(canonical.toByteArray(Charsets.UTF_8))
    }

    // ---- 推进决策 --------------------------------------------------------

    sealed interface Advance {
        /** 下一步可以跑（串行：永远只有一个 next）。 */
        data class Next(val index: Int, val step: Step) : Advance
        /** 停下来等人工确认。 */
        data class WaitUser(val index: Int, val step: Step) : Advance
        /** 全部步骤通过，run 可以收尾。 */
        data object Done : Advance
        /** 停下，reason 进 last_error。 */
        data class Blocked(val reason: String, val failedStepId: String?) : Advance
    }

    /**
     * 运行成果：每个 step 的执行结果 + 验收结论。
     * 两者分开传，正是为了让"执行成功但验收失败"这种组合有地方存在。
     */
    data class StepOutcome(
        val stepId: String,
        val execution: RunState,
        val acceptance: AcceptanceState,
    )

    /**
     * 决策函数：给定模板和已完成的步骤成果，返回下一步。
     *
     * 规则（每条都有对应测试）：
     *  1. 任何**必需**步骤验收 FAIL/ERROR → Blocked。执行 SUCCEEDED 也不行。
     *  2. 执行没 SUCCEEDED 的步骤不算完成，直接 Blocked。
     *  3. 人工节点：第一次遇到 → WaitUser；已由用户放行后 → 视作完成。
     *  4. 非必需步骤失败：记录但继续往下走。
     *  5. 全部处理完 → Done。
     */
    fun advance(
        definition: Definition,
        outcomes: List<StepOutcome>,
        approvedManual: Set<String> = emptySet(),
    ): Advance {
        val byId = outcomes.associateBy { it.stepId }
        for (index in definition.steps.indices) {
            val step = definition.steps[index]
            val outcome = byId[step.id]
            if (step.manual) {
                if (step.id in approvedManual) continue
                // 人工节点要求"前面所有步骤都过了"才轮得到它等用户。
                return Advance.WaitUser(index, step)
            }
            if (outcome == null ||
                (outcome.execution == RunState.PENDING || outcome.execution == RunState.READY) &&
                outcome.acceptance == AcceptanceState.NOT_RUN
            ) {
                return Advance.Next(index, step)
            }
            // 运行中/验收中不能跳过，即使该步骤是可选项。
            if (outcome.execution == RunState.RUNNING || outcome.execution == RunState.WAITING_USER) {
                return Advance.Blocked("step ${step.id} is still running", step.id)
            }
            if (outcome.execution != RunState.SUCCEEDED) {
                if (step.required) {
                    return Advance.Blocked(
                        "step ${step.id} did not succeed (${outcome.execution.wire})",
                        step.id,
                    )
                }
                continue
            }
            when (outcome.acceptance) {
                AcceptanceState.PASS, AcceptanceState.NOT_RUN -> continue
                AcceptanceState.CHECKING -> return Advance.Blocked("step ${step.id} is still being checked", step.id)
                AcceptanceState.FAIL -> {
                    if (step.required) {
                        return Advance.Blocked("step ${step.id} failed acceptance", step.id)
                    }
                }
                AcceptanceState.ERROR -> {
                    if (step.required) {
                        return Advance.Blocked(
                            "step ${step.id} acceptance could not be evaluated (ERROR ≠ FAIL)",
                            step.id,
                        )
                    }
                }
            }
        }
        return Advance.Done
    }

    /**
     * 重启恢复：进程死了之后 RUNNING 的 run 怎么处理。
     * 有副作用（已执行过工具）的步骤不能自动重放，只能标 INTERRUPTED 让用户决定。
     */
    fun recoverAfterProcessDeath(
        state: RunState,
        hadSideEffects: Boolean,
    ): RunState = when (state) {
        RunState.RUNNING, RunState.WAITING_USER ->
            if (hadSideEffects) RunState.INTERRUPTED else RunState.READY
        else -> state
    }

    /**
     * 权限指纹变了之后，旧模板能不能静默自动跑。
     * 答案：不能。工具的权限形状变了意味着旧模板里的步骤可能拿到不该有的
     * 能力（或少了必需能力），必须让用户重新确认一次。
     */
    fun canAutoRun(savedFingerprint: String?, currentFingerprint: String?): Boolean {
        if (savedFingerprint.isNullOrBlank() || currentFingerprint.isNullOrBlank()) return false
        return savedFingerprint == currentFingerprint
    }
}
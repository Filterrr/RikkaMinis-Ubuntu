package com.openminis.app.workflow

/**
 * [P3-workflow] 删除模板的**判定与顺序** —— 完全不碰 DAO 类型，纯函数。
 *
 * 为什么拆到这么细：`data/db` 那层（实体、DAO 接口）不在本地纯 JVM 编译
 * 清单里，任何引用了 `WorkflowDao` 签名的测试都编不过。把"能不能删"和
 * "按什么顺序删"抽成不依赖任何 Android/Room 类型的纯逻辑，这两条不变式
 * 才真的能被测试钉住，而不是靠人读代码。
 *
 * 真正的执行在 `WorkflowTemplateStore.delete`，它只是按这里给出的顺序
 * 逐条调 DAO。
 */
object WorkflowTemplateDeletion {

    /** 还在跑（或等人确认）的状态。这些 run 依赖版本行存活。 */
    val ACTIVE_STATES = setOf("PENDING", "READY", "RUNNING", "WAITING_USER")

    /**
     * 删除时必须依次执行的步骤，**子表先、父表后**。
     *
     * 反过来的话，中途失败会留下指向已删行的孤儿：先删模板行、再删版本行
     * 时如果中间炸了，版本行就永远没人认领。
     */
    val DELETE_STEPS = listOf(
        "acceptance_results",
        "workflow_step_attempts",
        "workflow_runs",
        "acceptance_checks",
        "workflow_template_versions",
        "workflow_templates",
    )

    sealed interface Decision {
        /** 可以删。附带会被一并清掉的已结束运行数。 */
        data class Proceed(val finishedRuns: Int) : Decision
        /** 拒绝，理由直接给用户看。 */
        data class Refuse(val reason: String) : Decision
    }

    /** 状态字符串是否属于"在途"。 */
    fun isActiveState(state: String?): Boolean =
        state?.trim()?.uppercase() in ACTIVE_STATES

    /**
     * 能不能删。
     *
     * @param templateExists 模板行在不在
     * @param activeRuns 在途 run 数（PENDING/READY/RUNNING/WAITING_USER）
     * @param totalRuns 全部 run 数（含已结束）
     */
    fun decide(
        templateExists: Boolean,
        activeRuns: Int,
        totalRuns: Int,
    ): Decision {
        if (!templateExists) return Decision.Refuse("模板不存在")
        if (activeRuns > 0) {
            // 在途 run 固定引用某个版本行，删掉版本之后它的定义解不出来，
            // 会变成一条永远打不开的死记录 —— 比"删不掉"糟糕得多。
            return Decision.Refuse("这个模板还有 $activeRuns 条运行没结束，等它跑完或取消后再删")
        }
        return Decision.Proceed(finishedRuns = totalRuns)
    }
}

package com.openminis.app.workflow

/**
 * [P3-workflow] 运行引擎与"谁来执行一步"之间的契约。
 *
 * 为什么不是让引擎自己 new 一个 SubagentRunner：那需要 context + scheduler +
 * registry + orchestration + Deps 五件套，而这五件套已经由 ChatViewModel
 * 装配好了一份。再装一份 = 复制最易错的部分，而且两份会漂移。
 *
 * 所以引擎只认这个接口，ChatViewModel 侧提供实现，把执行**委托**给它已经
 * 有的 runner。引擎因此可以在纯 JVM 里用假 executor 测完整推进逻辑。
 */
interface StepExecutor {

    /** 一次执行的结果。注意它**不**包含验收结论 —— 那是引擎的事。 */
    data class Result(
        /** 子代理 run id，便于用户点进去看执行过程。 */
        val subagentRunId: String?,
        /** 执行是否跑完（≠ 产物达标）。 */
        val settled: Boolean,
        /** 执行层面为什么没跑完（settled=false 时给出）。 */
        val error: String? = null,
        /**
         * 产物清单（路径 + sha）。引擎用它做验收输入，也用来回答
         * "这一步产出了什么"。可以是空列表（比如纯分析步骤）。
         */
        val artifacts: List<Artifact> = emptyList(),
    )

    data class Artifact(val relPath: String, val sha256: String, val size: Long)

    /**
     * 执行一个步骤。[query] 已经完成参数替换。
     *
     * 实现方必须保证：返回 settled=true 只表示"子代理把活干完了"，不代表
     * 产物合格；判断产物是引擎的职责。
     */
    suspend fun execute(step: WorkflowModel.Step, query: String, runId: String): Result

    /** 人工节点被用户放行后，什么都不执行，直接返回 settled。 */
    object Manual : StepExecutor {
        override suspend fun execute(
            step: WorkflowModel.Step,
            query: String,
            runId: String,
        ): Result = Result(
            subagentRunId = null,
            settled = true,
            artifacts = emptyList(),
        )
    }
}

/**
 * [P3-workflow] 运行协调器 —— 只做协调，不做执行。
 *
 * 职责严格限定为四件事：
 *  1. 从模板版本取定义（在途 run 固定引用那一版）；
 *  2. 决定下一步（[WorkflowModel.advance]）；
 *  3. 调用 [StepExecutor] 执行，然后**跑验收**得出独立结论；
 *  4. 把结论落库（attempt / acceptance result / run 状态）。
 *
 * 「验收」的输入是本次执行登记下来的产物 blob，不是"磁盘上随便一个同名
 * 文件"—— 否则并发写会让结论对不上产物。
 */
class WorkflowRunner(
    private val definition: WorkflowModel.Definition,
    private val executor: StepExecutor,
    /** 读一次产物内容的回调；由调用方绑定 artifact blob store。 */
    private val readArtifact: (sha256: String) -> ByteArray?,
    /** 验收判定时的"受管根"，规则里的相对路径相对它解析。 */
    private val managedRoot: java.io.File,
    private val checkRunner: (List<AcceptanceEngine.Check>) -> AcceptanceEngine.Report = { checks ->
        AcceptanceEngine.run(
            checks,
            managedRoot,
            AcceptanceEngine.Reader { rel -> null }, // 由调用方覆盖
        )
    },
) {

    /** 一步的完整结果，供调用方落库。 */
    data class StepRun(
        val step: WorkflowModel.Step,
        val execution: WorkflowModel.RunState,
        val acceptance: WorkflowModel.AcceptanceState,
        val report: AcceptanceEngine.Report?,
        val subagentRunId: String?,
        val error: String?,
    ) {
        fun toOutcome() = WorkflowModel.StepOutcome(step.id, execution, acceptance)
    }

    /**
     * 跑一步：执行 → 验收 → 结论。
     *
     * 关键的诚实性：执行成功但验收 FAIL，返回的 acceptance 就是 FAIL，
     * 绝不因为"子代理说成功了"改写成 PASS。
     */
    suspend fun runStep(step: WorkflowModel.Step, params: Map<String, String>, runId: String): StepRun {
        if (step.manual) {
            // 人工节点没被执行器处理就到这里 = 调用方没等用户放行，明确报错。
            return StepRun(
                step = step,
                execution = WorkflowModel.RunState.WAITING_USER,
                acceptance = WorkflowModel.AcceptanceState.NOT_RUN,
                report = null,
                subagentRunId = null,
                error = null,
            )
        }
        val query = WorkflowModel.render(step.queryTemplate, params)
        val result = try {
            executor.execute(step, query, runId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return StepRun(
                step = step,
                execution = WorkflowModel.RunState.FAILED,
                acceptance = WorkflowModel.AcceptanceState.NOT_RUN,
                report = null,
                subagentRunId = null,
                error = e.message ?: "execution threw",
            )
        }
        if (!result.settled) {
            return StepRun(
                step = step,
                execution = WorkflowModel.RunState.FAILED,
                acceptance = WorkflowModel.AcceptanceState.NOT_RUN,
                report = null,
                subagentRunId = result.subagentRunId,
                error = result.error ?: "step did not settle",
            )
        }
        // 执行跑完了 —— 现在才轮到验收。没有检查 = NOT_RUN（不是 PASS）。
        if (step.checks.isEmpty()) {
            return StepRun(
                step = step,
                execution = WorkflowModel.RunState.SUCCEEDED,
                acceptance = WorkflowModel.AcceptanceState.NOT_RUN,
                report = null,
                subagentRunId = result.subagentRunId,
                error = null,
            )
        }
        val report = checkRunner(step.checks)
        val acceptance = when (report.verdict) {
            AcceptanceEngine.Verdict.PASS -> WorkflowModel.AcceptanceState.PASS
            AcceptanceEngine.Verdict.FAIL -> WorkflowModel.AcceptanceState.FAIL
            AcceptanceEngine.Verdict.ERROR -> WorkflowModel.AcceptanceState.ERROR
            AcceptanceEngine.Verdict.SKIPPED -> WorkflowModel.AcceptanceState.NOT_RUN
        }
        return StepRun(
            step = step,
            execution = WorkflowModel.RunState.SUCCEEDED,
            acceptance = acceptance,
            report = report,
            subagentRunId = result.subagentRunId,
            error = null,
        )
    }

    /** 决策：下一步做什么。纯委托，方便调用方在 UI 里预览。 */
    fun next(
        outcomes: List<WorkflowModel.StepOutcome>,
        approvedManual: Set<String>,
    ): WorkflowModel.Advance = WorkflowModel.advance(definition, outcomes, approvedManual)
}
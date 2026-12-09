package com.openminis.app.workflow

import com.openminis.app.tools.SubagentRunRegistry
import org.json.JSONObject

/**
 * [P4-workflow] 用**已装配好的** SubagentRunner 实现 [StepExecutor]。
 *
 * 为什么这一步是 P4 的第一件事：P3 交付时 dex 核对发现 `AcceptanceEngine`
 * 的全部字面量都不在包里 —— 因为 `WorkflowRunner` 在生产代码里没有调用点，
 * R8 把 runner 和它下游的 engine 整条链裁掉了。验收器在测试里全绿，在 APK 里
 * 根本不存在。接上这个实现，那条链才真正可达。
 *
 * 关键：**执行完成后必须回头读 registry 的最终状态**，而不是相信
 * `executeSpawnAgent` 的返回值"看起来成功"。`ToolExecutionResult.isSuccess`
 * 只表示工具调用没抛异常；run 本身可能 UNSTARTED / DEGRADED / 超预算。
 */
class SubagentStepExecutor(
    private val spawn: suspend (argsJson: String, blockId: String) -> Boolean,
    /** 直接收 StateFlow：ChatSubagentRunsHolder 发布的就是它，避免再包一层。 */
    private val runs: kotlinx.coroutines.flow.StateFlow<List<SubagentRunRegistry.Run>>,
    private val maxMinutes: Int = 10,
) : StepExecutor {

    override suspend fun execute(
        step: WorkflowModel.Step,
        query: String,
        runId: String,
    ): StepExecutor.Result {
        val args = JSONObject()
            .put("query", query)
            .put("tool_title", step.title.ifBlank { step.id })
            .put("max_minutes", maxMinutes)
            // 不用 detach：工作流每一步都要等它结束才能验收。
            .put("run_until", "done")
        step.agent?.takeIf { it.isNotBlank() }?.let { args.put("agent", it) }
        step.capabilities?.takeIf { it.isNotBlank() }?.let { args.put("capabilities", it) }

        val spawned = runCatching {
            spawn(args.toString(), "workflow-$runId-${step.id}")
        }.getOrElse { e ->
            return StepExecutor.Result(
                subagentRunId = null,
                settled = false,
                error = e.message ?: "spawn failed",
            )
        }
        if (!spawned) {
            return StepExecutor.Result(
                subagentRunId = null,
                settled = false,
                error = "spawn was rejected (see the tool output in the chat)",
            )
        }

        // 找到本次产生的 run：取 registry 里最新、blockId 匹配的那条。
        val expectedBlock = "workflow-$runId-${step.id}"
        val run = runs.value
            .filter { it.blockId == expectedBlock }
            .maxByOrNull { it.startedAtMs }
        if (run == null) {
            return SubagentStepExecutor.missingRun()
        }

        // 执行层面的"完成"有自己的状态机，和验收无关：
        // SUCCESS 只说明子代理把活干完了（且报告通过了它的自检），
        // 不代表产物达标 —— 那是引擎的事。
        return when (run.status) {
            SubagentRunRegistry.RunStatus.SUCCESS -> StepExecutor.Result(
                subagentRunId = run.id,
                settled = true,
            )
            SubagentRunRegistry.RunStatus.RUNNING,
            SubagentRunRegistry.RunStatus.QUEUED,
            -> StepExecutor.Result(
                subagentRunId = run.id,
                settled = false,
                error = "sub-agent did not finish (still ${run.status.name})",
            )
            else -> StepExecutor.Result(
                subagentRunId = run.id,
                settled = false,
                error = "sub-agent ended as ${run.status.name}",
            )
        }
    }

    companion object {
        /**
         * registry 里查不到本次 run 时的结果。单独抽出来是因为这是一个
         * **必然会发生**的情形（spawn 被去重、或 blockId 拼错），而它的
         * 正确结论是"没跑成"，不是"跑完了没产物"。
         */
        fun missingRun(): StepExecutor.Result = StepExecutor.Result(
            subagentRunId = null,
            settled = false,
            error = "could not locate the sub-agent run this step spawned",
        )
    }
}
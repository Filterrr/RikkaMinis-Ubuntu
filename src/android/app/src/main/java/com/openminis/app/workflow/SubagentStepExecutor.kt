package com.openminis.app.workflow

import com.openminis.app.tools.SubagentRunRegistry
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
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
 *
 * [P4-workflow-fix] 两个生产级修复：
 *
 *  1. **必须等 run 到终态**。原来 `spawn(...)` 一返回就立刻 `runs.value`
 *     采样一次 —— 那时 run 刚注册成 QUEUED/RUNNING，甚至还没注册，于是
 *     每一步都判 `missingRun()` / `did not finish`，验收器一次都跑不到。
 *     现在用 `runs.first { 匹配 blockId 且终态 }` 挂起等待，并带超时。
 *
 *  2. **blockId 必须区分 attempt**。原来固定 `workflow-$runId-$stepId`，
 *     同一步重试会命中上一轮遗留的 SUCCESS run，把旧执行当成本次。现在
 *     由调用方传入带 attempt 号的 blockId。
 */
class SubagentStepExecutor(
    /**
     * 派发一次执行。**挂起**到子代理跑完（run_until=done），返回工具调用
     * 层面的成功位。返回 false 只说明"没派出去/工具报错"，不代表产物合格。
     */
    private val spawn: suspend (argsJson: String, blockId: String) -> Boolean,
    /** 直接收 StateFlow：ChatSubagentRunsHolder 发布的就是它，避免再包一层。 */
    private val runs: StateFlow<List<SubagentRunRegistry.Run>>,
    private val maxMinutes: Int = 10,
    /**
     * [P1-artifacts-fix] B 级来源登记：子代理跑完后把它**自己登记过**的产物
     * 写进成果库（来源 `SUBAGENT_REGISTER`，不冒充"工具写的"）。
     *
     * 之前 `recordRegisteredPath` 零调用，B 级链路是死代码 —— 子代理产出的
     * 文件在成果中心里根本不存在，用户只能自己去翻 `subagents/<runId>/`。
     * 挂在这里而不是 SubagentRunner 里：执行器已经拿着 run 的最终快照，
     * 不需要为了登记再去改那条最易错的运行链。
     */
    private val onArtifactsProduced: (suspend (runId: String, relPaths: List<String>) -> Unit)? = null,
) : StepExecutor {

    override suspend fun execute(
        step: WorkflowModel.Step,
        query: String,
        runId: String,
        attemptNo: Int,
    ): StepExecutor.Result {
        // 每次 attempt 一个独立 blockId：重试不会认领上一轮的 run。
        val expectedBlock = blockIdFor(runId, step.id, attemptNo)
        val args = JSONObject()
            .put("query", query)
            .put("tool_title", step.title.ifBlank { step.id })
            .put("max_minutes", maxMinutes)
            // 不用 detach：工作流每一步都要等它结束才能验收。
            .put("run_until", "done")
        step.agent?.takeIf { it.isNotBlank() }?.let { args.put("agent", it) }
        step.capabilities?.takeIf { it.isNotBlank() }?.let { args.put("capabilities", it) }

        val spawned = runCatching {
            spawn(args.toString(), expectedBlock)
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

        // 等这一步自己的 run 到终态。spawn 已挂起到执行结束，所以这里通常
        // 立刻就能拿到终态；但 registry 的终态写入是异步流，留一个兜底等待。
        // 超时是硬边界：宁可报 TIMED_OUT，也不能让页面永远 busy。
        val run = withTimeoutOrNull(TERMINAL_WAIT_MS) {
            runs.first { list -> list.any { it.blockId == expectedBlock && it.isSettled } }
        }?.filter { it.blockId == expectedBlock && it.isSettled }
            ?.maxByOrNull { it.startedAtMs }
            ?: runs.value.filter { it.blockId == expectedBlock }.maxByOrNull { it.startedAtMs }

        if (run == null) {
            // 必然会发生的情形（spawn 被去重、或 blockId 拼错），
            // 正确结论是"没跑成"，不是"跑完了没产物"。
            return missingRun(expectedBlock)
        }

        // 执行层面的"完成"有自己的状态机，和验收无关：
        // SUCCESS 只说明子代理把活干完了（且报告通过了它的自检），
        // 不代表产物达标 —— 那是引擎的事。
        return when (run.status) {
            SubagentRunRegistry.RunStatus.SUCCESS -> {
                // 先登记，再返回：验收要用到这些产物的 sha。
                if (onArtifactsProduced != null && run.artifacts.isNotEmpty()) {
                    // 注意：不能包 runCatching —— 里面是 suspend 调用，
                    // 编译期就会炸（上一轮 CI 抓过同类错）。
                    try {
                        onArtifactsProduced.invoke(run.id, run.artifacts)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // 登记失败不该让执行结果变成失败。
                    }
                }
                StepExecutor.Result(
                subagentRunId = run.id,
                settled = true,
                // [P4-workflow-fix] 把子代理**自己登记过**的产物带出去，
                // 让验收读本次 attempt 的内容而不是"磁盘上同名文件"。
                // 路径转成相对受管根的形式；sha/size 由调用方补齐（这里拿不到
                // 文件系统，纯逻辑层不碰 IO）。
                    artifacts = run.artifacts.map { raw ->
                        StepExecutor.Artifact(
                            relPath = raw,
                            sha256 = "",
                            size = 0L,
                        )
                    },
                )
            }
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
                error = "sub-agent ended as ${run.status.name}" +
                    (run.error?.let { ": $it" } ?: ""),
            )
        }
    }

    companion object {
        /** 终态等待上限：spawn 已阻塞到结束，这里只是兜住 registry 的异步落定。 */
        const val TERMINAL_WAIT_MS = 30_000L

        /** 一次 attempt 的唯一 blockId。 */
        fun blockIdFor(runId: String, stepId: String, attemptNo: Int): String =
            "workflow-$runId-$stepId-$attemptNo"

        /**
         * registry 里查不到本次 run 时的结果。单独抽出来是因为这是一个
         * **必然会发生**的情形（spawn 被去重、或 blockId 拼错），而它的
         * 正确结论是"没跑成"，不是"跑完了没产物"。
         */
        fun missingRun(blockId: String? = null): StepExecutor.Result = StepExecutor.Result(
            subagentRunId = null,
            settled = false,
            error = "could not locate the sub-agent run this step spawned" +
                (blockId?.let { " (blockId=$it)" } ?: ""),
        )
    }
}

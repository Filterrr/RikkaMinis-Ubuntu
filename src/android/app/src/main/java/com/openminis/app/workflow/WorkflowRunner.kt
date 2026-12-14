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
     *
     * [attemptNo] 是本次尝试的序号（从 1 起）。实现方**必须**把它纳入执行
     * 标识（例如子代理的 blockId）：同一步重试时不能认领上一轮的产物，
     * 否则"上一次成功"会被当成本次成功。
     */
    suspend fun execute(
        step: WorkflowModel.Step,
        query: String,
        runId: String,
        attemptNo: Int,
    ): Result

    /** 人工节点被用户放行后，什么都不执行，直接返回 settled。 */
    object Manual : StepExecutor {
        override suspend fun execute(
            step: WorkflowModel.Step,
            query: String,
            runId: String,
            attemptNo: Int,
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
    /**
     * [P4-workflow-fix] 子代理自己的产物目录（`workspace/subagents/<runId>/`）。
     *
     * 子代理被明确要求把交付物写在这里（`SubagentSkill.artifactsDirFor`），
     * 而验收根是会话 workspace —— 模板里写 `notes.md` 时，文件其实在
     * `subagents/<runId>/notes.md`，检查永远 FAIL。这不是用户配错，是
     * 两套根不一致。reader 先试受管根、再试这里，两边都能解析。
     *
     * null = 这一步没有子代理产物目录（人工节点、纯分析步骤）。
     */
    private val subagentRoot: (subagentRunId: String?) -> java.io.File? = { null },
    /**
     * [P1-artifacts-fix] C 级来源：执行前后各扫一次受管树，把"这次运行到底
     * 改了什么"落成变更集。
     *
     * 为什么必须有它：文件工具写会走 A 级登记，但 shell / 终端 / 后台 job
     * 写文件时事务层完全不知情。没有前后 diff，那些产物在成果中心里根本
     * 不存在 —— 用户只能自己 `ls`。
     *
     * 扫描有预算，被截断时结果标 PARTIAL，**不**声称"没有其它变化"。
     */
    private val captureChangeSet: (suspend (
        runId: String,
        from: Long,
        to: Long,
        before: com.openminis.app.artifacts.ArtifactTreeScan.Snapshot?,
        after: com.openminis.app.artifacts.ArtifactTreeScan.Snapshot?,
    ) -> Unit)? = null,
    /**
     * 扫一次受管树（由调用方实现，需要 Context）。null = 不做 C 级观测。
     *
     * 和 [captureChangeSet] 分开：这个只负责"看一眼现在的树长什么样"，
     * 落库是另一个回调的事。分开之后"执行前扫一次、执行后扫一次"才是
     * 两次真实观测，而不是把同一份结果 diff 自己（那样永远是空）。
     */
    private val snapshotTree: (() -> com.openminis.app.artifacts.ArtifactTreeScan.Snapshot?)? = null,
    /**
     * [P4-workflow-fix] 把执行器回报的产物路径解析成 (sha256, size)。
     *
     * 执行器是纯逻辑层，不碰文件系统；哈希和 blob 落盘由调用方（有 Context
     * 的那一侧）做。返回 null 的条目表示"路径不可用"，直接丢掉 —— 宁可
     * 让验收少一条输入（会 FAIL/ERROR），也不能拿一个假 sha 去比对。
     */
    private val resolveArtifacts: suspend (List<String>) -> List<StepExecutor.Artifact> = { emptyList() },
    /** On Android this resolves a blob without allocating the full file for bounded checks. */
    private val artifactFile: ((String) -> java.io.File?)? = null,
    /** 默认判定：直接对受管根跑引擎。调用方可覆盖（例如换成 manifest 读取）。 */
    private val checkRunner: suspend (List<AcceptanceEngine.Check>, AcceptanceEngine.Reader) -> AcceptanceEngine.Report =
        { checks, reader ->
            AcceptanceEngine.run(checks, managedRoot, reader)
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
        /**
         * [P4-workflow-fix] 本次 attempt 实际产出并登记过的产物（路径 + sha）。
         * 调用方用它落 `output_manifest_json`，也用来回答"这一步产出了什么"。
         */
        val artifacts: List<StepExecutor.Artifact> = emptyList(),
    ) {
        fun toOutcome() = WorkflowModel.StepOutcome(step.id, execution, acceptance)
    }

    /**
     * 跑一步：执行 → 验收 → 结论。
     *
     * 关键的诚实性：执行成功但验收 FAIL，返回的 acceptance 就是 FAIL，
     * 绝不因为"子代理说成功了"改写成 PASS。
     */
    suspend fun runStep(
        step: WorkflowModel.Step,
        params: Map<String, String>,
        runId: String,
        attemptNo: Int = 1,
    ): StepRun {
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
        // [P1-artifacts-fix] C 级来源的观测窗口：执行前记一个时间点，
        // 执行后再扫一次做 diff。扫描本身由调用方实现（要 Context）。
        val observedFrom = System.currentTimeMillis()
        val beforeSnapshot = snapshotTree?.let {
            try {
                it()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        val result = try {
            executor.execute(step, query, runId, attemptNo)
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
        // 无论 settled 与否都记一次观测：失败的那一步也可能写出了半成品，
        // 用户有权知道磁盘上多了什么。
        captureChangeSet?.let { capture ->
            try {
                val afterSnapshot = snapshotTree?.let {
                    try {
                        it()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
                capture(runId, observedFrom, System.currentTimeMillis(), beforeSnapshot, afterSnapshot)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // 观测失败不影响执行结论 —— 它只是"事后能回答改了什么"。
            }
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
        // [P4-workflow-fix] 先把本次产物解析出来（算 sha / 落 blob 由调用方做），
        // 无论这一步有没有配检查都要落清单：用户问的是"跑出了什么"。
        val resolved = result.artifacts.map { declared ->
            if (declared.sha256.isNotBlank()) declared
            else resolveArtifacts(listOf(declared.relPath)).firstOrNull()
                ?: StepExecutor.Artifact(declared.relPath, "", 0L)
        }.filter { it.sha256.isNotBlank() }
        if (step.checks.isEmpty()) {
            return StepRun(
                step = step,
                execution = WorkflowModel.RunState.SUCCEEDED,
                acceptance = WorkflowModel.AcceptanceState.NOT_RUN,
                report = null,
                subagentRunId = result.subagentRunId,
                error = null,
                artifacts = resolved,
            )
        }
        // [P4-workflow-fix] 验收读**本次 attempt 登记的产物**，不是"当前磁盘
        // 上随便一个同名文件"。执行器回报的 artifacts 带 sha+size，reader 优先
        // 按 sha 从 blob 取内容；取不到才退回按路径读（且仍走路径策略）。
        // 这样重跑、别的 attempt、外部写同名文件都不会让检查误判 PASS。
        val manifest = resolved.associateBy { it.relPath }
        val reader = object : AcceptanceEngine.Reader {
            override fun read(relPath: String): ByteArray? = load(relPath, null)
            override fun readLimited(relPath: String, maxBytes: Int): ByteArray? = load(relPath, maxBytes)

            private fun load(rel: String, limit: Int?): ByteArray? {
                val entry = manifest[rel]
                if (entry != null) {
                    if (limit != null && entry.size > limit) throw java.io.IOException("artifact exceeds limit")
                    if (limit != null && artifactFile != null) {
                        artifactFile.invoke(entry.sha256)?.takeIf { it.isFile }?.let { return readFile(it, limit) }
                    } else {
                        readArtifact(entry.sha256)?.let { return it }
                    }
                }
                fun resolve(base: java.io.File) = com.openminis.app.artifacts.ArtifactPathPolicy
                    .resolveWithin(base, rel)?.takeIf { it.isFile }
                val file = resolve(managedRoot) ?: subagentRoot(result.subagentRunId)?.let(::resolve) ?: return null
                return readFile(file, limit)
            }
        }
        val report = checkRunner(step.checks, reader)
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
            artifacts = resolved,
        )
    }

    /** A size check alone is insufficient: a writer could append while we read. */
    private fun readFile(file: java.io.File, limit: Int?): ByteArray {
        if (limit == null) return file.readBytes()
        if (file.length() > limit) throw java.io.IOException("file exceeds check limit")
        return file.inputStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > limit) throw java.io.IOException("file exceeds check limit")
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
    }

    /** 决策：下一步做什么。纯委托，方便调用方在 UI 里预览。 */
    fun next(
        outcomes: List<WorkflowModel.StepOutcome>,
        approvedManual: Set<String>,
    ): WorkflowModel.Advance = WorkflowModel.advance(definition, outcomes, approvedManual)
}
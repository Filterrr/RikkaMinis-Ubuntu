package com.openminis.app.ui.workflow

import android.content.Context
import com.openminis.app.artifacts.ArtifactBlobStore
import com.openminis.app.artifacts.ArtifactPathPolicy
import com.openminis.app.artifacts.ArtifactRecorder
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.WorkflowRunEntity
import com.openminis.app.data.db.AcceptanceResultEntity
import com.openminis.app.data.db.WorkflowStepAttemptEntity
import com.openminis.app.data.db.WorkflowTemplateEntity
import com.openminis.app.logging.AppLogger
import com.openminis.app.workflow.AcceptanceEngine
import com.openminis.app.workflow.WorkflowModel
import com.openminis.app.workflow.WorkflowCommand
import com.openminis.app.workflow.WorkflowCodec
import com.openminis.app.workflow.WorkflowTemplateStore
import com.openminis.app.workflow.WorkflowRunner
import com.openminis.app.workflow.StepExecutor
import com.openminis.app.workflow.SubagentStepExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * [P3-workflow] 模板详情：看步骤 + 看验收规则 + 保存为新版本 + 启动 run。
 *
 * 刻意不在这里执行步骤：执行需要 ChatViewModel 那套 SubagentRunner 装配，
 * 而模板页不该依赖它。启动只负责落库一个 READY 的 run，执行由运行页驱动。
 */
class WorkflowTemplateDetailViewModel(
    private val context: Context,
    private val templateId: String,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val template: WorkflowTemplateEntity? = null,
        val definition: WorkflowModel.Definition? = null,
        val error: String? = null,
        val message: String? = null,
        val starting: Boolean = false,
        val saving: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val db by lazy { AppDatabase.getInstance(context.applicationContext) }
    private val store by lazy {
        WorkflowTemplateStore(context.applicationContext, db.workflowDao())
    }

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val template = store.get(templateId)
                    template to template?.let { store.definition(it.id, it.currentVersion) }
                }
            }
            result.fold(
                onSuccess = { (template, definition) ->
                    _state.value = _state.value.copy(
                        loading = false,
                        template = template,
                        definition = definition,
                        // 定义解不出来要说清，不能让页面显示"0 个步骤"装作正常。
                        error = if (template != null && definition == null) {
                            "模板定义损坏，无法解码（不猜内容）"
                        } else {
                            null
                        },
                    )
                },
                onFailure = {
                    AppLogger.warning(TAG, "template detail failed id=$templateId: ${it.message}")
                    _state.value = _state.value.copy(
                        loading = false,
                        error = it.message ?: "failed to read template",
                    )
                },
            )
        }
    }

    /**
     * [P4-workflow-fix] 编辑模板的**唯一**入口。
     *
     * 原来这个方法在整棵树里零调用 —— 模板页只读，用户永远改不了内置模板
     * 的步骤/检查，"可复用模板"实际只能用那一个写死的默认模板。
     *
     * 编辑永远产生新版本（[WorkflowTemplateStore.saveNewVersion] 保证），
     * 在途 run 固定引用旧版本，所以改模板不会影响已经跑起来的运行。
     */
    fun saveDefinition(definition: WorkflowModel.Definition) {
        viewModelScope.launch {
            _state.value = _state.value.copy(saving = true, error = null, message = null)
            val outcome = withContext(Dispatchers.IO) {
                store.saveNewVersion(templateId, definition)
            }
            _state.value = when (outcome) {
                is WorkflowTemplateStore.Result.Ok ->
                    _state.value.copy(
                        saving = false,
                        message = "已保存为 v${outcome.value.currentVersion}",
                    )
                is WorkflowTemplateStore.Result.Rejected ->
                    _state.value.copy(saving = false, error = outcome.reason)
            }
            refresh()
        }
    }

    fun updateChecks(step: WorkflowModel.Step, checks: List<AcceptanceEngine.Check>) {
        val state = _state.value
        val definition = state.definition ?: return
        if (step.manual || state.saving || state.loading || step !in definition.steps) return
        saveDefinition(definition.copy(steps = definition.steps.map { if (it == step) it.copy(checks = checks) else it }))
    }

    /** 把某一步的任务模板改成新文本，存成新版本。 */
    fun updateStepQuery(stepId: String, query: String) {
        val definition = _state.value.definition ?: return
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _state.value = _state.value.copy(error = "步骤 ${stepId} 的任务不能为空")
            return
        }
        saveDefinition(
            definition.copy(
                steps = definition.steps.map {
                    if (it.id == stepId) it.copy(queryTemplate = trimmed) else it
                },
            ),
        )
    }

    /**
     * 启动一次运行。`ownerSessionId` 是当前会话；没有会话（从设置进来）时
     * 用空串占位并明确提示"需要先打开一个会话" —— 因为产物归属必须有会话。
     */
    fun startRun(ownerSessionId: String, paramsJson: String?, onStarted: (String) -> Unit) {
        val definition = _state.value.definition
        if (definition == null) {
            _state.value = _state.value.copy(error = "模板定义不可用，无法启动")
            return
        }
        if (ownerSessionId.isBlank()) {
            _state.value = _state.value.copy(error = "请先在某个会话里启动（产物要归到这个会话）")
            return
        }
        // [P2-workflow-input] 模板声明了必需参数就必须先填。原来固定传 null，
        // 于是 `{{topic}}` 原样进了子代理任务，run 却已经写进 READY —— 修好
        // 首步阻塞之后这会把一句没头没尾的任务真的发出去。
        val supplied = workflowParams(paramsJson)
        val missing = WorkflowModel.missingParams(definition, supplied)
        if (missing.isNotEmpty()) {
            _state.value = _state.value.copy(
                error = "还有参数没填：" + missing.joinToString("、"),
            )
            return
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(starting = true, error = null, message = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val dao = db.workflowDao()
                    val template = store.get(templateId) ?: error("模板不存在")
                    val id = UUID.randomUUID().toString()
                    val now = System.currentTimeMillis()
                    dao.insertRun(
                        WorkflowRunEntity(
                            id = id,
                            templateId = template.id,
                            // 固定引用**当前版本**：之后编辑模板不影响这次运行。
                            templateVersion = template.currentVersion,
                            ownerSessionId = ownerSessionId,
                            projectId = null,
                            paramsJson = paramsJson,
                            state = WorkflowModel.RunState.READY.wire,
                            acceptanceState = WorkflowModel.AcceptanceState.NOT_RUN.wire,
                            budgetJson = null,
                            createdAt = now,
                            startedAt = null,
                            finishedAt = null,
                            lastError = null,
                        ),
                    )
                    id
                }
            }
            result.fold(
                onSuccess = { runId ->
                    _state.value = _state.value.copy(starting = false)
                    onStarted(runId)
                },
                onFailure = {
                    AppLogger.warning(TAG, "start run failed: ${it.message}")
                    _state.value = _state.value.copy(
                        starting = false,
                        error = it.message ?: "启动失败",
                    )
                },
            )
        }
    }

    companion object {
        private const val TAG = "WorkflowTemplateDetailVM"
    }
}

/**
 * [P3-workflow] 一次运行的页面：看每步的执行/验收、放行人工节点。
 *
 * 刻意不提供"跳过某一步"：串行模板里每一步的验收输入都是前一步的产物，
 * 跳步等于让验收拿不到东西，那会产出一堆 ERROR 而不是"省事"。
 */
class WorkflowRunViewModel(
    private val context: Context,
    private val runId: String,
    /**
     * [P4-workflow] 真正执行一步的能力。null = 无法执行（例如从设置页进入、
     * 或调用方没接 runner）。
     *
     * 为什么由外部注入而不是在这里 new：SubagentRunner 的装配需要
     * context+scheduler+registry+orchestration+Deps 五件套，已经在
     * ChatViewModel 里装了一份。再装一份就是复制最易错的那部分。
     */
    private val executorFactory: ((ownerSessionId: String) -> StepExecutor?)? = null,
) : ViewModel() {

    data class StepRow(
        val step: WorkflowModel.Step,
        val execution: WorkflowModel.RunState,
        val acceptance: WorkflowModel.AcceptanceState,
        val attempts: Int,
        val resultDetails: List<String>,
        val lastError: String?,
    )

    data class UiState(
        val loading: Boolean = true,
        val run: WorkflowRunEntity? = null,
        val steps: List<StepRow> = emptyList(),
        val next: WorkflowModel.Advance? = null,
        val error: String? = null,
        val message: String? = null,
        val busy: Boolean = false,
        val commandApproval: WorkflowModel.Step? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val db by lazy { AppDatabase.getInstance(context.applicationContext) }

    init {
        reload()
    }

    fun refresh() {
        if (_state.value.busy || _state.value.loading) return
        reload()
    }

    // Transition directly from writing to reading. Do not expose an idle
    // snapshot of the old step while the database still has the old run.
    private fun reload() {
        _state.value = _state.value.copy(loading = true, busy = false, error = null)
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { load() }
            }
            result.fold(
                onSuccess = { payload ->
                    if (payload == null) {
                        _state.value = _state.value.copy(loading = false, error = "运行记录不存在")
                        return@fold
                    }
                    val (loadedRun, definition, rows) = payload
                    var run = loadedRun
                    val outcomes = rows.map {
                        WorkflowModel.StepOutcome(it.step.id, it.execution, it.acceptance)
                    }
                    val approved = rows.filter { it.step.manual && it.execution == WorkflowModel.RunState.SUCCEEDED }
                        .map { it.step.id }
                        .toSet()
                    val next = definition?.let { WorkflowModel.advance(it, outcomes, approved) }
                    // 最后一步（含人工确认）结束后没有“下一步”按钮，必须在这里收尾。
                    if (next == WorkflowModel.Advance.Done &&
                        !WorkflowModel.RunState.fromWire(run.state).isTerminal
                    ) {
                        val now = System.currentTimeMillis()
                        withContext(Dispatchers.IO) {
                            db.workflowDao().updateRun(
                                runId, WorkflowModel.RunState.SUCCEEDED.wire, run.acceptanceState,
                                run.startedAt ?: now, now, null,
                            )
                        }
                        run = run.copy(state = WorkflowModel.RunState.SUCCEEDED.wire,
                            startedAt = run.startedAt ?: now, finishedAt = now, lastError = null)
                    }
                    _state.value = _state.value.copy(
                        loading = false,
                        run = run,
                        steps = rows,
                        next = if (WorkflowModel.RunState.fromWire(run.state).isTerminal &&
                            next != WorkflowModel.Advance.Done
                        ) WorkflowModel.Advance.Blocked(run.lastError ?: "这次运行已经结束（${run.state}）", null)
                        else next,
                    )
                },
                onFailure = {
                    AppLogger.warning(TAG, "run detail failed id=$runId: ${it.message}")
                    _state.value = _state.value.copy(
                        loading = false,
                        error = it.message ?: "failed to read run",
                    )
                },
            )
        }
    }

    /**
     * suspend：`getVersion` 是 suspend。上一版这里写成普通函数，CI 直接报
     * "should be called only from a coroutine" —— 和 P2 在 buildSystemPrompt
     * 里读库是同一个错。凡是碰 DAO 的读，必须在协程里。
     */
    private suspend fun definitionOf(run: WorkflowRunEntity): WorkflowModel.Definition? {
        val version = db.workflowDao().getVersion(run.templateId, run.templateVersion)
        return version?.let { WorkflowCodec.decode(it.definitionJson) }
    }

    private suspend fun load(): Triple<WorkflowRunEntity, WorkflowModel.Definition?, List<StepRow>>? {
        val dao = db.workflowDao()
        val run = dao.getRun(runId) ?: return null
        val definition = definitionOf(run)
        if (definition == null) return Triple(run, null, emptyList())
        val attempts = dao.attempts(runId)
        val results = dao.results(runId)
        val rows = definition.steps.map { step ->
            val stepAttempts = attempts.filter { it.stepId == step.id }
            val latest = stepAttempts.maxByOrNull { it.attemptNo }
            val stepResults = results.filter { it.stepId == step.id }
            StepRow(
                step = step,
                execution = latest?.let { WorkflowModel.RunState.fromWire(it.state) }
                    ?: WorkflowModel.RunState.PENDING,
                // [P4-workflow-fix] 验收结论按**本次 attempt 的全部检查**聚合，
                // 不能取"最后一条结果"。
                //
                // 原来取 lastOrNull()：一条 FAIL + 一条 PASS 的步骤，第二次
                // 点"执行这一步"会读到那行 PASS 直接放行下游 —— 必需检查的
                // FAIL 被静默吞掉。现在：任一 FAIL > 任一 ERROR > 有结果才算
                // 有结论 > 没结果 = NOT_RUN（不是 PASS）。
                acceptance = aggregateAcceptance(
                    stepResults.filter { latest == null || it.attemptNo == null || it.attemptNo == latest.attemptNo }
                        .ifEmpty { stepResults },
                ),
                attempts = stepAttempts.size,
                resultDetails = stepResults.map {
                    "${it.checkId}: ${it.verdict}" + (it.detail?.let { d -> " — $d" } ?: "")
                },
                lastError = latest?.error,
            )
        }
        return Triple(run, definition, rows)
    }

    /**
     * 把一个 attempt 的全部验收行聚合成一个结论。
     *
     * 优先级：FAIL > ERROR > PASS > NOT_RUN。FAIL 优先于 ERROR 是刻意的：
     * 用户先要知道"产物不达标"，而不是"有条检查没测成"。
     */
    private fun aggregateAcceptance(
        results: List<AcceptanceResultEntity>,
    ): WorkflowModel.AcceptanceState {
        if (results.isEmpty()) return WorkflowModel.AcceptanceState.NOT_RUN
        val verdicts = results.map { acceptanceOf(it.verdict) }
        return when {
            verdicts.any { it == WorkflowModel.AcceptanceState.FAIL } -> WorkflowModel.AcceptanceState.FAIL
            verdicts.any { it == WorkflowModel.AcceptanceState.ERROR } -> WorkflowModel.AcceptanceState.ERROR
            // 有 PASS 且没有 FAIL/ERROR 就是通过；SKIPPED（非必需规则）不挡。
            verdicts.any { it == WorkflowModel.AcceptanceState.PASS } -> WorkflowModel.AcceptanceState.PASS
            // 全是 SKIPPED：一条都没真跑，不能算通过。
            else -> WorkflowModel.AcceptanceState.NOT_RUN
        }
    }

    private fun acceptanceOf(verdict: String): WorkflowModel.AcceptanceState =
        when (verdict.uppercase()) {
            "PASS" -> WorkflowModel.AcceptanceState.PASS
            "FAIL" -> WorkflowModel.AcceptanceState.FAIL
            "ERROR" -> WorkflowModel.AcceptanceState.ERROR
            else -> WorkflowModel.AcceptanceState.NOT_RUN
        }

    /** 人工节点放行。只有真正 WAITING_USER 的步骤允许。 */
    /**
     * [P4-workflow] 推进一步：执行 → 验收 → 落库。
     *
     * 这是让 P3 的 `WorkflowRunner` / `AcceptanceEngine` 真正可达的唯一入口。
     * 没有它，那两个类在 dex 里根本不存在（R8 会整条链裁掉）。
     *
     * 每一步的写入都分开且显式：
     *  - attempt 行记**执行**结果；
     *  - acceptance_results 记**验收**结论（每条检查一行，不覆盖）；
     *  - run 行更新执行/验收两个状态列。
     */
    fun advanceOneStep() {
        if (_state.value.commandApproval == null) advance(null)
    }

    fun answerCommandApproval(approved: Boolean) {
        val pending = _state.value.commandApproval ?: return
        _state.value = _state.value.copy(commandApproval = null)
        if (approved) advance(pending)
    }

    private fun advance(approvedStep: WorkflowModel.Step?) {
        val run = _state.value.run ?: return
        if (_state.value.busy || _state.value.loading) return
        // [P4-workflow-fix] 终态 run 不许再推进。没有这道门，一次 FAILED 之后
        // 再点一次就会拿旧的 acceptance 行重新算，把已经失败的 run 续下去。
        val state = WorkflowModel.RunState.fromWire(run.state)
        if (state.isTerminal) {
            _state.value = _state.value.copy(
                error = "这次运行已经结束（${state.wire}），不能再执行下一步",
            )
            return
        }
        val factory = executorFactory
        if (factory == null) {
            _state.value = _state.value.copy(
                error = "无法执行：这个页面没有接上执行器（请从会话里启动）",
            )
            return
        }
        _state.value = _state.value.copy(busy = true, error = null, message = null)
        viewModelScope.launch {
            // 读定义是 suspend（DAO）；所以整套决策都在协程里做。
            val definition = runDefinition()
            if (definition == null) {
                _state.value = _state.value.copy(busy = false, error = "模板定义不可用")
                return@launch
            }
            val stepOutcomes = _state.value.steps.map {
                WorkflowModel.StepOutcome(it.step.id, it.execution, it.acceptance)
            }
            val approved = _state.value.steps
                .filter { it.step.manual && it.execution == WorkflowModel.RunState.SUCCEEDED }
                .map { it.step.id }
                .toSet()
            val step = when (val next = WorkflowModel.advance(definition, stepOutcomes, approved)) {
                is WorkflowModel.Advance.Next -> next.step
                is WorkflowModel.Advance.WaitUser -> {
                    _state.value = _state.value.copy(busy = false, message = "这一步需要你确认")
                    return@launch
                }
                is WorkflowModel.Advance.Done -> {
                    finishRun(null)
                    return@launch
                }
                is WorkflowModel.Advance.Blocked -> {
                    finishRun(next.reason)
                    return@launch
                }
            }
            // Ask before starting an attempt. Approval is consumed once and bound to this
            // exact, reloaded step (including its paths/specs), never to a template or session.
            val commands = step.checks.filter { it.required && it.kind == AcceptanceEngine.Kind.COMMAND_EXIT }
            if (commands.size > 4 || commands.any { WorkflowCommand.Preset.find(it.spec) == null || it.relPath.isNullOrBlank() }) {
                _state.value = _state.value.copy(busy = false, error = "命令检查需要合法预设和相对路径，每步最多 4 条")
                return@launch
            }
            if (commands.isNotEmpty() && approvedStep != step) {
                _state.value = _state.value.copy(busy = false, commandApproval = step)
                return@launch
            }
            val approvedRunner = if (commands.isNotEmpty() && approvedStep == step) {
                WorkflowCommand.approvedRunner(context.cacheDir)
            } else null
            val executor = factory(run.ownerSessionId)
            if (executor == null) {
                _state.value = _state.value.copy(busy = false, error = "执行器不可用")
                return@launch
            }
            val dao = db.workflowDao()
            val now = System.currentTimeMillis()
            val attemptNo = dao.nextAttemptNo(runId, step.id)
            val attemptId = UUID.randomUUID().toString()
            dao.insertAttempt(
                WorkflowStepAttemptEntity(
                    id = attemptId,
                    runId = runId,
                    stepId = step.id,
                    attemptNo = attemptNo,
                    executionKind = if (step.manual) "MANUAL" else "SUBAGENT",
                    subagentRunId = null,
                    inputSha256 = null,
                    outputManifestJson = null,
                    state = WorkflowModel.RunState.RUNNING.wire,
                    idempotencyKey = null,
                    startedAt = now,
                    finishedAt = null,
                    error = null,
                ),
            )
            val params = run.paramsJson?.let { parseParams(it) } ?: emptyMap()
            val root = ArtifactRecorder.sessionWorkspaceRoot(context, run.ownerSessionId)
            val runner = WorkflowRunner(
                definition = definition,
                executor = executor,
                // 按 sha 从 blob 读：那是执行当时登记的内容，和磁盘后来被
                // 改成什么样无关。
                readArtifact = { sha ->
                    runCatching {
                        ArtifactBlobStore(ArtifactRecorder.blobRoot(context)).read(sha)
                    }.getOrNull()
                },
                artifactFile = { sha ->
                    runCatching { ArtifactBlobStore(ArtifactRecorder.blobRoot(context)).fileFor(sha) }.getOrNull()
                },
                managedRoot = root,
                // [P4-workflow-fix] 子代理把交付物写在 workspace/subagents/<runId>/，
                // 而验收根是会话 workspace —— 模板里写 `notes.md` 时两边对不上，
                // 检查永远 FAIL。这里把子代理目录也交给 reader 做回落。
                // [P1-artifacts-fix] C 级来源：执行前后扫一次受管树，
                // 把 shell/终端/后台 job 写出来的文件补成成果。
                snapshotTree = {
                    com.openminis.app.artifacts.ArtifactTreeScan.scan(root)
                },
                captureChangeSet = { stepRunId, from, to, before, after ->
                    if (before != null && after != null) {
                        val repo = com.openminis.app.artifacts.ArtifactRepository(
                            db.artifactDao(),
                            ArtifactBlobStore(ArtifactRecorder.blobRoot(context)),
                        )
                        repo.recordScanDiff(
                            sessionId = run.ownerSessionId,
                            projectId = run.projectId,
                            rootKind = com.openminis.app.artifacts.ArtifactRootKind.SESSION_WORKSPACE,
                            root = root,
                            diff = com.openminis.app.artifacts.ArtifactTreeScan.diff(before, after),
                            runId = stepRunId,
                            observedFrom = from,
                            observedTo = to,
                        )
                    }
                },
                subagentRoot = { subagentRunId ->
                    subagentRunId?.takeIf { it.isNotBlank() }?.let {
                        File(root, "subagents/$it")
                    }
                },
                // 执行器只给相对路径；这里算 sha、把内容落进 blob，并登记成
                // 成果（来源 SUBAGENT_REGISTER，不冒充"工具写的"）。
                resolveArtifacts = { relPaths ->
                    val blobs = ArtifactBlobStore(ArtifactRecorder.blobRoot(context))
                    val repo = com.openminis.app.artifacts.ArtifactRepository(
                        db.artifactDao(),
                        blobs,
                    )
                    relPaths.mapNotNull { raw ->
                        val rel = com.openminis.app.artifacts.ArtifactPathPolicy
                            .normalizeRelative(raw)
                            ?: return@mapNotNull null
                        val file = ArtifactPathPolicy.resolveWithin(root, rel)
                            ?.takeIf { it.isFile }
                            ?: return@mapNotNull null
                        val sha = runCatching { blobs.sha256(file) }.getOrNull()
                            ?: return@mapNotNull null
                        // 登记失败不影响本次验收输入：sha 已经算出来了，
                        // 少一条成果记录比让整步失败要好。
                        try {
                            repo.recordRegisteredPath(
                                sessionId = run.ownerSessionId,
                                projectId = run.projectId,
                                rootKind = com.openminis.app.artifacts.ArtifactRootKind.SESSION_WORKSPACE,
                                relPath = rel,
                                file = file,
                                runId = runId,
                            )
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLogger.warning(TAG, "artifact register failed for $rel: ${e.message}")
                        }
                        StepExecutor.Artifact(rel, sha, file.length())
                    }
                },
            ) { checks, reader ->
                withContext(Dispatchers.IO) {
                    AcceptanceEngine.run(checks, root, reader, approvedRunner)
                }
            }
            val result = runner.runStep(step, params, runId, attemptNo)
            val finished = System.currentTimeMillis()
            // 执行结果先落 attempt。
            dao.finishAttempt(
                id = attemptId,
                state = result.execution.wire,
                finishedAt = finished,
                error = result.error,
                subagentRunId = result.subagentRunId,
                // 产物清单落库：事后能回答"这次 attempt 到底产出了什么"，
                // 而不是只能重新扫一遍磁盘。
                manifest = result.artifacts.takeIf { it.isNotEmpty() }?.let { list ->
                    org.json.JSONArray().apply {
                        for (a in list) {
                            put(
                                org.json.JSONObject()
                                    .put("relPath", a.relPath)
                                    .put("sha256", a.sha256)
                                    .put("size", a.size),
                            )
                        }
                    }.toString()
                },
            )
            // 验收结论逐条落库（不覆盖：重验要多行，历史要留得住）。
            // [P4-workflow-fix] 没配检查的步骤也要落一行，否则页面上"这一步
            // 跑完了"和"这一步没验收"完全没法区分（两列都空着）。
            val outcomes = result.report?.outcomes.orEmpty()
            if (outcomes.isEmpty()) {
                dao.insertResult(
                    AcceptanceResultEntity(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepId = step.id,
                        attemptNo = attemptNo,
                        checkId = "__no_checks__",
                        checkVersion = run.templateVersion,
                        verdict = AcceptanceEngine.Verdict.SKIPPED.name,
                        evidenceSha256 = null,
                        detail = "这一步没有配置验收规则：跑完 ≠ 通过",
                        checkedAt = finished,
                    ),
                )
            }
            outcomes.forEach { outcome ->
                dao.insertResult(
                    AcceptanceResultEntity(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepId = step.id,
                        attemptNo = attemptNo,
                        checkId = outcome.checkId,
                        checkVersion = run.templateVersion,
                        verdict = outcome.verdict.name,
                        evidenceSha256 = outcome.evidenceSha256,
                        detail = outcome.detail,
                        checkedAt = finished,
                    ),
                )
            }
            val blocked = step.required && (result.execution != WorkflowModel.RunState.SUCCEEDED ||
                result.acceptance == WorkflowModel.AcceptanceState.FAIL ||
                result.acceptance == WorkflowModel.AcceptanceState.ERROR)
            if (blocked) {
                finishRun(
                    "步骤 ${step.id} 未通过：" + when {
                        result.execution != WorkflowModel.RunState.SUCCEEDED ->
                            "执行 ${result.execution.wire}"
                        result.acceptance == WorkflowModel.AcceptanceState.FAIL -> "验收 FAIL"
                        else -> "验收 ERROR（没测成，不是不达标）"
                    },
                )
            } else {
                reload()
            }
        }
    }

    private fun parseParams(json: String): Map<String, String> = workflowParams(json)

    private suspend fun runDefinition(): WorkflowModel.Definition? = withContext(Dispatchers.IO) {
        db.workflowDao().getRun(runId)?.let { definitionOf(it) }
    }

    // Await the write on the advancing coroutine. A second, earlier refresh
    // could otherwise publish READY after the FAILED snapshot and strand the UI.
    private suspend fun finishRun(reason: String?) {
        try {
            withContext(Dispatchers.IO) {
                val dao = db.workflowDao()
                val run = checkNotNull(dao.getRun(runId)) { "运行记录不存在" }
                val now = System.currentTimeMillis()
                dao.updateRun(
                    id = runId,
                    state = if (reason == null) {
                        WorkflowModel.RunState.SUCCEEDED.wire
                    } else {
                        WorkflowModel.RunState.FAILED.wire
                    },
                    acceptanceState = run.acceptanceState,
                    startedAt = run.startedAt ?: now,
                    finishedAt = now,
                    lastError = reason,
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.warning(TAG, "terminal write failed id=$runId: ${e.javaClass.simpleName}")
            _state.value = UiState(loading = false, error = "保存运行结果失败，请刷新后核对")
            return
        }
        reload()
    }

    fun approveManual(stepId: String) {
        if (_state.value.busy || _state.value.loading) return
        val run = _state.value.run ?: return
        if (WorkflowModel.RunState.fromWire(run.state).isTerminal) return
        // [P4-workflow-fix] 只有"真的是人工节点、且当前轮到它等用户"才能放行。
        // 原来无条件插一条 SUCCEEDED 的 MANUAL attempt：任何步骤都能被这样
        // 跳过，被跳过的那步没有验收行 → NOT_RUN → 下游照跑。
        val step = _state.value.steps.firstOrNull { it.step.id == stepId }
        if (step == null) {
            _state.value = _state.value.copy(error = "没有这个步骤：$stepId")
            return
        }
        if (!step.step.manual) {
            _state.value = _state.value.copy(error = "步骤 $stepId 不是人工节点，不能放行")
            return
        }
        if (_state.value.next !is WorkflowModel.Advance.WaitUser) {
            _state.value = _state.value.copy(error = "当前不是等待用户确认的状态")
            return
        }
        val waiting = _state.value.next as WorkflowModel.Advance.WaitUser
        if (waiting.step.id != stepId) {
            _state.value = _state.value.copy(error = "当前等待的是 ${waiting.step.id}，不是 $stepId")
            return
        }
        _state.value = _state.value.copy(busy = true, error = null, message = null)
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val dao = db.workflowDao()
                    val attemptNo = dao.nextAttemptNo(runId, stepId)
                    val now = System.currentTimeMillis()
                    dao.insertAttempt(
                        WorkflowStepAttemptEntity(
                            id = UUID.randomUUID().toString(),
                            runId = runId,
                            stepId = stepId,
                            attemptNo = attemptNo,
                            executionKind = "MANUAL",
                            subagentRunId = null,
                            inputSha256 = null,
                            outputManifestJson = null,
                            state = WorkflowModel.RunState.SUCCEEDED.wire,
                            idempotencyKey = null,
                            startedAt = now,
                            finishedAt = now,
                            error = null,
                        ),
                    )
                }
            }
            result.fold(
                onSuccess = {
                    _state.value = _state.value.copy(message = "已放行")
                    reload()
                },
                onFailure = {
                    AppLogger.warning(TAG, "approve failed: ${it.message}")
                    _state.value = _state.value.copy(busy = false, error = it.message ?: "放行失败")
                },
            )
        }
    }

    companion object {
        private const val TAG = "WorkflowRunVM"

        /** 给 UI 用的验收 verdict 文案（复用引擎的枚举，避免两处各写一套）。 */
        fun verdictLabel(kind: AcceptanceEngine.Verdict): String = kind.name
    }
}

/**
 * [P2-workflow-input] 运行参数 JSON → Map。空串/null 视为"没给参数"，
 * 由 [WorkflowModel.missingParams] 决定能不能启动。
 */
internal fun workflowParams(json: String?): Map<String, String> {
    if (json.isNullOrBlank()) return emptyMap()
    return runCatching {
        val obj = org.json.JSONObject(json)
        obj.keys().asSequence().associateWith { obj.optString(it, "") }
    }.getOrNull() ?: emptyMap()
}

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

    fun saveDefinition(definition: WorkflowModel.Definition) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                store.saveNewVersion(templateId, definition)
            }
            _state.value = when (outcome) {
                is WorkflowTemplateStore.Result.Ok ->
                    _state.value.copy(message = "已保存为 v${outcome.value.currentVersion}")
                is WorkflowTemplateStore.Result.Rejected ->
                    _state.value.copy(error = outcome.reason)
            }
            refresh()
        }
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
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val db by lazy { AppDatabase.getInstance(context.applicationContext) }

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) { load() }
            }
            result.fold(
                onSuccess = { payload ->
                    if (payload == null) {
                        _state.value = _state.value.copy(loading = false, error = "运行记录不存在")
                        return@fold
                    }
                    val (run, definition, rows) = payload
                    val outcomes = rows.map {
                        WorkflowModel.StepOutcome(it.step.id, it.execution, it.acceptance)
                    }
                    val approved = rows.filter { it.step.manual && it.execution == WorkflowModel.RunState.SUCCEEDED }
                        .map { it.step.id }
                        .toSet()
                    _state.value = _state.value.copy(
                        loading = false,
                        run = run,
                        steps = rows,
                        // 定义已经在 load() 里取过一份，这里不再二次查库。
                        next = definition?.let {
                            WorkflowModel.advance(it, outcomes, approved)
                        },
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
                // 验收结论以**最后一条结果**为准；没有结果就是 NOT_RUN（不是 PASS）。
                acceptance = stepResults.lastOrNull()?.let { acceptanceOf(it.verdict) }
                    ?: WorkflowModel.AcceptanceState.NOT_RUN,
                attempts = stepAttempts.size,
                resultDetails = stepResults.map {
                    "${it.checkId}: ${it.verdict}" + (it.detail?.let { d -> " — $d" } ?: "")
                },
                lastError = latest?.error,
            )
        }
        return Triple(run, definition, rows)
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
        val run = _state.value.run ?: return
        if (_state.value.busy) return
        val factory = executorFactory
        if (factory == null) {
            _state.value = _state.value.copy(
                error = "无法执行：这个页面没有接上执行器（请从会话里启动）",
            )
            return
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, error = null, message = null)
            // 读定义是 suspend（DAO）；所以整套决策都在协程里做。
            val definition = runDefinition()
            if (definition == null) {
                _state.value = _state.value.copy(busy = false, error = "模板定义不可用")
                return@launch
            }
            val outcomes = _state.value.steps.map {
                WorkflowModel.StepOutcome(it.step.id, it.execution, it.acceptance)
            }
            val approved = _state.value.steps
                .filter { it.step.manual && it.execution == WorkflowModel.RunState.SUCCEEDED }
                .map { it.step.id }
                .toSet()
            val step = when (val next = WorkflowModel.advance(definition, outcomes, approved)) {
                is WorkflowModel.Advance.Next -> next.step
                is WorkflowModel.Advance.WaitUser -> {
                    _state.value = _state.value.copy(busy = false, message = "这一步需要你确认")
                    return@launch
                }
                is WorkflowModel.Advance.Done -> {
                    _state.value = _state.value.copy(busy = false)
                    finishRun(null)
                    return@launch
                }
                is WorkflowModel.Advance.Blocked -> {
                    _state.value = _state.value.copy(busy = false)
                    finishRun(next.reason)
                    return@launch
                }
            }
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
            val runner = WorkflowRunner(
                definition = definition,
                executor = executor,
                readArtifact = { sha ->
                    runCatching {
                        ArtifactBlobStore(ArtifactRecorder.blobRoot(context)).read(sha)
                    }.getOrNull()
                },
                managedRoot = ArtifactRecorder.sessionWorkspaceRoot(context, run.ownerSessionId),
            ) { checks ->
                val root = ArtifactRecorder.sessionWorkspaceRoot(context, run.ownerSessionId)
                AcceptanceEngine.run(
                    checks,
                    root,
                    AcceptanceEngine.Reader { rel ->
                        ArtifactPathPolicy.resolveWithin(root, rel)?.takeIf { it.isFile }?.readBytes()
                    },
                )
            }
            val result = runner.runStep(step, params, runId)
            val finished = System.currentTimeMillis()
            // 执行结果先落 attempt。
            dao.finishAttempt(
                id = attemptId,
                state = result.execution.wire,
                finishedAt = finished,
                error = result.error,
                subagentRunId = result.subagentRunId,
                manifest = null,
            )
            // 验收结论逐条落库（不覆盖：重验要多行，历史要留得住）。
            result.report?.outcomes?.forEach { outcome ->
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
            val blocked = result.execution != WorkflowModel.RunState.SUCCEEDED ||
                (step.required && (result.acceptance == WorkflowModel.AcceptanceState.FAIL ||
                    result.acceptance == WorkflowModel.AcceptanceState.ERROR))
            _state.value = _state.value.copy(busy = false)
            if (blocked) {
                finishRun(
                    "步骤 ${step.id} 未通过：" + when {
                        result.execution != WorkflowModel.RunState.SUCCEEDED ->
                            "执行 ${result.execution.wire}"
                        result.acceptance == WorkflowModel.AcceptanceState.FAIL -> "验收 FAIL"
                        else -> "验收 ERROR（没测成，不是不达标）"
                    },
                )
            }
            refresh()
        }
    }

    private fun parseParams(json: String): Map<String, String> = runCatching {
        val obj = org.json.JSONObject(json)
        obj.keys().asSequence().associateWith { obj.optString(it, "") }
    }.getOrDefault(emptyMap())

    private suspend fun runDefinition(): WorkflowModel.Definition? = withContext(Dispatchers.IO) {
        db.workflowDao().getRun(runId)?.let { definitionOf(it) }
    }

    private fun finishRun(reason: String?) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val dao = db.workflowDao()
                val run = dao.getRun(runId) ?: return@withContext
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
            refresh()
        }
    }

    fun approveManual(stepId: String) {
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, error = null, message = null)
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
            _state.value = result.fold(
                onSuccess = { _state.value.copy(busy = false, message = "已放行") },
                onFailure = {
                    AppLogger.warning(TAG, "approve failed: ${it.message}")
                    _state.value.copy(busy = false, error = it.message ?: "放行失败")
                },
            )
            refresh()
        }
    }

    companion object {
        private const val TAG = "WorkflowRunVM"

        /** 给 UI 用的验收 verdict 文案（复用引擎的枚举，避免两处各写一套）。 */
        fun verdictLabel(kind: AcceptanceEngine.Verdict): String = kind.name
    }
}
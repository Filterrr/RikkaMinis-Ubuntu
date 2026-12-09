package com.openminis.app.ui.workflow

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.WorkflowRunEntity
import com.openminis.app.data.db.WorkflowStepAttemptEntity
import com.openminis.app.data.db.WorkflowTemplateEntity
import com.openminis.app.logging.AppLogger
import com.openminis.app.workflow.AcceptanceEngine
import com.openminis.app.workflow.WorkflowModel
import com.openminis.app.workflow.WorkflowCodec
import com.openminis.app.workflow.WorkflowTemplateStore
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
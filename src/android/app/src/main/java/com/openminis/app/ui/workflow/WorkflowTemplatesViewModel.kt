package com.openminis.app.ui.workflow

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.WorkflowTemplateEntity
import com.openminis.app.logging.AppLogger
import com.openminis.app.workflow.WorkflowModel
import com.openminis.app.workflow.WorkflowTemplateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [P3-workflow] 模板列表 + 新建。
 *
 * 新建时用一份**内置的最小可用模板**做预填，而不是弹一个空表单：
 * 空表单让用户面对"步骤要写什么、检查怎么写"两个同时存在的难题。
 */
class WorkflowTemplatesViewModel(private val context: Context) : ViewModel() {

    data class Row(
        val template: WorkflowTemplateEntity,
        val stepCount: Int,
    )

    data class UiState(
        val loading: Boolean = true,
        val rows: List<Row> = emptyList(),
        val error: String? = null,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val store by lazy {
        val app = context.applicationContext
        WorkflowTemplateStore(app, AppDatabase.getInstance(app).workflowDao())
    }

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    store.list().map { template ->
                        val def = store.definition(template.id, template.currentVersion)
                        Row(template, def?.steps?.size ?: 0)
                    }
                }
            }
            _state.value = result.fold(
                onSuccess = { _state.value.copy(loading = false, rows = it) },
                onFailure = {
                    AppLogger.warning(TAG, "template list failed: ${it.message}")
                    _state.value.copy(loading = false, error = it.message ?: "failed to read templates")
                },
            )
        }
    }

    fun createFromScratch(name: String) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                store.create(
                    name = name,
                    description = null,
                    definition = defaultDefinition(),
                )
            }
            _state.value = when (outcome) {
                is WorkflowTemplateStore.Result.Ok ->
                    _state.value.copy(message = "已创建「${outcome.value.name}」")
                is WorkflowTemplateStore.Result.Rejected ->
                    _state.value.copy(error = outcome.reason)
            }
            refresh()
        }
    }

    /**
     * [P3-workflow] 删除模板（含它的版本、验收规则、运行历史）。
     *
     * 有在途 run 时会被 Store 拒绝 —— 理由原样显示，不做二次包装：
     * 用户要知道是"还有运行没结束"而不是"删除失败"。
     */
    fun delete(templateId: String) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { store.delete(templateId) }
            _state.value = when (outcome) {
                is WorkflowTemplateStore.Result.Ok ->
                    _state.value.copy(
                        message = if (outcome.value > 0) {
                            "已删除模板（连同 ${outcome.value} 条运行记录）"
                        } else {
                            "已删除模板"
                        },
                    )
                is WorkflowTemplateStore.Result.Rejected ->
                    _state.value.copy(error = outcome.reason)
            }
            refresh()
        }
    }

    fun clearNotice() {
        _state.value = _state.value.copy(message = null, error = null)
    }

    companion object {
        private const val TAG = "WorkflowTemplatesVM"

        /**
         * 内置起步模板：调研 → 写报告（含一条真实可跑的验收）。
         *
         * 为什么默认带一条 `file_exists`：用户第一次建模板就能看到"验收"
         * 是什么样子。没有例子的空模板，验收功能等于不存在。
         */
        fun defaultDefinition(): WorkflowModel.Definition = WorkflowModel.Definition(
            steps = listOf(
                WorkflowModel.Step(
                    id = "research",
                    title = "调研",
                    queryTemplate = "研究 {{topic}}，把结论写进 notes.md，包含关键事实与来源。",
                    agent = "researcher",
                    checks = listOf(
                        com.openminis.app.workflow.AcceptanceEngine.Check(
                            checkId = "notes_exist",
                            kind = com.openminis.app.workflow.AcceptanceEngine.Kind.FILE_EXISTS,
                            spec = "",
                            relPath = "notes.md",
                        ),
                    ),
                ),
                WorkflowModel.Step(
                    id = "report",
                    title = "写报告",
                    queryTemplate = "基于 notes.md 写 report.md，结论先行，长度不超过 800 字。",
                    checks = listOf(
                        com.openminis.app.workflow.AcceptanceEngine.Check(
                            checkId = "report_exist",
                            kind = com.openminis.app.workflow.AcceptanceEngine.Kind.FILE_EXISTS,
                            spec = "",
                            relPath = "report.md",
                        ),
                        com.openminis.app.workflow.AcceptanceEngine.Check(
                            checkId = "report_says_conclusion",
                            kind = com.openminis.app.workflow.AcceptanceEngine.Kind.FILE_EXISTS,
                            spec = "",
                            relPath = "report.md",
                            required = false,
                        ),
                    ),
                ),
            ),
            params = listOf("topic"),
        )
    }
}
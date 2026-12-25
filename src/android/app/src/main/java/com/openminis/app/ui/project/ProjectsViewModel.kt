package com.openminis.app.ui.project

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ProjectEntity
import com.openminis.app.data.model.ProviderConfig
import com.openminis.app.logging.AppLogger
import com.openminis.app.project.ProjectPolicy
import com.openminis.app.project.ProjectStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [P2-project-space] 项目列表 / 编辑。
 *
 * 所有结论都从 [ProjectStore] 的 Result 来，UI 不自己判断"能不能删"：
 * 拒绝理由原样显示，避免界面和仓库各有一套规则。
 */
class ProjectsViewModel(private val context: Context) : ViewModel() {

    data class Row(
        val project: ProjectEntity,
        val sessionCount: Int,
    )

    data class UiState(
        val loading: Boolean = true,
        val rows: List<Row> = emptyList(),
        val error: String? = null,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val store: ProjectStore by lazy {
        val app = context.applicationContext
        ProjectStore(app, AppDatabase.getInstance(app).projectDao())
    }

    private val dao by lazy { AppDatabase.getInstance(context.applicationContext).projectDao() }

    /**
     * [P-project-defaults] 新建/编辑项目对话框里的模型选择器读这份配置。
     * MinisApp 没初始化（极端测试环境）时给空配置，界面显示"无可用模型"。
     */
    val providerConfig: StateFlow<ProviderConfig> by lazy {
        (context.applicationContext as? com.openminis.app.MinisApp)
            ?.providerRepositoryOrNull?.config
            ?: MutableStateFlow(ProviderConfig())
    }

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    store.listActive().map { project ->
                        Row(project, dao.countSessionsInProject(project.id))
                    }
                }
            }
            _state.value = result.fold(
                onSuccess = { _state.value.copy(loading = false, rows = it) },
                onFailure = {
                    AppLogger.warning(TAG, "project list failed: ${it.message}")
                    _state.value.copy(loading = false, error = it.message ?: "failed to read projects")
                },
            )
        }
    }

    fun create(
        name: String,
        description: String?,
        memoryEnabled: Boolean,
        defaultModelBinding: String? = null,
        defaultThinkingLevel: String? = null,
    ) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                store.create(
                    ProjectStore.Draft(
                        name = name,
                        description = description,
                        defaultModelBinding = defaultModelBinding,
                        memoryEnabled = memoryEnabled,
                        defaultThinkingLevel = defaultThinkingLevel,
                    ),
                )
            }
            _state.value = when (outcome) {
                is ProjectStore.Result.Ok -> _state.value.copy(message = "已创建「${outcome.value.name}」")
                is ProjectStore.Result.Rejected -> _state.value.copy(error = outcome.reason)
            }
            refresh()
        }
    }

    fun update(
        project: ProjectEntity,
        name: String,
        description: String?,
        memoryEnabled: Boolean,
        defaultModelBinding: String? = project.defaultModelBinding,
        defaultThinkingLevel: String? = project.defaultThinkingLevel,
    ) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                store.update(
                    project.id,
                    ProjectStore.Draft(
                        name = name,
                        description = description,
                        defaultModelBinding = defaultModelBinding,
                        memoryEnabled = memoryEnabled,
                        skillsAllowJson = project.skillsAllowJson,
                        defaultThinkingLevel = defaultThinkingLevel,
                    ),
                )
            }
            _state.value = when (outcome) {
                is ProjectStore.Result.Ok -> _state.value.copy(message = "已保存")
                is ProjectStore.Result.Rejected -> _state.value.copy(error = outcome.reason)
            }
            refresh()
        }
    }

    /** 归档：只从列表收起，文件与会话绑定不动。 */
    fun archive(project: ProjectEntity) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { store.archive(project.id) }
            _state.value = when (outcome) {
                is ProjectStore.Result.Ok -> _state.value.copy(message = "已归档「${outcome.value.name}」")
                is ProjectStore.Result.Rejected -> _state.value.copy(error = outcome.reason)
            }
            refresh()
        }
    }

    /**
     * 删除元数据。成员会话被解绑，文件**不删** —— 后果必须在 UI 里讲清，
     * 所以返回解绑了多少会话。
     */
    fun delete(project: ProjectEntity) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { store.delete(project.id) }
            _state.value = when (outcome) {
                is ProjectStore.Result.Ok ->
                    _state.value.copy(message = "已删除项目，${outcome.value} 个会话被移出（文件保留）")
                is ProjectStore.Result.Rejected -> _state.value.copy(error = outcome.reason)
            }
            refresh()
        }
    }

    fun clearNotice() {
        _state.value = _state.value.copy(message = null, error = null)
    }

    /** 草稿校验：界面在提交前就能告诉用户名字为什么不行。 */
    fun nameError(raw: String): String? =
        if (ProjectPolicy.normalizeName(raw) == null) "名称不能为空、不能换行、不超过 ${ProjectPolicy.MAX_NAME_CHARS} 字符" else null

    companion object {
        private const val TAG = "ProjectsViewModel"
    }
}
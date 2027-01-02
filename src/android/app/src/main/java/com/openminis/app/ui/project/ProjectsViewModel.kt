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
import kotlinx.coroutines.CancellationException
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
            refreshRows()
        }
    }

    /** Reload even after rejection: deletion may already have detached sessions. */
    private suspend fun refreshRows() {
        _state.value = _state.value.copy(loading = true)
        try {
            val rows = withContext(Dispatchers.IO) {
                store.listActive().map { project ->
                    Row(project, dao.countSessionsInProject(project.id))
                }
            }
            _state.value = _state.value.copy(loading = false, rows = rows)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.warning(TAG, "project list failed: ${e.message}")
            _state.value = _state.value.copy(
                loading = false,
                error = _state.value.error ?: (e.message ?: "failed to read projects"),
            )
        }
    }

    /** Keep notices separate from loading; a successful reload must not hide a mutation failure. */
    private suspend fun <T> mutate(
        operation: String,
        successMessage: (T) -> String,
        action: suspend () -> ProjectStore.Result<T>,
    ) {
        val outcome = try {
            withContext(Dispatchers.IO) { action() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.warning(TAG, "project $operation failed: ${e.message}")
            ProjectStore.Result.Rejected(e.message ?: "failed to $operation project")
        }
        _state.value = when (outcome) {
            is ProjectStore.Result.Ok -> _state.value.copy(error = null, message = successMessage(outcome.value))
            is ProjectStore.Result.Rejected -> _state.value.copy(error = outcome.reason, message = null)
        }
        refreshRows()
    }

    fun create(
        name: String,
        description: String?,
        memoryEnabled: Boolean,
        defaultModelBinding: String? = null,
        defaultThinkingLevel: String? = null,
    ) {
        viewModelScope.launch {
            mutate("create", { "已创建「${it.name}」" }) {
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
            mutate("update", { "已保存" }) {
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
        }
    }

    /** 归档：只从列表收起，文件与会话绑定不动。 */
    fun archive(project: ProjectEntity) {
        viewModelScope.launch {
            mutate("archive", { "已归档「${it.name}」" }) { store.archive(project.id) }
        }
    }

    /**
     * 删除元数据。成员会话被解绑，文件**不删** —— 后果必须在 UI 里讲清，
     * 所以返回解绑了多少会话。
     */
    fun delete(project: ProjectEntity) {
        viewModelScope.launch {
            mutate("delete", { "已删除项目，$it 个会话被移出（文件保留）" }) { store.delete(project.id) }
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
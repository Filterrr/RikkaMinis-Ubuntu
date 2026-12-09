package com.openminis.app.ui.project

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ProjectEntity
import com.openminis.app.logging.AppLogger
import com.openminis.app.project.ProjectStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [P2-project-space] 会话 -> 项目的选择器。
 *
 * 为什么单独一个 VM：它要持有"当前会话已归属哪个项目"和"全部可选项目"两份
 * 状态，还负责落库。把它塞进 ChatScreen 会让那个 1.1 万行的文件再长一段
 * 与聊天无关的逻辑，而且容易在组合里反复读库。
 */
class ProjectPickerViewModel(
    private val context: Context,
    private val sessionId: String,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val currentProjectId: String? = null,
        val projects: List<ProjectEntity> = emptyList(),
        val error: String? = null,
        val done: Boolean = false,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val db by lazy { AppDatabase.getInstance(context.applicationContext) }
    private val store by lazy { ProjectStore(context.applicationContext, db.projectDao()) }

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val active = store.listActive()
                    val current = db.chatDao().getSession(sessionId)?.projectId
                    active to current
                }
            }
            _state.value = result.fold(
                onSuccess = { (projects, current) ->
                    _state.value.copy(
                        loading = false,
                        projects = projects,
                        currentProjectId = current,
                    )
                },
                onFailure = {
                    AppLogger.warning(TAG, "project picker failed sid=$sessionId: ${it.message}")
                    _state.value.copy(loading = false, error = it.message ?: "failed to read projects")
                },
            )
        }
    }

    /**
     * 绑定/解绑。成功才把 done 置真，让导航层知道可以返回了。
     *
     * [P2-project-space-fix] 草稿会话（`__new__…`）在库里没有行：绑定要
     * 记在 ChatViewModel 的 pendingProjectId 上，等首次落库时一起写入。
     * 这里走 Bridge 通知，不能假装"已保存"然后什么都不发生。
     */
    fun bind(projectId: String?) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { store.bindSession(sessionId, projectId) }
            _state.value = when (outcome) {
                is ProjectStore.Result.Ok -> {
                    // 提示词每轮重建，但当前会话的片段是缓存的：不通知就
                    // 要等用户重开这个会话才生效，看起来像没保存。
                    ProjectBindingBridge.notifyBound(sessionId, projectId)
                    _state.value.copy(currentProjectId = projectId, done = true)
                }
                is ProjectStore.Result.Rejected -> {
                    // 草稿会话：行还不存在，但归属可以记住，落库时写进去。
                    if (isDraftSession()) {
                        ProjectBindingBridge.notifyBound(sessionId, projectId)
                        _state.value.copy(
                            currentProjectId = projectId,
                            done = true,
                            message = "已记下项目归属，发送第一条消息后生效",
                        )
                    } else {
                        _state.value.copy(error = outcome.reason)
                    }
                }
            }
        }
    }

    private fun isDraftSession(): Boolean = sessionId.startsWith("__new__")

    companion object {
        private const val TAG = "ProjectPickerVM"
    }
}
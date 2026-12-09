package com.openminis.app.ui.project

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ChatSessionEntity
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
 * [P2-project-space] 一个项目下的会话列表。
 *
 * 只展示、不改：把会话移出/移入项目由会话那一侧的动作做（避免在这个页面
 * 再长出一套绑定逻辑）。这里要的是"这个项目都有哪些会话"这个事实。
 */
class ProjectSessionsViewModel(
    private val context: Context,
    private val projectId: String,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val project: ProjectEntity? = null,
        val sessions: List<ChatSessionEntity> = emptyList(),
        val error: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val db = AppDatabase.getInstance(context.applicationContext)
                    val store = ProjectStore(context.applicationContext, db.projectDao())
                    store.get(projectId) to store.sessionsInProject(projectId)
                }
            }
            _state.value = result.fold(
                onSuccess = { (project, sessions) ->
                    _state.value.copy(loading = false, project = project, sessions = sessions)
                },
                onFailure = {
                    AppLogger.warning(TAG, "project sessions failed id=$projectId: ${it.message}")
                    _state.value.copy(loading = false, error = it.message ?: "failed to read project")
                },
            )
        }
    }

    companion object {
        private const val TAG = "ProjectSessionsVM"
    }
}
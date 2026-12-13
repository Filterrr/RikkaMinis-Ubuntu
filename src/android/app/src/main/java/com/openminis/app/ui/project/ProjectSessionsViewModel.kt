package com.openminis.app.ui.project

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.db.ProjectEntity
import com.openminis.app.logging.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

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

    private var observationJob: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        observationJob?.cancel()
        observationJob = viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            try {
                val dao = AppDatabase.getInstance(context.applicationContext).projectDao()
                combine(dao.observeActive(), dao.observeRootSessionsInProject(projectId)) { projects, sessions ->
                    val project = projects.firstOrNull { it.id == projectId }
                    UiState(
                        loading = false,
                        project = project,
                        sessions = if (project == null) emptyList() else sessions,
                    )
                }.flowOn(Dispatchers.IO).collect { _state.value = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppLogger.warning(TAG, "project sessions failed id=$projectId: ${error.message}")
                _state.value = UiState(loading = false, error = error.message ?: "failed to read project")
            }
        }
    }

    companion object {
        private const val TAG = "ProjectSessionsVM"

        fun factory(context: Context, projectId: String): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(ProjectSessionsViewModel::class.java))
                    return ProjectSessionsViewModel(context.applicationContext, projectId) as T
                }
            }
    }
}
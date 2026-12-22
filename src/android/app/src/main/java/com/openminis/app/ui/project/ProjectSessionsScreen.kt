package com.openminis.app.ui.project

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.db.ChatSessionEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [P2-project-space] 项目下的会话列表。点一行进会话（与抽屉同一条导航路径）。
 *
 * 空列表要说清"这个项目还没有会话"，而不是给一个空白页 —— 用户刚建完项目
 * 过来看，看到的应该是下一步该做什么。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectSessionsScreen(
    viewModel: ProjectSessionsViewModel,
    onBack: () -> Unit,
    onOpenSession: (String) -> Unit,
    /**
     * [P2-project-space-fix] 在项目里开一个新会话。
     *
     * 没有这个入口，"项目"只能收纳已有会话 —— 用户想从项目开始干活时
     * 无处可点，新会话永远落在"无项目"，项目目录也就永远空着。
     */
    onNewSession: (String) -> Unit = {},
) {
    val state by viewModel.state.collectAsState()
    ProjectSessionsContent(state, onBack, onOpenSession, onNewSession)
}

/** 状态与渲染拆开，测试不用伪造整个 Android ViewModel。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectSessionsContent(
    state: ProjectSessionsViewModel.UiState,
    onBack: () -> Unit,
    onOpenSession: (String) -> Unit,
    onNewSession: (String) -> Unit,
) {
    val memberSessions = state.sessions.filter {
        state.project != null && it.projectId == state.project.id && !it.isChild
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = state.project?.name ?: stringResource(R.string.projects_title),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        state.project?.description?.takeIf { it.isNotBlank() }?.let { desc ->
                            Text(
                                text = desc,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("project-sessions-back")) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.common_back),
                        )
                    }
                },
                actions = {
                    state.project?.let { project ->
                        IconButton(onClick = { onNewSession(project.id) }, modifier = Modifier.testTag("project-sessions-new")) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = stringResource(R.string.projects_new_session),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading && memberSessions.isEmpty() -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                state.error != null || state.project == null || memberSessions.isEmpty() -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = state.error ?: stringResource(
                                if (state.project == null) R.string.projects_unavailable else R.string.projects_sessions_empty,
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(
                                when {
                                    state.error != null -> R.string.projects_load_failed
                                    state.project == null -> R.string.projects_unavailable_hint
                                    else -> R.string.projects_sessions_empty_hint
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> {
                    LazyColumn(modifier = Modifier.fillMaxSize().testTag("project-sessions-list")) {
                        items(memberSessions, key = { it.id }) { session ->
                            SessionRow(session) { onOpenSession(session.id) }
                        }
                    }
                }
            }
        }
    }
}

private val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

@Composable
private fun SessionRow(session: ChatSessionEntity, onClick: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("project-session-${session.id}")
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(palette.surfaceVariant, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.ChatBubbleOutline,
                contentDescription = null,
                tint = palette.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = com.openminis.app.data.SessionTitleSanitizer.display(
                    session.title,
                    stringResource(R.string.projects_untitled_session),
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = palette.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = fmt.format(Date(session.updatedAt)),
                style = MaterialTheme.typography.labelSmall,
                color = palette.onSurfaceVariant,
            )
        }
    }
}
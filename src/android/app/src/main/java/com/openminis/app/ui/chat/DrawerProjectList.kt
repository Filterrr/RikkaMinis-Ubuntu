package com.openminis.app.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R

/** 只存选择，不缓存成员。宿主的返回键和抽屉里的返回箭头操作同一个状态。 */
@Stable
class DrawerBrowseState {
    var filter by mutableStateOf(DrawerFilter.ALL)
        private set
    var selectedProjectId by mutableStateOf<String?>(null)
        private set

    fun selectFilter(value: DrawerFilter) {
        filter = value
        backToProjects()
    }

    fun selectProject(id: String) {
        if (filter == DrawerFilter.PROJECT && id.isNotBlank()) selectedProjectId = id
    }

    fun backToProjects() { selectedProjectId = null }
}

/** 固定在会话列表上方，滚到底也能一键返回项目列表。 */
@Composable
internal fun DrawerProjectHeader(project: DrawerProjectRow, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(onClick = onBack)
            .testTag("drawer-project-back")
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(R.string.drawer_back_to_projects),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = project.name, modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            stringResource(R.string.projects_session_count, project.sessionCount),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 两套主题共用项目列表，按 id 选择，同名项目不会串。 */
@Composable
internal fun DrawerProjectList(
    projects: List<DrawerProjectRow>,
    loading: Boolean,
    loadFailed: Boolean,
    searchActive: Boolean,
    searchPending: Boolean,
    onProjectClick: (String) -> Unit,
    onManageProjects: (() -> Unit)?,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    LazyColumn(state = listState, modifier = modifier.fillMaxWidth().testTag("drawer-project-list")) {
        if (onManageProjects != null) {
            item(key = "manage-projects") {
                TextButton(
                    onClick = onManageProjects,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .testTag("drawer-project-manage"),
                ) {
                    Text(stringResource(R.string.projects_manage))
                }
            }
        }
        when {
            loadFailed -> item(key = "error") {
                ProjectListNotice(stringResource(R.string.projects_load_failed))
            }
            loading -> item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
            else -> {
                if (searchActive) {
                    item(key = "search-header") {
                        ProjectListNotice(
                            if (searchPending) stringResource(R.string.common_loading)
                            else pluralStringResource(R.plurals.drawer_project_result_count, projects.size, projects.size),
                        )
                    }
                }
                if (projects.isEmpty() && !searchPending) {
                    item(key = "empty") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp)
                                .testTag("drawer-project-empty"),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(if (searchActive) R.string.drawer_search_empty else R.string.projects_empty),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (!searchActive) {
                                Text(
                                    text = stringResource(R.string.projects_empty_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                items(projects, key = { it.id }) { project ->
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)
                            .clickable { onProjectClick(project.id) }
                            .testTag("drawer-project-${project.id}")
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Folder, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                project.name, style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                stringResource(R.string.projects_session_count, project.sessionCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
        item(key = "bottom") { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun ProjectListNotice(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
    )
}

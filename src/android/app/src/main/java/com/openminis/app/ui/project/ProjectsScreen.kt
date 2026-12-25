package com.openminis.app.ui.project

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.db.ProjectEntity
import com.openminis.app.data.model.ProviderConfig
import com.openminis.app.ui.chat.localizedName

/**
 * [P2-project-space] 项目列表。
 *
 * 两个破坏性动作分开摆、分开说：
 *  - 归档：从列表收起，什么文件都不动；
 *  - 删除：删元数据 + 解绑会话，**文件仍然不删**。
 * 删除弹窗里必须写清楚"文件保留"和"N 个会话将被移出"，否则用户会以为
 * 项目目录也跟着没了。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreen(
    viewModel: ProjectsViewModel,
    onBack: () -> Unit,
    onOpenSessions: (ProjectEntity) -> Unit,
) {
    val state by viewModel.state.collectAsState()
    // [P-project-defaults] 列表行要显示项目默认模型/思考强度，对话框要用它
    // 选模型 —— 都在这一层收一次。
    val providerConfig by viewModel.providerConfig.collectAsState()
    var showCreate by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<ProjectEntity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.projects_title), fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.common_back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showCreate = true }) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.projects_new))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading && state.rows.isEmpty() -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                state.rows.isEmpty() -> {
                    EmptyState(state.error, modifier = Modifier.align(Alignment.Center))
                }
                else -> {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        (state.message ?: state.error)?.let { notice ->
                            item(key = "notice") { Notice(notice, state.error != null) }
                        }
                        items(state.rows, key = { it.project.id }) { row ->
                            ProjectRow(
                                row = row,
                                providerConfig = providerConfig,
                                onOpen = { onOpenSessions(row.project) },
                                onArchive = { viewModel.archive(row.project) },
                                onDelete = { pendingDelete = row.project },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreate) {
        ProjectEditorDialog(
            title = stringResource(R.string.projects_new),
            initialName = "",
            initialDescription = "",
            initialMemory = true,
            providerConfig = providerConfig,
            onDismiss = { showCreate = false },
            onConfirm = { name, description, memory, modelBinding, thinkingLevel ->
                showCreate = false
                viewModel.create(name, description, memory, modelBinding, thinkingLevel)
            },
        )
    }

    pendingDelete?.let { project ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.projects_delete_title)) },
            text = { Text(stringResource(R.string.projects_delete_body, project.name)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    viewModel.delete(project)
                }) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun Notice(text: String, isError: Boolean) {
    val palette = MaterialTheme.colorScheme
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) palette.onErrorContainer else palette.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isError) palette.errorContainer else palette.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun EmptyState(error: String?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = if (error != null) stringResource(R.string.projects_load_failed) else stringResource(R.string.projects_empty),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = error ?: stringResource(R.string.projects_empty_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ProjectRow(
    row: ProjectsViewModel.Row,
    providerConfig: ProviderConfig,
    onOpen: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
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
                Icons.Outlined.Folder,
                contentDescription = null,
                tint = palette.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = row.project.name,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.projects_session_count, row.sessionCount),
                style = MaterialTheme.typography.bodySmall,
                color = palette.onSurfaceVariant,
            )
            projectDefaultsSummary(row.project, providerConfig)?.let { summary ->
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!row.project.memoryOn) {
                Text(
                    text = stringResource(R.string.projects_memory_off),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
        }
        IconButton(onClick = onArchive) {
            Icon(
                Icons.Default.Archive,
                contentDescription = stringResource(R.string.projects_archive),
                tint = palette.onSurfaceVariant,
            )
        }
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Default.Delete,
                contentDescription = stringResource(R.string.projects_delete),
                tint = palette.error,
            )
        }
    }
}

/** 新建/编辑共用的对话框。校验错误即时显示，不让用户提交后才被仓库拒绝。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProjectEditorDialog(
    title: String,
    initialName: String,
    initialDescription: String,
    initialMemory: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (
        name: String,
        description: String?,
        memoryEnabled: Boolean,
        defaultModelBinding: String?,
        defaultThinkingLevel: String?,
    ) -> Unit,
    /** [P-project-defaults] 模型选择器的数据源；空配置时仍能选"不指定"。 */
    providerConfig: ProviderConfig = ProviderConfig(),
    initialModelBinding: String? = null,
    initialThinkingLevel: String? = null,
) {
    var name by remember { mutableStateOf(initialName) }
    var description by remember { mutableStateOf(initialDescription) }
    var memory by remember { mutableStateOf(initialMemory) }
    // [P-project-defaults] 默认模型（与 sessions.model_binding 同格式的 JSON）
    // + 默认思考强度（ThinkingLevel.name；null = 不指定）。
    var modelBinding by remember { mutableStateOf(initialModelBinding) }
    var thinkingLevel by remember {
        mutableStateOf(
            com.openminis.app.project.ProjectDefaults.parseThinkingLevel(initialThinkingLevel),
        )
    }
    var showModelPicker by remember { mutableStateOf(false) }
    val parsedBinding = com.openminis.app.project.ProjectDefaults.parseBinding(modelBinding)
    val ceiling = com.openminis.app.project.ProjectDefaults.ceilingForBinding(
        parsedBinding,
        providerConfig.modelEntries,
        providerConfig.modelGroups,
    )
    val levels = com.openminis.app.project.ProjectDefaults.selectableLevels(ceiling)
    // 已存档位高于当前模型上限（换过模型）时，selectableLevels 里没有它 ——
    // 不补进选项的话一个 chip 都不高亮，看起来像"没选"。补进来保持可见，
    // 用户自己点别的档位才会改值。
    val chipLevels = if (thinkingLevel != null && thinkingLevel !in levels) {
        (levels + thinkingLevel!!).sortedBy { it.rank }
    } else {
        levels
    }
    val nameError = com.openminis.app.project.ProjectPolicy.normalizeName(name) == null
    val context = androidx.compose.ui.platform.LocalContext.current
    val modelLabel = projectModelLabel(parsedBinding, providerConfig)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.projects_field_name)) },
                    isError = nameError && name.isNotEmpty(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.projects_field_description)) },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                // ── 默认模型 ──────────────────────────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showModelPicker = true }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.projects_field_model),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = modelLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = stringResource(R.string.common_edit),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                // ── 默认思考强度 ──────────────────────────────────────────
                Text(
                    text = stringResource(R.string.projects_field_thinking),
                    style = MaterialTheme.typography.bodyMedium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    FilterChip(
                        selected = thinkingLevel == null,
                        onClick = { thinkingLevel = null },
                        label = { Text(stringResource(R.string.projects_thinking_default)) },
                    )
                    chipLevels.forEach { level ->
                        FilterChip(
                            selected = thinkingLevel == level,
                            onClick = { thinkingLevel = level },
                            label = { Text(level.localizedName(context)) },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.projects_field_memory),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(checked = memory, onCheckedChange = { memory = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !nameError,
                onClick = {
                    onConfirm(
                        name,
                        description.ifBlank { null },
                        memory,
                        modelBinding,
                        thinkingLevel?.name,
                    )
                },
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )

    if (showModelPicker) {
        ProjectModelPickerDialog(
            config = providerConfig,
            selected = parsedBinding,
            onPick = { picked ->
                modelBinding = picked
                showModelPicker = false
                // 换了模型，原来选的档位可能超出新模型上限 → 立即收敛。
                val newCeiling = com.openminis.app.project.ProjectDefaults.ceilingForBinding(
                    com.openminis.app.project.ProjectDefaults.parseBinding(picked),
                    providerConfig.modelEntries,
                    providerConfig.modelGroups,
                )
                thinkingLevel = thinkingLevel?.let {
                    com.openminis.app.project.ProjectDefaults.clamp(it, newCeiling)
                }
            },
            onDismiss = { showModelPicker = false },
        )
    }
}

/** 模型选择器里当前选中项的可读标签（分组名或条目名）；未选显示"不指定"。 */
@Composable
private fun projectModelLabel(
    binding: com.openminis.app.project.ProjectDefaults.Binding?,
    config: ProviderConfig,
): String = when (binding) {
    null -> stringResource(R.string.projects_model_none)
    is com.openminis.app.project.ProjectDefaults.Binding.Group -> {
        val name = config.modelGroups.find { it.id == binding.groupId }?.name
        if (name != null) {
            stringResource(R.string.projects_model_label_group, name)
        } else {
            stringResource(R.string.projects_model_none)
        }
    }
    is com.openminis.app.project.ProjectDefaults.Binding.Entry -> {
        val entry = config.modelEntries.find { it.id == binding.entryId }
        if (entry != null) entry.model.displayName else stringResource(R.string.projects_model_none)
    }
}

/**
 * [P-project-defaults] 列表行上的默认模型 / 思考强度摘要。
 * 两者都没配返回 null（不占一行）。模型名解析不出来时只显示思考强度 ——
 * 条目被删了不代表用户配的档位也要跟着消失。
 */
@Composable
private fun projectDefaultsSummary(project: ProjectEntity, config: ProviderConfig): String? {
    val binding = com.openminis.app.project.ProjectDefaults.parseBinding(project.defaultModelBinding)
    val model: String? = when (binding) {
        null -> null
        is com.openminis.app.project.ProjectDefaults.Binding.Group -> {
            val name = config.modelGroups.find { it.id == binding.groupId }?.name
            if (name != null) stringResource(R.string.projects_model_label_group, name) else null
        }
        is com.openminis.app.project.ProjectDefaults.Binding.Entry ->
            config.modelEntries.find { it.id == binding.entryId }?.model?.displayName
    }
    val level = com.openminis.app.project.ProjectDefaults.parseThinkingLevel(project.defaultThinkingLevel)
    val context = androidx.compose.ui.platform.LocalContext.current
    val levelLabel: String? = if (level != null) level.localizedName(context) else null
    return when {
        model != null && levelLabel != null -> "$model · $levelLabel"
        model != null -> model
        else -> levelLabel
    }
}

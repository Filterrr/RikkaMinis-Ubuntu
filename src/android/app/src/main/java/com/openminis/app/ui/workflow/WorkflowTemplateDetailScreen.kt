package com.openminis.app.ui.workflow

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.openminis.app.artifacts.ArtifactPathPolicy
import com.openminis.app.workflow.WorkflowCommand
import com.openminis.app.workflow.WorkflowJsonSchema
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.workflow.AcceptanceEngine
import com.openminis.app.workflow.WorkflowModel

/**
 * [P3-workflow] 模板详情：每一步的任务与验收规则，加上"启动"。
 *
 * 验收规则直接列出**规则类型 + 目标路径**，不折叠成"3 项检查"：用户看模板
 * 就是在判断"它凭什么说做完了"，数字回答不了这个问题。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkflowTemplateDetailScreen(
    viewModel: WorkflowTemplateDetailViewModel,
    ownerSessionId: String,
    onBack: () -> Unit,
    onStarted: (String) -> Unit,
) {
    val state by viewModel.state.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = state.template?.name ?: stringResource(R.string.workflow_templates_title),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        state.template?.let {
                            Text(
                                text = stringResource(R.string.workflow_version_tag, it.currentVersion),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.common_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                state.definition == null -> Text(
                    text = state.error ?: stringResource(R.string.workflow_definition_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.Center).padding(32.dp),
                )
                else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                    (state.message ?: state.error)?.let { notice ->
                        item(key = "notice") {
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.error != null) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (state.error != null) {
                                            MaterialTheme.colorScheme.errorContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                    )
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            )
                        }
                    }
                    item(key = "start") {
                        Column(modifier = Modifier.padding(16.dp)) {
                            // [P2-workflow-input] 模板声明的参数必须能填。
                            // 原来固定传 null，`{{topic}}` 原样发给子代理。
                            val params = androidx.compose.runtime.remember(state.definition?.params) {
                                androidx.compose.runtime.mutableStateMapOf<String, String>().apply {
                                    state.definition?.params?.forEach { put(it, "") }
                                }
                            }
                            state.definition?.params?.forEach { param ->
                                androidx.compose.material3.OutlinedTextField(
                                    value = params[param] ?: "",
                                    onValueChange = { params[param] = it },
                                    singleLine = true,
                                    label = { Text(param) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp),
                                )
                            }
                            Button(
                                onClick = {
                                    val json = org.json.JSONObject().apply {
                                        params.forEach { (key, value) -> put(key, value.trim()) }
                                    }.toString()
                                    viewModel.startRun(ownerSessionId, json, onStarted)
                                },
                                enabled = !state.starting,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (state.starting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.workflow_start_run))
                                }
                            }
                        }
                    }
                    val definition = state.definition ?: return@LazyColumn
                    items(definition.steps, key = { it.id }) { step ->
                        StepCard(
                            step = step,
                            onChecks = if (step.manual || state.saving || state.loading) null else { checks ->
                                viewModel.updateChecks(step, checks)
                            },
                            onEditQuery = if (step.manual) null else { text ->
                                viewModel.updateStepQuery(step.id, text)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun StepCard(
    step: WorkflowModel.Step,
    onEditQuery: ((String) -> Unit)? = null,
    onChecks: ((List<AcceptanceEngine.Check>) -> Unit)? = null,
) {
    val palette = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .background(palette.surfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = step.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = palette.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (step.manual) {
                Text(
                    text = stringResource(R.string.workflow_manual_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.tertiary,
                )
            } else if (!step.required) {
                Text(
                    text = stringResource(R.string.workflow_optional_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.onSurfaceVariant,
                )
            }
        }
        Text(
            text = step.queryTemplate,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = palette.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
        if (onEditQuery != null) {
            // [P4-workflow-fix] 改任务模板 = 存成新版本（在途 run 引用旧版）。
            // 没有这个入口，"可复用模板"实际只能用写死的那一份。
            // 显式 .value，不用 by 委托：那个要 getValue/setValue 的 import，
            // 少一个就是编译错误（CI 抓到的就是这条）。
            val editing = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            val draft = androidx.compose.runtime.remember(step.queryTemplate) {
                androidx.compose.runtime.mutableStateOf(step.queryTemplate)
            }
            if (!editing.value) {
                androidx.compose.material3.TextButton(
                    onClick = {
                        draft.value = step.queryTemplate
                        editing.value = true
                    },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                ) {
                    Text(
                        text = stringResource(R.string.workflow_edit_step),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            } else {
                androidx.compose.material3.OutlinedTextField(
                    value = draft.value,
                    onValueChange = { draft.value = it },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    minLines = 3,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.TextButton(onClick = { editing.value = false }) {
                        Text(stringResource(R.string.common_cancel))
                    }
                    androidx.compose.material3.TextButton(
                        onClick = {
                            editing.value = false
                            onEditQuery(draft.value)
                        },
                    ) {
                        Text(stringResource(R.string.workflow_save_as_version))
                    }
                }
            }
        }
        if (step.checks.isNotEmpty()) {
            Text(
                text = stringResource(R.string.workflow_checks_header),
                style = MaterialTheme.typography.labelMedium,
                color = palette.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            for (check in step.checks) {
                Text(
                    text = "· " + check.kind.wire +
                        (check.relPath?.let { " → $it" } ?: "") +
                        (if (check.spec.isNotBlank()) " · ${check.spec.take(180)}" else "") +
                        if (check.required) "" else stringResource(R.string.workflow_check_optional_suffix),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = palette.onSurfaceVariant,
                )
            }
        } else if (!step.manual) {
            Text(
                // 没配检查要说出来：用户会以为"跑完就算成功"，实际上没人验证产物。
                text = stringResource(R.string.workflow_no_checks_warning),
                style = MaterialTheme.typography.labelSmall,
                color = palette.error.copy(alpha = 0.8f),
            )
        }
        if (onChecks != null) CheckEditor(step, onChecks)
    }
}

/** 执行/验收两个维度的徽标 —— 这两个必须并排出现，不能合成一个"状态"。 */
@Composable
internal fun DualStateBadges(
    execution: WorkflowModel.RunState,
    acceptance: WorkflowModel.AcceptanceState,
) {
    val palette = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Badge(
            text = execution.wire,
            color = when (execution) {
                WorkflowModel.RunState.SUCCEEDED -> Color(0xFF2E7D32)
                WorkflowModel.RunState.FAILED -> palette.error
                WorkflowModel.RunState.RUNNING, WorkflowModel.RunState.READY ->
                    palette.primary
                WorkflowModel.RunState.WAITING_USER -> palette.tertiary
                WorkflowModel.RunState.INTERRUPTED, WorkflowModel.RunState.CANCELLED ->
                    palette.outline
                WorkflowModel.RunState.PENDING -> palette.onSurfaceVariant
            },
            icon = null,
        )
        Badge(
            text = acceptance.wire,
            color = when (acceptance) {
                WorkflowModel.AcceptanceState.PASS -> Color(0xFF2E7D32)
                WorkflowModel.AcceptanceState.FAIL -> palette.error
                WorkflowModel.AcceptanceState.ERROR -> Color(0xFFE65100)
                WorkflowModel.AcceptanceState.CHECKING -> palette.primary
                WorkflowModel.AcceptanceState.NOT_RUN -> palette.onSurfaceVariant
            },
            icon = when (acceptance) {
                WorkflowModel.AcceptanceState.PASS -> Icons.Default.CheckCircle
                WorkflowModel.AcceptanceState.FAIL -> Icons.Default.ErrorOutline
                WorkflowModel.AcceptanceState.ERROR -> Icons.Default.HelpOutline
                else -> null
            },
        )
    }
}

@Composable
private fun Badge(text: String, color: Color, icon: androidx.compose.ui.graphics.vector.ImageVector?) {
    Row(
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        icon?.let {
            Icon(it, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
        }
        Text(text = text, style = MaterialTheme.typography.labelSmall, fontSize = 10.sp, color = color)
    }
}

@Composable
private fun CheckEditor(step: WorkflowModel.Step, save: (List<AcceptanceEngine.Check>) -> Unit) {
    var open by remember(step) { mutableStateOf(false) }
    if (!open) {
        TextButton(onClick = { open = true }) { Text(stringResource(R.string.workflow_new_check)) }
        return
    }
    var menu by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf(AcceptanceEngine.Kind.CSV_SHAPE) }
    var path by remember { mutableStateOf("") }
    var spec by remember(kind) { mutableStateOf(if (kind == AcceptanceEngine.Kind.COMMAND_EXIT) "nonempty" else "") }
    var invalid by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { menu = true }) { Text("${kind.wire} ▾") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            for (choice in AcceptanceEngine.Kind.entries.filter { it != AcceptanceEngine.Kind.UNKNOWN }) {
                DropdownMenuItem(text = { Text(choice.wire) }, onClick = { kind = choice; menu = false; invalid = false })
            }
        }
    }
    OutlinedTextField(value = path, onValueChange = { path = it }, singleLine = true,
        label = { Text(stringResource(R.string.workflow_check_path)) }, modifier = Modifier.fillMaxWidth())
    if (kind == AcceptanceEngine.Kind.COMMAND_EXIT) {
        Text(stringResource(R.string.workflow_check_preset_hint), style = MaterialTheme.typography.bodySmall)
        Row {
            for (preset in WorkflowCommand.Preset.entries) {
                TextButton(onClick = { spec = preset.spec }) { Text(if (spec == preset.spec) "✓ $spec" else preset.spec) }
            }
        }
    } else if (kind != AcceptanceEngine.Kind.FILE_EXISTS) {
        val sample = when (kind) {
            AcceptanceEngine.Kind.JSON_SCHEMA -> """{"type":"object","required":["id"]}"""
            AcceptanceEngine.Kind.JSON_ASSERT -> "path=count type=number min=1"
            AcceptanceEngine.Kind.CSV_SHAPE -> "header=name,age rows=1 columns=2"
            AcceptanceEngine.Kind.REGEX_MATCH -> "status: [A-Z]+"
            else -> kind.wire
        }
        OutlinedTextField(value = spec, onValueChange = { spec = it }, singleLine = true,
            label = { Text(stringResource(R.string.workflow_check_spec)) }, placeholder = { Text(sample) },
            modifier = Modifier.fillMaxWidth())
    }
    if (invalid) Text(stringResource(R.string.workflow_check_invalid), color = MaterialTheme.colorScheme.error)
    Row {
        TextButton(onClick = { open = false }) { Text(stringResource(R.string.common_cancel)) }
        TextButton(onClick = {
            val rel = ArtifactPathPolicy.normalizeRelative(path.trim())
            val valid = when (kind) {
                AcceptanceEngine.Kind.JSON_SCHEMA -> WorkflowJsonSchema.compile(spec) != null
                AcceptanceEngine.Kind.COMMAND_EXIT -> WorkflowCommand.Preset.find(spec) != null &&
                    step.checks.count { it.required && it.kind == kind } < 4
                AcceptanceEngine.Kind.SHA256_EQUALS -> AcceptanceEngine.isSha256(spec.lowercase())
                AcceptanceEngine.Kind.REGEX_MATCH -> spec.length in 1..512 && runCatching { com.google.re2j.Pattern.compile(spec) }.isSuccess
                AcceptanceEngine.Kind.FILE_EXISTS -> true
                else -> spec.isNotBlank()
            }
            if (!valid || rel == null || (spec + rel).any { it == '\n' || it == '\r' || it == '\t' }) invalid = true
            else {
                val check = AcceptanceEngine.Check(java.util.UUID.randomUUID().toString(), kind, spec, rel)
                open = false
                save(step.checks + check)
            }
        }) { Text(stringResource(R.string.workflow_save_as_version)) }
    }
    step.checks.forEachIndexed { index, check ->
        TextButton(onClick = { open = false; save(step.checks.filterIndexed { i, _ -> i != index }) }) {
            Text(stringResource(R.string.workflow_remove_check, "${index + 1}. ${check.kind.wire} → ${check.relPath}"))
        }
    }
}

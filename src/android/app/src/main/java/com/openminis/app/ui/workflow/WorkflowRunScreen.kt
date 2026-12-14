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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.openminis.app.workflow.AcceptanceEngine
import com.openminis.app.workflow.WorkflowCommand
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.workflow.WorkflowModel

/**
 * [P3-workflow] 运行页：每步的执行与验收并排，人工节点可放行。
 *
 * 这个页面存在的理由就是把「执行成功」和「验收通过」两件事分开显示。
 * 合成一个"成功/失败"会让"跑完了但产物不合格"这种情况彻底看不见 ——
 * 而那正是验收存在的意义。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkflowRunScreen(
    viewModel: WorkflowRunViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsState()

    state.commandApproval?.let { step ->
        AlertDialog(
            onDismissRequest = { viewModel.answerCommandApproval(false) },
            title = { Text(stringResource(R.string.workflow_command_confirm)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.workflow_command_scope, WorkflowCommand.TIMEOUT_SECONDS))
                    for (check in step.checks.filter { it.required && it.kind == AcceptanceEngine.Kind.COMMAND_EXIT }) {
                        val preset = WorkflowCommand.Preset.find(check.spec) ?: continue
                        Text("toybox ${preset.argv.joinToString(" ")}  ←  ${check.relPath}", fontFamily = FontFamily.Monospace)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.answerCommandApproval(true) }) {
                    Text(stringResource(R.string.workflow_command_allow_once))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.answerCommandApproval(false) }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.workflow_run_title),
                            fontWeight = FontWeight.SemiBold,
                        )
                        state.run?.let {
                            Text(
                                text = stringResource(R.string.workflow_run_subtitle, it.templateVersion),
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
                state.loading && state.steps.isEmpty() ->
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                state.steps.isEmpty() -> Text(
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
                    state.next?.let { next ->
                        item(key = "next") { NextBanner(next) }
                    }
                    // [P4-workflow] 推进一步的真实入口。没有它，WorkflowRunner
                    // 和 AcceptanceEngine 在生产代码里不可达 —— R8 会把整条链
                    // 连字符串裁掉（P3 交付时 dex 核对抓到的正是这个）。
                    if (state.next is WorkflowModel.Advance.Next) {
                        item(key = "advance") {
                            Button(
                                onClick = { viewModel.advanceOneStep() },
                                enabled = !state.busy,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.workflow_run_next_step))
                            }
                        }
                    }
                    items(state.steps, key = { it.step.id }) { row ->
                        RunStepRow(
                            row = row,
                            waiting = state.next is WorkflowModel.Advance.WaitUser &&
                                (state.next as WorkflowModel.Advance.WaitUser).step.id == row.step.id,
                            busy = state.busy,
                            onApprove = { viewModel.approveManual(row.step.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NextBanner(next: WorkflowModel.Advance) {
    val palette = MaterialTheme.colorScheme
    val (text, bg) = when (next) {
        is WorkflowModel.Advance.Done ->
            stringResource(R.string.workflow_next_done) to palette.surfaceVariant
        is WorkflowModel.Advance.Blocked ->
            // 被挡住时把 reason 原样显示 —— 里面写着是哪一步、因为什么。
            next.reason to palette.errorContainer
        is WorkflowModel.Advance.WaitUser ->
            stringResource(R.string.workflow_next_wait_user, next.step.title) to palette.tertiaryContainer
        is WorkflowModel.Advance.Next ->
            stringResource(R.string.workflow_next_step, next.step.title) to palette.surfaceVariant
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = palette.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun RunStepRow(
    row: WorkflowRunViewModel.StepRow,
    waiting: Boolean,
    busy: Boolean,
    onApprove: () -> Unit,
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
                text = row.step.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = palette.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            DualStateBadges(row.execution, row.acceptance)
        }
        if (row.attempts > 1) {
            Text(
                text = stringResource(R.string.workflow_attempts_count, row.attempts),
                style = MaterialTheme.typography.labelSmall,
                color = palette.onSurfaceVariant,
            )
        }
        row.resultDetails.forEach { detail ->
            Text(
                text = "· $detail",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = palette.onSurfaceVariant,
            )
        }
        row.lastError?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = palette.error,
            )
        }
        if (waiting) {
            Spacer(Modifier.width(2.dp))
            Button(onClick = onApprove, enabled = !busy) {
                Icon(Icons.Default.Check, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.workflow_approve_step))
            }
        }
    }
}
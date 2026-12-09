package com.openminis.app.ui.artifacts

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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.artifacts.VersionDiff

/**
 * [P1-artifact-center] 单文件版本页：版本链 + 与当前版本的 diff + 回滚。
 *
 * 两个不能混的东西在这里分开摆：
 *  - "版本链"回答有哪些历史内容（以及内容到底在不在）；
 *  - "diff"只比较选中版本与当前 head，不给"跨版本任意比较"的错觉。
 * 回滚是破坏性操作，必须二次确认，且把冲突原因原样显示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtifactVersionsScreen(
    viewModel: ArtifactVersionsViewModel,
    onBack: () -> Unit,
    /** [P4-edit-canvas] 打开文本编辑画布。null = 当前系统不支持编辑。 */
    onEdit: ((String) -> Unit)? = null,
) {
    val state by viewModel.state.collectAsState()
    var pendingRollback by remember { mutableStateOf<com.openminis.app.data.db.ArtifactVersionEntity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = state.artifact?.displayName ?: stringResource(R.string.artifacts_versions_title),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        state.artifact?.let {
                            Text(
                                text = it.relPath,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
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
                state.loading && state.versions.isEmpty() -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                state.error != null && state.versions.isEmpty() -> {
                    Text(
                        text = state.error ?: "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                    )
                }
                state.versions.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.artifacts_versions_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                    )
                }
                else -> {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        item(key = "status") {
                            StatusBanner(state.message, state.error)
                        }
                        // [P4-edit-canvas] 编辑入口放在版本之上：用户来这里
                        // 多半是想改文件，不是想看历史。
                        if (onEdit != null && state.artifact != null) {
                            item(key = "edit") {
                                TextButton(
                                    onClick = { onEdit(state.artifact!!.id) },
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                ) {
                                    Text(stringResource(R.string.artifacts_edit_action))
                                }
                            }
                        }
                        items(state.versions, key = { it.version.id }) { row ->
                            VersionRow(
                                row = row,
                                selected = state.selected?.id == row.version.id,
                                head = state.versions.firstOrNull()?.version?.id == row.version.id,
                                onClick = { viewModel.load(row.version.id) },
                                onRollback = {
                                    if (row.contentAvailable) pendingRollback = row.version
                                },
                            )
                        }
                        state.diff?.let { diff ->
                            item(key = "diff-header") { DiffHeader(diff.fromLabel, diff.toLabel) }
                            if (diff.diff.truncated || diff.diff.binary) {
                                item(key = "diff-note") {
                                    Text(
                                        text = diff.diff.note ?: stringResource(R.string.artifacts_diff_binary),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    )
                                }
                            } else {
                                items(
                                    items = diff.diff.lines.take(MAX_DIFF_LINES),
                                    key = { line -> "${line.oldLineNo}:${line.newLineNo}:${line.op}:${line.text.hashCode()}" },
                                ) { line ->
                                    DiffLine(line)
                                }
                                if (diff.diff.lines.size > MAX_DIFF_LINES) {
                                    item(key = "diff-clip") {
                                        Text(
                                            text = stringResource(R.string.artifacts_diff_clipped, diff.diff.lines.size - MAX_DIFF_LINES),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingRollback?.let { version ->
        AlertDialog(
            onDismissRequest = { pendingRollback = null },
            title = { Text(stringResource(R.string.artifacts_rollback_title)) },
            text = {
                Text(stringResource(R.string.artifacts_rollback_body, version.seq))
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRollback = null
                    viewModel.rollbackTo(version)
                }) {
                    Text(stringResource(R.string.artifacts_rollback_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRollback = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

private const val MAX_DIFF_LINES = 800

@Composable
private fun StatusBanner(message: String?, error: String?) {
    val palette = MaterialTheme.colorScheme
    val text = error ?: message ?: return
    val isError = error != null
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
private fun VersionRow(
    row: ArtifactVersionsViewModel.VersionRow,
    selected: Boolean,
    head: Boolean,
    onClick: () -> Unit,
    onRollback: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (selected) palette.primaryContainer.copy(alpha = 0.35f) else Color.Transparent,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f).clickable(onClick = onClick),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = row.label + if (head) stringResource(R.string.artifacts_version_head_suffix) else "",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.onSurface,
            )
            Text(
                text = "${row.version.size} B · ${row.version.sha256.take(12)}…",
                style = MaterialTheme.typography.labelSmall,
                color = palette.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!row.contentAvailable) {
                Text(
                    text = stringResource(R.string.artifacts_version_unavailable),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.error,
                )
            }
        }
        if (!head && row.contentAvailable) {
            IconButton(onClick = onRollback) {
                Icon(
                    Icons.Default.Restore,
                    contentDescription = stringResource(R.string.artifacts_rollback_action),
                    tint = palette.primary,
                )
            }
        }
    }
}

@Composable
private fun DiffHeader(from: String, to: String) {
    Text(
        text = stringResource(R.string.artifacts_diff_title, from, to),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun DiffLine(line: VersionDiff.Line) {
    val palette = MaterialTheme.colorScheme
    val (bg, fg, prefix) = when (line.op) {
        VersionDiff.Op.ADD -> Triple(
            Color(0x1A2E7D32), Color(0xFF2E7D32), "+",
        )
        VersionDiff.Op.DELETE -> Triple(
            Color(0x1AC62828), Color(0xFFC62828), "-",
        )
        VersionDiff.Op.EQUAL -> Triple(Color.Transparent, palette.onSurfaceVariant, " ")
    }
    SelectionContainer {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(bg)
                .padding(horizontal = 16.dp, vertical = 1.dp),
        ) {
            Text(
                text = prefix,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = fg,
                modifier = Modifier.width(12.dp),
            )
            Text(
                text = line.text.ifEmpty { " " },
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = fg,
            )
        }
    }
}

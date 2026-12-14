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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import com.openminis.app.artifacts.ArtifactBlobGarbageCollector
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.artifacts.ArtifactCompleteness
import com.openminis.app.artifacts.ArtifactState

/**
 * [P1-artifact-center] 一个会话的成果列表。
 *
 * 布局刻意选"一行一个文件 + 状态徽标"，不做网格：用户来这里是为了回答
 * "这次跑出了什么"，状态比缩略图重要。来源可信度直接写在行上，因为
 * 这正是本项目的核心承诺 —— 不把"看见了"说成"产生了"。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtifactsScreen(
    viewModel: ArtifactsViewModel,
    onBack: () -> Unit,
    onOpenArtifact: (String) -> Unit,
) {
    val state by viewModel.state.collectAsState()
    // [P1-artifacts-fix] 导出后要 startActivity 弹分享面板。
    val context = androidx.compose.ui.platform.LocalContext.current
    val gcPreview = state.gcPreview

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.artifacts_title),
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.common_back),
                        )
                    }
                },
                actions = {
                    // [P1-artifacts-fix] 打包导出：把本会话成果打成一个 zip
                    // 交给系统分享。库里有、磁盘没了的会写进 _skipped.txt。
                    IconButton(
                        onClick = {
                            viewModel.exportZip { chooser ->
                                runCatching { context.startActivity(chooser) }
                            }
                        },
                        enabled = !state.exporting && state.rows.isNotEmpty(),
                    ) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = stringResource(R.string.artifacts_export),
                        )
                    }
                    IconButton(onClick = { viewModel.scan() }, enabled = !state.scanning) {
                        if (state.scanning) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.artifacts_scan))
                        }
                    }
                    IconButton(onClick = { viewModel.previewBlobCleanup() }, enabled = !state.gcScanning) {
                        if (state.gcScanning) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.DeleteSweep, contentDescription = stringResource(R.string.artifacts_cleanup))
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
                        state.scan?.let { scan ->
                            item(key = "scan") { ScanBanner(scan) }
                        }
                        items(state.rows, key = { it.artifact.id }) { row ->
                            ArtifactRow(
                                name = viewModel.displayName(row),
                                relPath = row.artifact.relPath,
                                state = row.state,
                                versionCount = row.versionCount,
                                onClick = { onOpenArtifact(row.artifact.id) },
                            )
                        }
                    }
                }
            }
        }
    }
    gcPreview?.let { preview ->
        BlobCleanupDialog(
            preview = preview,
            scanning = state.gcScanning,
            onDismiss = { viewModel.cancelBlobCleanup() },
            onConfirm = { viewModel.applyBlobCleanup() },
            onDays = viewModel::previewBlobCleanup,
        )
    }
    if (state.gcFailed || state.gcDeleted != null) {
        AlertDialog(
            onDismissRequest = viewModel::cancelBlobCleanup,
            text = {
                Text(if (state.gcFailed) stringResource(R.string.artifacts_cleanup_failed)
                    else stringResource(R.string.artifacts_cleanup_result, state.gcDeleted ?: 0, state.gcSkipped))
            },
            confirmButton = {
                TextButton(onClick = viewModel::cancelBlobCleanup) { Text(stringResource(R.string.common_close)) }
            },
        )
    }
}

@Composable
private fun ScanBanner(scan: ArtifactsViewModel.ScanSummary) {
    val partial = scan.completeness != ArtifactCompleteness.COMPLETE
    val palette = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background((if (partial) palette.errorContainer else palette.surfaceVariant).copy(alpha = 0.5f))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = stringResource(R.string.artifacts_scan_summary, scan.added, scan.modified, scan.deleted),
            style = MaterialTheme.typography.bodyMedium,
            color = if (partial) palette.onErrorContainer else palette.onSurface,
        )
        if (partial) {
            // PARTIAL 不是错误，但必须说清"没扫全" —— 不许让用户以为看到的是全部。
            Text(
                text = stringResource(R.string.artifacts_scan_partial),
                style = MaterialTheme.typography.bodySmall,
                color = palette.onErrorContainer,
            )
        }
    }
}

@Composable
private fun EmptyState(error: String?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = if (error != null) stringResource(R.string.artifacts_load_failed) else stringResource(R.string.artifacts_empty),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = error ?: stringResource(R.string.artifacts_empty_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ArtifactRow(
    name: String,
    relPath: String,
    state: ArtifactState,
    versionCount: Int,
    onClick: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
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
                Icons.Default.Description,
                contentDescription = null,
                tint = palette.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = relPath,
                style = MaterialTheme.typography.bodySmall,
                color = palette.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.artifacts_versions_count, versionCount),
                style = MaterialTheme.typography.labelSmall,
                color = palette.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
        StateBadge(state)
    }
}

@Composable
private fun StateBadge(state: ArtifactState) {
    val palette = MaterialTheme.colorScheme
    val (color, icon, label) = when (state) {
        ArtifactState.VERIFIED -> Triple(
            palette.primary, Icons.Default.CheckCircle, stringResource(R.string.artifacts_state_verified),
        )
        ArtifactState.UNVERIFIED -> Triple(
            palette.tertiary, Icons.Default.HelpOutline, stringResource(R.string.artifacts_state_unverified),
        )
        ArtifactState.PARTIAL -> Triple(
            palette.error, Icons.Default.Warning, stringResource(R.string.artifacts_state_partial),
        )
        ArtifactState.EXPIRED -> Triple(
            palette.outline, Icons.Default.Warning, stringResource(R.string.artifacts_state_expired),
        )
    }
    Row(
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(13.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun BlobCleanupDialog(
    preview: ArtifactBlobGarbageCollector.Preview,
    onDays: (Int) -> Unit,
    scanning: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    fun size(bytes: Long) = android.text.format.Formatter.formatFileSize(context, bytes)
    val bytes = preview.candidates.sumOf { it.bytes }
    val message = when {
        preview.partial -> stringResource(R.string.artifacts_cleanup_partial)
        preview.candidates.isEmpty() -> stringResource(R.string.artifacts_cleanup_empty)
        else -> stringResource(R.string.artifacts_cleanup_preview, preview.candidates.size, size(bytes))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.artifacts_cleanup_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!preview.partial) Text(stringResource(R.string.artifacts_cleanup_total, size(preview.totalBytes)))
                Text(stringResource(R.string.artifacts_cleanup_retention))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (days in listOf(1, 7, 30)) {
                        FilterChip(
                            selected = preview.minAgeMillis == days * ArtifactBlobGarbageCollector.MIN_AGE_MILLIS,
                            onClick = { onDays(days) },
                            enabled = !scanning,
                            label = { Text(stringResource(R.string.artifacts_cleanup_days, days)) },
                        )
                    }
                }
                Text(message)
            }
        },
        confirmButton = {
            if (!preview.partial && preview.candidates.isNotEmpty()) {
                TextButton(onClick = onConfirm, enabled = !scanning) {
                    Text(stringResource(R.string.common_delete))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !scanning) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

package com.openminis.app.ui.subagent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.openminis.app.R
import com.openminis.app.tools.SubagentRunExport
import com.openminis.app.tools.SubagentRunRegistry

internal data class SubagentExportActions(
    val copy: () -> Unit,
    val save: () -> Unit,
    val busy: Boolean,
)

/** Registered outside the menu: closing an overflow menu must not unregister SAF. */
@Composable
internal fun rememberSubagentExportActions(
    run: SubagentRunRegistry.Run?,
    statusLabel: String,
): SubagentExportActions {
    val context = LocalContext.current
    val exporter: SubagentRunExportViewModel = viewModel(key = "subagent-run-export:${run?.id ?: "none"}")
    val exportState by androidx.compose.runtime.key(exporter) { exporter.state.collectAsState() }
    var pendingText by rememberSaveable(run?.id) { mutableStateOf<String?>(null) }
    val writing = exportState.busy || exportState.completion != null
    val labels = SubagentRunExport.Labels(
        title = stringResource(R.string.subagent_export_title),
        task = stringResource(R.string.subagent_export_task),
        status = stringResource(R.string.subagent_export_status),
        result = stringResource(R.string.subagent_export_result),
        emptyResult = stringResource(R.string.subagent_export_empty),
        activeSnapshot = stringResource(R.string.subagent_export_active),
        artifacts = stringResource(R.string.subagent_export_artifacts),
        journal = stringResource(R.string.subagent_export_journal),
        error = stringResource(R.string.subagent_export_error),
        model = stringResource(R.string.subagent_export_model),
        usage = stringResource(R.string.subagent_export_usage),
        unknown = stringResource(R.string.subagent_export_unknown),
    )
    val copied = stringResource(R.string.subagent_export_copied)
    val saved = stringResource(R.string.subagent_export_saved)
    val failed = stringResource(R.string.subagent_export_failed)
    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    LaunchedEffect(exporter, exportState.completion?.id) {
        val completion = exportState.completion ?: return@LaunchedEffect
        when (completion.outcome) {
            is SubagentDocumentOperation.Outcome.Success -> toast(saved)
            is SubagentDocumentOperation.Outcome.Failure -> toast(failed)
            SubagentDocumentOperation.Outcome.Cancelled -> Unit
        }
        pendingText = null
        exporter.consume(completion.id)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val text = pendingText
        if (uri != null && text != null) {
            exporter.write(uri, text)
        } else if (uri == null) {
            pendingText = null
        }
    }
    return SubagentExportActions(
        copy = {
            if (run != null) {
                try {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText(labels.title, SubagentRunExport.markdown(run, labels, statusLabel)))
                    toast(copied)
                } catch (_: Exception) {
                    toast(failed)
                }
            }
        },
        save = {
            if (run != null && pendingText == null && !writing) {
                // Snapshot at the tap, not after the user returns from the picker.
                pendingText = SubagentRunExport.markdown(run, labels, statusLabel)
                try {
                    launcher.launch(SubagentRunExport.fileName(run.id))
                } catch (_: Exception) {
                    pendingText = null
                    toast(failed)
                }
            }
        },
        busy = pendingText != null || writing,
    )
}

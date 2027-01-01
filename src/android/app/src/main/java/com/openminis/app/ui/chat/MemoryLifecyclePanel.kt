package com.openminis.app.ui.chat

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.repository.MemoryChange
import com.openminis.app.data.repository.MemoryConfirmation
import com.openminis.app.data.repository.MemoryState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Every mutation needs an explicit button plus a complete before/after preview.
 * No Markdown, model output or saved source label can enter the confirmation path.
 */
@Composable
internal fun MemoryLifecyclePanel(vm: ChatViewModel, sheet: SheetMemory) {
    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var snapshot by remember(sheet.scope) { mutableStateOf<MemoryLifecycleSnapshot?>(null) }
    var preview by remember(sheet.scope) { mutableStateOf<MemoryLifecyclePreview?>(null) }
    var oldId by remember(sheet.scope) { mutableStateOf<String?>(null) }
    var busy by remember(sheet.scope) { mutableStateOf(false) }
    var failed by remember(sheet.scope) { mutableStateOf(false) }
    var revision by remember(sheet.scope) { mutableStateOf(0) }
    fun toast() = Toast.makeText(context, R.string.reply_expired, Toast.LENGTH_SHORT).show()
    DisposableEffect(vm, sheet.scope, lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE ||
                event == androidx.lifecycle.Lifecycle.Event.ON_STOP ||
                event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) {
                vm.discardMemoryLifecycle()
                preview = null
                oldId = null
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            vm.discardMemoryLifecycle()
        }
    }
    LaunchedEffect(preview) {
        val shown = preview ?: return@LaunchedEffect
        val remaining = MEMORY_LIFECYCLE_APPROVAL_TTL_MILLIS -
            (android.os.SystemClock.elapsedRealtime() - shown.createdAt)
        kotlinx.coroutines.delay(remaining.coerceAtLeast(0L))
        vm.discardMemoryLifecycle(shown)
        if (preview === shown) preview = null
    }
    LaunchedEffect(vm, sheet.scope, revision) {
        busy = true
        try {
            snapshot = vm.memoryLifecycleSnapshot(sheet)
            failed = snapshot == null
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { snapshot = null; failed = true }
        finally { busy = false }
    }
    fun prepare(change: MemoryChange) {
        val current = snapshot ?: return
        if (busy || preview != null) return
        busy = true
        scope.launch {
            try {
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
                val next = vm.prepareMemoryLifecycle(current, change)
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    vm.discardMemoryLifecycle(next)
                    return@launch
                }
                if (next == null) toast() else preview = next
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { toast() }
            finally { busy = false }
        }
    }
    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.memory_lifecycle_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.memory_lifecycle_explain), style = MaterialTheme.typography.bodySmall)
        if (failed) Text(stringResource(R.string.memory_scope_unavailable))
        val records = snapshot?.records.orEmpty()
        if (!busy && !failed && records.isEmpty()) Text(stringResource(R.string.memory_lifecycle_empty))
        for (row in records) {
            val record = row.record
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(row.summary, style = MaterialTheme.typography.bodyMedium)
                Text("${record.file} · ${record.id}", style = MaterialTheme.typography.labelSmall)
                Text(row.statusLabel, style = MaterialTheme.typography.labelSmall)
                if (record.state == MemoryState.ACTIVE || record.state == MemoryState.PENDING) {
                    Row {
                        if (record.confirmation != MemoryConfirmation.USER_CONFIRMED) {
                            TextButton(enabled = !busy && preview == null, onClick = { prepare(MemoryChange.Confirm(record.id)) }) {
                                Text(stringResource(R.string.memory_lifecycle_confirm))
                            }
                        }
                        if (record.state == MemoryState.PENDING) {
                            TextButton(enabled = !busy && preview == null, onClick = { prepare(MemoryChange.Activate(record.id)) }) {
                                Text(stringResource(R.string.memory_lifecycle_activate))
                            }
                        }
                        TextButton(enabled = !busy && preview == null, onClick = { prepare(MemoryChange.Revoke(record.id)) }) {
                            Text(stringResource(R.string.memory_action_revoke))
                        }
                    }
                }
                if (record.state == MemoryState.ACTIVE) {
                    TextButton(enabled = !busy && preview == null, onClick = { oldId = if (oldId == record.id) null else record.id }) {
                        Text(stringResource(if (oldId == record.id) R.string.memory_lifecycle_old_selected else R.string.memory_lifecycle_select_old))
                    }
                    val previous = oldId
                    if (previous != null && previous != record.id && record.confirmation == MemoryConfirmation.USER_CONFIRMED) {
                        TextButton(enabled = !busy && preview == null, onClick = {
                            prepare(MemoryChange.Supersede(record.id, previous))
                        }) { Text(stringResource(R.string.memory_lifecycle_replace_old)) }
                    }
                }
            }
        }
    }
    val current = preview
    if (current != null) {
        var reviewed by remember(current) { mutableStateOf(false) }
        fun dismiss() {
            if (busy) return
            vm.discardMemoryLifecycle(current)
            preview = null
        }
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text(stringResource(R.string.memory_lifecycle_preview)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.memory_lifecycle_preview_explain))
                    for (change in current.approval.changes) {
                        val before = change.before.record
                        val after = change.after.record
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("${before.file} · ${before.id}", style = MaterialTheme.typography.labelMedium)
                                Text(change.before.original, style = MaterialTheme.typography.bodySmall)
                                Text("${change.before.statusLabel}\n↓\n${change.after.statusLabel}", style = MaterialTheme.typography.labelSmall)
                                Text("source=${before.source}; created=${before.createdAt}; updated=${before.updatedAt} → ${after.updatedAt}; " +
                                    "replaces=${before.replaces} → ${after.replaces}; replacedBy=${before.replacedBy} → ${after.replacedBy}; " +
                                    "validFrom=${after.validFrom}; validUntil=${after.validUntil}", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    if (current.approval.blocksFutureIdenticalBody) {
                        Text(stringResource(R.string.memory_lifecycle_body_revoke_explain))
                    }
                    Row {
                        Checkbox(checked = reviewed, onCheckedChange = { reviewed = it }, enabled = !busy)
                        Text(stringResource(R.string.memory_lifecycle_reviewed), style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = reviewed && !busy, onClick = {
                    if (!reviewed || busy) return@TextButton
                    busy = true
                    scope.launch {
                        try {
                            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
                            val applied = vm.confirmMemoryLifecycle(current)
                            if (!applied) toast()
                            preview = null
                            oldId = null
                            revision++
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { vm.discardMemoryLifecycle(current); preview = null; toast() }
                        finally { busy = false }
                    }
                }) { Text(stringResource(R.string.memory_lifecycle_apply)) }
            },
            dismissButton = { TextButton(onClick = ::dismiss, enabled = !busy) { Text(stringResource(R.string.memory_lifecycle_cancel)) } },
        )
    }
}

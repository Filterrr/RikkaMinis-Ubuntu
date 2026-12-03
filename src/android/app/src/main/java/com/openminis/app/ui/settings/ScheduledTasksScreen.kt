package com.openminis.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.data.ScheduledTask
import com.openminis.app.data.ScheduledTaskScheduler
import com.openminis.app.data.ScheduledTaskStore
import com.openminis.app.scheduled.ScheduledTaskActions
import com.openminis.app.scheduled.ScheduledTaskFormat
import com.openminis.app.ui.theme.ChatColors

/**
 * [feat/scheduled-agent-ux] Scheduled-task management.
 *
 * Before this screen the only way to see a task was to ask the model to
 * `list`, and the only way to stop one was to ask the model to `remove`.
 * Here the user gets the list, next-fire time, last outcome, per-task
 * enable/disable, edit, run-now, view-result and delete.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledTasksScreen(
    onBack: () -> Unit,
    onOpenSession: (String) -> Unit,
) {
    val context = LocalContext.current
    var tasks by remember { mutableStateOf<List<ScheduledTask>>(emptyList()) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<ScheduledTask?>(null) }
    var exactAllowed by remember { mutableStateOf(true) }
    // [feat/scheduled-role-binding] The configured roster, offered as "run as".
    // Read once per screen open: the roster is edited on another screen, and a
    // task keeps the NAME it was saved with (repo normalises unknown names at
    // fire time), so a stale list here cannot break an existing task.
    var agentRoles by remember {
        mutableStateOf<List<String>>(emptyList())
    }
    LaunchedEffect(Unit) {
        agentRoles = (context.applicationContext as? MinisApp)
            ?.providerRepository?.subAgents.orEmpty()
            .filterNot { it.isBuiltIn }
            .map { it.name }
    }

    LaunchedEffect(refreshTick) {
        tasks = ScheduledTaskStore.load(context).sortedBy { it.triggerAtMillis }
        exactAllowed = ScheduledTaskScheduler.canScheduleExact(context)
    }

    // While this screen is open, keep the list fresh: a run started from here
    // (or by an alarm) flips to RUNNING and then to OK/FAILED without the user
    // having to leave and come back. 5 s is cheap (one small JSON file).
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(5_000L)
            refreshTick++
        }
    }

    fun reload() {
        refreshTick++
    }

    SettingsScaffold(
        title = stringResource(R.string.scheduled_tasks_title),
        onBack = onBack,
        actions = {
            TextButton(onClick = { creating = true }) {
                Text(stringResource(R.string.scheduled_task_new))
            }
        },
    ) {
        if (tasks.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.scheduled_tasks_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.scheduled_tasks_empty_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            SettingsSection(
                header = stringResource(R.string.scheduled_tasks_section_active),
            ) {
                tasks.forEachIndexed { index, task ->
                    ScheduledTaskRow(
                        task = task,
                        onToggle = { enabled ->
                            ScheduledTaskActions.setEnabled(context, task, enabled)
                            reload()
                        },
                        onEdit = { editingId = task.id },
                        onDelete = { deleteTarget = task },
                        onRunNow = {
                            ScheduledTaskActions.runNow(context, task.id)
                            reload()
                        },
                        onViewResult = task.lastSessionId?.takeIf { it.isNotBlank() }?.let { sid ->
                            { onOpenSession(sid) }
                        },
                    )
                    if (index != tasks.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                }
            }
        }

        if (!exactAllowed) {
            Text(
                text = stringResource(R.string.scheduled_task_exact_alarm_missing),
                style = MaterialTheme.typography.bodySmall,
                color = ChatColors.warningText,
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp),
            )
        }
    }

    if (creating) {
        ScheduledTaskEditorDialog(
            initial = null,
            showTemplates = true,
            agentRoles = agentRoles,
            onDismiss = { creating = false },
            onSaved = { creating = false; reload() },
        )
    }

    editingId?.let { id ->
        tasks.firstOrNull { it.id == id }?.let { task ->
            ScheduledTaskEditorDialog(
                initial = task,
                agentRoles = agentRoles,
                onDismiss = { editingId = null },
                onSaved = { editingId = null; reload() },
            )
        }
    }

    deleteTarget?.let { task ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.scheduled_task_delete)) },
            text = { Text(stringResource(R.string.scheduled_task_delete_confirm, task.label)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        ScheduledTaskActions.remove(context, task.id)
                        deleteTarget = null
                        reload()
                    },
                ) {
                    Text(stringResource(R.string.scheduled_task_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.scheduled_task_cancel))
                }
            },
        )
    }
}

@Composable
private fun ScheduledTaskRow(
    task: ScheduledTask,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onRunNow: () -> Unit,
    onViewResult: (() -> Unit)?,
) {
    val meta = buildList {
        add(stringResource(R.string.scheduled_task_next, ScheduledTaskFormat.formatTrigger(task.triggerAtMillis)))
        if (task.daily) add(stringResource(R.string.scheduled_task_daily))
        add(
            stringResource(
                if (task.mode == ScheduledTask.MODE_AGENT) R.string.scheduled_task_mode_agent
                else R.string.scheduled_task_mode_notify,
            ),
        )
        if (task.mode == ScheduledTask.MODE_AGENT) {
            add(
                stringResource(
                    when (task.outputMode) {
                        ScheduledTask.OUTPUT_SESSION -> R.string.scheduled_task_output_session
                        ScheduledTask.OUTPUT_NEW -> R.string.scheduled_task_output_new
                        else -> R.string.scheduled_task_output_dedicated
                    },
                ),
            )
            add(stringResource(R.string.scheduled_task_budget_short, task.maxMinutes))
        }
    }.joinToString(" · ")

    val statusText = when (task.lastStatus) {
        ScheduledTask.STATUS_RUNNING -> stringResource(R.string.scheduled_task_status_running)
        ScheduledTask.STATUS_OK -> stringResource(R.string.scheduled_task_status_ok)
        ScheduledTask.STATUS_FAILED -> stringResource(R.string.scheduled_task_status_failed)
        else -> stringResource(R.string.scheduled_task_status_none)
    }
    val statusColor = when (task.lastStatus) {
        ScheduledTask.STATUS_RUNNING -> ChatColors.link
        ScheduledTask.STATUS_OK -> ChatColors.success
        ScheduledTask.STATUS_FAILED -> ChatColors.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val whenText = if (task.lastRunAtMillis > 0) {
        " · " + ScheduledTaskFormat.formatTrigger(task.lastRunAtMillis)
    } else {
        ""
    }
    val summary = task.lastSummary.takeIf { it.isNotBlank() && task.lastStatus != ScheduledTask.STATUS_RUNNING }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(checked = task.enabled, onCheckedChange = onToggle)
        }
        Text(
            text = statusText + whenText + (summary?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = statusColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onRunNow) {
                Text(stringResource(R.string.scheduled_task_run_now))
            }
            if (onViewResult != null) {
                TextButton(onClick = onViewResult) {
                    Text(stringResource(R.string.scheduled_task_view_result))
                }
            }
            TextButton(onClick = onEdit) {
                Text(stringResource(R.string.scheduled_task_edit))
            }
            TextButton(onClick = onDelete) {
                Text(
                    text = stringResource(R.string.scheduled_task_delete),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

package com.openminis.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.window.Dialog
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.data.ScheduledTask
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.scheduled.ScheduledTaskActions
import com.openminis.app.scheduled.ScheduledTaskFormat
import java.util.Calendar

/**
 * [feat/scheduled-agent-ux] Create/edit one scheduled task.
 *
 * Shared by the management screen and the chat long-press entry so both
 * produce the same row. The time field accepts the same two shapes as the
 * `schedule_task` tool (`HH:mm`, `yyyy-MM-dd HH:mm`); everything else is
 * chips/switches. The task is persisted by [ScheduledTaskActions].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ScheduledTaskEditorDialog(
    initial: ScheduledTask? = null,
    prefillPrompt: String = "",
    showTemplates: Boolean = false,
    /**
     * [feat/scheduled-role-binding] Configured sub-agent names this task can
     * run as. Empty = the picker is not shown at all, so the dialog stays
     * exactly as it was on a roster-less install.
     */
    agentRoles: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onSaved: (ScheduledTask) -> Unit,
) {
    val context = LocalContext.current
    var label by remember { mutableStateOf(initial?.label.orEmpty()) }
    var prompt by remember { mutableStateOf(initial?.prompt ?: prefillPrompt) }
    var timeText by remember {
        mutableStateOf(
            when {
                initial == null -> ScheduledTaskFormat.timeOfDay(System.currentTimeMillis() + 3_600_000L)
                initial.daily -> ScheduledTaskFormat.timeOfDay(initial.triggerAtMillis)
                else -> ScheduledTaskFormat.fullDateTime(initial.triggerAtMillis)
            },
        )
    }
    var daily by remember { mutableStateOf(initial?.daily ?: false) }
    var mode by remember { mutableStateOf(initial?.mode ?: ScheduledTask.MODE_AGENT) }
    var maxMinutes by remember {
        mutableFloatStateOf((initial?.maxMinutes ?: ScheduledTask.DEFAULT_AGENT_MINUTES).toFloat())
    }
    var outputMode by remember {
        mutableStateOf(initial?.outputMode ?: ScheduledTask.OUTPUT_DEDICATED)
    }
    var outputSessionId by remember { mutableStateOf(initial?.outputSessionId) }
    // [feat/scheduled-role-binding] Blank = general runtime.
    var agentRole by remember { mutableStateOf(initial?.agentRole) }
    // [feat/scheduled-silent-patrol] Only notify on ALERT/failure.
    var silentWhenOk by remember { mutableStateOf(initial?.silentWhenOk ?: false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    var showChatPicker by remember { mutableStateOf(false) }

    var sessions by remember { mutableStateOf<List<ChatSessionEntity>>(emptyList()) }
    LaunchedEffect(Unit) {
        sessions = (context.applicationContext as? MinisApp)
            ?.chatRepository?.listRootSessions().orEmpty()
    }
    val selectedChatTitle = sessions.firstOrNull { it.id == outputSessionId }?.title
        ?: outputSessionId

    fun applyTemplate(titleRes: Int, promptRes: Int, hour: Int, minute: Int, templateDaily: Boolean) {
        label = context.getString(titleRes)
        prompt = context.getString(promptRes)
        daily = templateDaily
        timeText = if (templateDaily) {
            "%02d:%02d".format(hour, minute)
        } else {
            ScheduledTaskFormat.fullDateTime(
                ScheduledTaskFormat.nextWeekdayAt(Calendar.SUNDAY, hour, minute),
            )
        }
    }

    val templates = listOf(
        Template(R.string.scheduled_template_morning, R.string.scheduled_template_morning_prompt, 8, 0, true),
        Template(R.string.scheduled_template_market, R.string.scheduled_template_market_prompt, 15, 30, true),
        Template(R.string.scheduled_template_health, R.string.scheduled_template_health_prompt, 9, 0, true),
        Template(R.string.scheduled_template_weekly, R.string.scheduled_template_weekly_prompt, 20, 0, false),
    )

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            ) {
                Text(
                    text = stringResource(
                        if (initial == null) R.string.scheduled_task_create_title
                        else R.string.scheduled_task_edit,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(12.dp))

                if (showTemplates && initial == null) {
                    Text(
                        text = stringResource(R.string.scheduled_task_templates),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        templates.forEach { t ->
                            AssistChip(
                                onClick = {
                                    applyTemplate(t.titleRes, t.promptRes, t.hour, t.minute, t.daily)
                                },
                                label = { Text(stringResource(t.titleRes)) },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(stringResource(R.string.scheduled_task_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text(stringResource(R.string.scheduled_task_prompt)) },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = timeText,
                        onValueChange = { timeText = it; errorRes = null },
                        label = { Text(stringResource(R.string.scheduled_task_time)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(R.string.scheduled_task_daily_repeat),
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Switch(checked = daily, onCheckedChange = { daily = it })
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == ScheduledTask.MODE_AGENT,
                        onClick = { mode = ScheduledTask.MODE_AGENT },
                        label = { Text(stringResource(R.string.scheduled_task_mode_agent)) },
                    )
                    FilterChip(
                        selected = mode == ScheduledTask.MODE_NOTIFY,
                        onClick = { mode = ScheduledTask.MODE_NOTIFY },
                        label = { Text(stringResource(R.string.scheduled_task_mode_notify)) },
                    )
                }

                if (mode == ScheduledTask.MODE_AGENT) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.scheduled_task_budget, maxMinutes.toInt()),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Slider(
                        value = maxMinutes,
                        onValueChange = { maxMinutes = it },
                        valueRange = ScheduledTask.MIN_AGENT_MINUTES.toFloat()..ScheduledTask.MAX_AGENT_MINUTES.toFloat(),
                        steps = ScheduledTask.MAX_AGENT_MINUTES - ScheduledTask.MIN_AGENT_MINUTES - 1,
                    )

                    Text(
                        text = stringResource(R.string.scheduled_task_output),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = outputMode == ScheduledTask.OUTPUT_DEDICATED,
                            onClick = { outputMode = ScheduledTask.OUTPUT_DEDICATED },
                            label = { Text(stringResource(R.string.scheduled_task_output_dedicated)) },
                        )
                        FilterChip(
                            selected = outputMode == ScheduledTask.OUTPUT_SESSION,
                            onClick = { outputMode = ScheduledTask.OUTPUT_SESSION },
                            label = { Text(stringResource(R.string.scheduled_task_output_session)) },
                        )
                        FilterChip(
                            selected = outputMode == ScheduledTask.OUTPUT_NEW,
                            onClick = { outputMode = ScheduledTask.OUTPUT_NEW },
                            label = { Text(stringResource(R.string.scheduled_task_output_new)) },
                        )
                    }
                    if (outputMode == ScheduledTask.OUTPUT_SESSION) {
                        TextButton(onClick = { showChatPicker = true }) {
                            Text(
                                text = selectedChatTitle
                                    ?: stringResource(R.string.scheduled_task_pick_chat),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // [feat/scheduled-role-binding] Run AS a configured agent.
                    if (agentRoles.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.scheduled_task_agent_role),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = agentRole == null,
                                onClick = { agentRole = null },
                                label = { Text(stringResource(R.string.scheduled_task_role_general)) },
                            )
                            agentRoles.forEach { role ->
                                FilterChip(
                                    selected = agentRole == role,
                                    onClick = { agentRole = role },
                                    label = { Text(role) },
                                )
                            }
                        }
                    }

                    // [feat/scheduled-silent-patrol] Patrol mode.
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.foundation.layout.Column(
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = stringResource(R.string.scheduled_task_silent_title),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = stringResource(R.string.scheduled_task_silent_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = silentWhenOk, onCheckedChange = { silentWhenOk = it })
                    }
                }

                errorRes?.let { res ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(res),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.scheduled_task_cancel))
                    }
                    TextButton(
                        onClick = {
                            val at = ScheduledTaskFormat.parseTrigger(timeText)
                            val validation = if (prompt.isBlank()) {
                                R.string.scheduled_task_prompt_required
                            } else if (at == null) {
                                R.string.scheduled_task_time_invalid
                            } else if (at <= System.currentTimeMillis()) {
                                R.string.scheduled_task_time_past
                            } else if (outputMode == ScheduledTask.OUTPUT_SESSION && outputSessionId == null) {
                                R.string.scheduled_task_output_session_required
                            } else {
                                null
                            }
                            errorRes = validation
                            if (validation == null && at != null) {
                                val saved = ScheduledTaskActions.save(
                                    context = context,
                                    existingId = initial?.id,
                                    draft = ScheduledTaskActions.Draft(
                                        label = label,
                                        prompt = prompt,
                                        triggerAtMillis = at,
                                        daily = daily,
                                        mode = mode,
                                        maxMinutes = maxMinutes.toInt(),
                                        outputMode = outputMode,
                                        outputSessionId = outputSessionId,
                                        agentRole = if (mode == ScheduledTask.MODE_AGENT) agentRole else null,
                                        // [feat/scheduled-silent-patrol] Ignored in notify mode.
                                        silentWhenOk = mode == ScheduledTask.MODE_AGENT && silentWhenOk,
                                    ),
                                )
                                if (saved != null) onSaved(saved)
                                else errorRes = R.string.scheduled_task_save_failed
                            }
                        },
                    ) {
                        Text(stringResource(R.string.scheduled_task_save))
                    }
                }
            }
        }
    }

    if (showChatPicker) {
        ChatPickerDialog(
            sessions = sessions,
            selectedId = outputSessionId,
            onPick = { id -> outputSessionId = id; showChatPicker = false; errorRes = null },
            onDismiss = { showChatPicker = false },
        )
    }
}

private data class Template(
    val titleRes: Int,
    val promptRes: Int,
    val hour: Int,
    val minute: Int,
    val daily: Boolean,
)

/** [feat/scheduled-agent-ux] Pick an existing root chat as a run destination. */
@Composable
private fun ChatPickerDialog(
    sessions: List<ChatSessionEntity>,
    selectedId: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .padding(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.scheduled_task_pick_chat),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(8.dp),
                )
                if (sessions.isEmpty()) {
                    Text(
                        text = stringResource(R.string.scheduled_task_pick_chat_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                } else {
                    LazyColumn {
                        items(sessions, key = { it.id }) { session ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(session.id) }
                                    .padding(vertical = 6.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = session.id == selectedId,
                                    onClick = { onPick(session.id) },
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = com.openminis.app.data.SessionTitleSanitizer.display(
                                            session.title,
                                            stringResource(R.string.scheduled_task_untitled_chat),
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = ScheduledTaskFormat.formatTrigger(session.updatedAt),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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

package com.openminis.app.ui.chat

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.conversation.ProjectActions
import com.openminis.app.conversation.ProjectTrial
import com.openminis.app.conversation.TaskPlan
import com.openminis.app.conversation.ProjectLessons
import com.openminis.app.conversation.ProjectDialog
import com.openminis.app.conversation.ProjectInput
import com.openminis.app.conversation.ProjectResult
import com.openminis.app.conversation.AnalysisOrder
import com.openminis.app.conversation.AnalysisStep
import com.openminis.app.conversation.ProjectAnalysis
import com.openminis.app.conversation.ProjectStyle
import com.openminis.app.conversation.StyleScene
import com.openminis.app.conversation.ReplyValue
import com.openminis.app.conversation.ReplyChoice
import com.openminis.app.conversation.ReplyKey
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Narrow UI-thread port. Flows are the actual owner flows, not copied snapshots.
 * projectInput must include a monotonic composer revision (including ABA edits).
 * The adapter is stable for one owner; callbacks read the latest owner state.
 * ProjectActions owns persistence validation; this host owns gesture/lifecycle validity. */
internal interface ProjectSubmitPort {
    val projectChoiceRevision: kotlinx.coroutines.flow.StateFlow<Long>
    val projectComposerRevision: kotlinx.coroutines.flow.StateFlow<Long>
    val inputText: kotlinx.coroutines.flow.StateFlow<String>
    val memoryEnabled: kotlinx.coroutines.flow.StateFlow<Boolean>
    val attachments: kotlinx.coroutines.flow.StateFlow<List<*>>
    val sessionLoaded: kotlinx.coroutines.flow.StateFlow<Boolean>
    val projectTrial: ProjectTrial
    fun projectInput(): ProjectInput
    fun newProjectActions(): ProjectActions
    suspend fun resolvePlan(input: ProjectInput): TaskPlan.Decision?
    fun optionChoices(text: String): ProjectOptionChoices?
    fun setInputText(value: String, caretOverride: Int? = null)
    fun localTrial(raw: String, at: Long, ticket: ProjectTrial.Ticket?)
}

internal data class ProjectOptionChoices(val input: ProjectInput, val owner: String?, val topics: List<String>)

/** Composition owns pending confirmations; leaving the screen cannot replay an action. */
@Composable
internal fun rememberProjectSubmit(
    vm: ProjectSubmitPort,
    send: (String, com.openminis.app.conversation.LessonTrace?, Long, TaskPlan.Decision?, ProjectTrial.Ticket?) -> Unit,
    open: (String) -> Unit,
    trialPanel: @Composable (ProjectDialog.Lessons, Boolean, () -> Unit) -> Unit = { _, _, _ -> },
): (String, String?) -> Unit {
    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val sendNow by rememberUpdatedState(send)
    val openNow by rememberUpdatedState(open)
    val actions = remember(vm) { vm.newProjectActions() }
    var busy by remember(vm) { mutableStateOf(false) }
    var dialog by remember(vm) { mutableStateOf<ProjectDialog?>(null) }
    var choices by remember(vm) { mutableStateOf<TaskPlan.Decision?>(null) }
    var options by remember(vm) { mutableStateOf<ProjectOptionChoices?>(null) }
    var activeJob by remember(vm) { mutableStateOf<Job?>(null) }
    var attached by remember(vm, lifecycle) { mutableStateOf(true) }
    fun resumed() = attached && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun invalidate() {
        activeJob?.cancel()
        (dialog as? ProjectDialog.Lessons)?.let(actions::dismiss)
        (dialog as? ProjectDialog.Preferences)?.let(actions::dismiss)
        dialog = null
        choices = null
        options = null
    }
    // Do not use repeatOnLifecycle: resumption must never replay a manual gesture.
    DisposableEffect(vm, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP ||
                event == Lifecycle.Event.ON_DESTROY) invalidate()
        }
        lifecycle.addObserver(observer)
        onDispose { attached = false; lifecycle.removeObserver(observer); invalidate() }
    }
    fun notice(id: Int) = Toast.makeText(context, id, Toast.LENGTH_SHORT).show()
    fun clearIfSame(input: ProjectInput) {
        if (vm.projectInput() == input) vm.setInputText("")
    }
    fun runAction(input: ProjectInput, expected: ProjectDialog?, measurement: ProjectTrial.Ticket? = null,
                  operation: suspend () -> ProjectResult) {
        if (!resumed() || busy || dialog !== expected || vm.projectInput() != input) return
        val submittedAt = android.os.SystemClock.elapsedRealtime()
        busy = true
        // Enter cleanup before cancellation, then resume UI effects on Main even
        // if an ambient/test continuation interceptor resumes on an IO worker.
        activeJob = scope.launch(context = Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED) {
            try {
                currentCoroutineContext().ensureActive()
                vm.sessionLoaded.first { it }
                if (!resumed() || dialog !== expected || vm.projectInput() != input) return@launch
                val result = operation()
                currentCoroutineContext().ensureActive()
                dialog = null
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
                if (input != vm.projectInput()) {
                    notice(when (result) {
                        ProjectResult.Notice.SAVED -> R.string.reply_saved
                        ProjectResult.Notice.LEARNED -> R.string.learn_saved
                        else -> R.string.reply_expired
                    })
                    return@launch
                }
                when (result) {
                    is ProjectResult.Show -> dialog = result.dialog
                    is ProjectResult.Open -> {
                        // No pending-transfer slot, transcript copy, send, or automatic retry.
                        openNow(result.sessionId)
                        clearIfSame(input)
                    }
                    is ProjectResult.Send -> {
                        if (result.saved) notice(R.string.reply_saved)
                        if (result.learned) notice(R.string.learn_saved)
                        val once = (expected as? ProjectDialog.Preferences)?.proposal?.onceText
                        sendNow(once ?: input.text, result.lessonTrace, submittedAt, null, measurement)
                    }
                    is ProjectResult.Notice -> {
                        val id = when (result) {
                            ProjectResult.Notice.LEARNED -> R.string.learn_saved
                            ProjectResult.Notice.FULL -> R.string.learn_full
                            ProjectResult.Notice.NO_SUGGESTION -> R.string.analysis_no_suggestion
                            ProjectResult.Notice.NO_CORRECTION -> R.string.learn_no_correction
                            ProjectResult.Notice.NO_RECORD -> R.string.learn_no_record
                            ProjectResult.Notice.INVALID_LESSON -> R.string.learn_invalid
                            ProjectResult.Notice.SAVED -> R.string.reply_saved
                            ProjectResult.Notice.REMOVED -> R.string.reply_removed
                            ProjectResult.Notice.UNCHANGED -> R.string.reply_unchanged
                            ProjectResult.Notice.EXPIRED -> R.string.reply_expired
                            ProjectResult.Notice.UNAVAILABLE -> R.string.reply_unavailable
                        }
                        if ((result == ProjectResult.Notice.LEARNED && expected is ProjectDialog.Lessons && !expected.fromMenu) ||
                            result == ProjectResult.Notice.SAVED || result == ProjectResult.Notice.UNCHANGED ||
                            (result == ProjectResult.Notice.REMOVED && ProjectActions.isPrefs(input.text))) {
                            clearIfSame(input)
                        }
                        notice(id)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                dialog = null
                notice(R.string.reply_failed)
            } finally {
                busy = false
            }
        }.also { job -> job.invokeOnCompletion { vm.projectTrial.abandonIfArmed(measurement) } }
    }
    val pending = dialog
    fun dismiss() {
        if (!resumed() || busy || dialog !== pending || pending != null && vm.projectInput() != pending.input) return
        if (pending is ProjectDialog.Lessons) actions.dismiss(pending)
        if (pending is ProjectDialog.Preferences) actions.dismiss(pending)
        if (pending is ProjectDialog.Lessons && !pending.fromMenu && ProjectLessons.manage(pending.input.text)) {
            clearIfSame(pending.input)
        }
        if (pending is ProjectDialog.Preferences && ProjectActions.isPrefs(pending.input.text)) clearIfSame(pending.input)
        dialog = null
    }
    when (pending) {
        is ProjectDialog.Resume -> ResumeDialog(
            pending, !busy, ::dismiss,
            open = { runAction(pending.input, pending) { actions.resume(pending, here = false) } },
            here = { runAction(pending.input, pending) { actions.resume(pending, here = true) } },
        )
        is ProjectDialog.Lessons -> LessonsDialog(
            pending, !busy, ::dismiss,
            once = { runAction(pending.input, pending) { actions.once(pending) } },
            apply = { change, recordId -> runAction(pending.input, pending) { actions.learn(pending, change, recordId) } },
            trialPanel = { trialPanel(pending, !busy, ::dismiss) },
        )
        is ProjectDialog.Preferences -> PreferenceDialog(
            pending, !busy, ::dismiss,
            once = { runAction(pending.input, pending) { actions.sendOnce(pending) } },
            suggest = { slot -> runAction(pending.input, pending) { actions.suggest(pending, slot) } },
            apply = { key -> runAction(pending.input, pending) { actions.apply(pending, key) } },
        )
        null -> Unit
    }
    // Subscribe only for the lifetime of a local choice. A stale dialog cannot
    // continue showing another project's data or clear the replacement draft.
    val prompted = choices?.input ?: options?.input ?: dialog?.input
    if (prompted != null) {
        val scopeRevision by vm.projectChoiceRevision.collectAsState()
        val composerRevision by vm.projectComposerRevision.collectAsState()
        val text by vm.inputText.collectAsState()
        val memory by vm.memoryEnabled.collectAsState()
        val attachments by vm.attachments.collectAsState()
        LaunchedEffect(vm, prompted, scopeRevision, composerRevision, text, memory, attachments) {
            if (vm.projectInput() != prompted) {
                if (choices?.input == prompted) choices = null
                if (options?.input == prompted) options = null
                val stale = dialog
                if (stale != null && stale.input == prompted) {
                    if (stale is ProjectDialog.Preferences) actions.dismiss(stale)
                    if (stale is ProjectDialog.Lessons) actions.dismiss(stale)
                    dialog = null
                }
            }
        }
    }
    fun resolve(input: ProjectInput, submittedAt: Long, expected: TaskPlan.Decision? = null, tag: String? = null) {
        if (!resumed() || busy || choices !== expected || dialog != null || vm.projectInput() != input) return
        val measurement = if (expected == null) vm.projectTrial.armed() else null
        busy = true
        // Enter cleanup before cancellation, then resume UI effects on Main even
        // if an ambient/test continuation interceptor resumes on an IO worker.
        activeJob = scope.launch(context = Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED) {
            try {
                currentCoroutineContext().ensureActive()
                vm.sessionLoaded.first { it }
                if (!resumed() || choices !== expected || vm.projectInput() != input) return@launch
                val result = vm.resolvePlan(input)
                currentCoroutineContext().ensureActive()
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) || choices !== expected) {
                    measurement?.let { vm.projectTrial.clear(it) }
                    return@launch
                }
                choices = null
                when {
                    result == null || vm.projectInput() != input || expected != null && result != expected -> {
                        // A missing or unreadable snapshot is not a confirmed ambiguity.
                        measurement?.let { vm.projectTrial.clear(it) }
                        notice(R.string.plan_reference_missing)
                    }
                    tag != null && result.candidates.any { it.frame.version == tag } -> {
                        // Only fill a visible, specific draft. The user must press Send again.
                        val draft = result.request.qualify(tag)
                        vm.setInputText(draft, caretOverride = draft.length)
                    }
                    expected != null -> notice(R.string.reply_expired)
                    result.selected() == null -> {
                        choices = result
                        vm.localTrial(input.text, submittedAt, measurement)
                    }
                    else -> sendNow(input.text, null, submittedAt, result, measurement)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                choices = null
                notice(R.string.reply_failed)
            } finally { busy = false }
        }.also { job -> job.invokeOnCompletion { vm.projectTrial.abandonIfArmed(measurement) } }
    }
    choices?.let { decision ->
        AlertDialog(
            onDismissRequest = { if (resumed() && !busy && choices === decision && vm.projectInput() == decision.input) choices = null },
            title = { Text(stringResource(R.string.plan_reference_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.plan_reference_explain))
                    for (candidate in decision.candidates) {
                        val tag = candidate.frame.version ?: continue
                        TextButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                            resolve(decision.input, 0L, decision, tag)
                        }) { Text(stringResource(R.string.plan_reference_choice, tag, candidate.frame.target.orEmpty())) }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = { if (resumed() && !busy && choices === decision && vm.projectInput() == decision.input) choices = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
    options?.let { snapshot ->
        fun cancel() { if (resumed() && !busy && options === snapshot && vm.projectInput() == snapshot.input) options = null }
        AlertDialog(onDismissRequest = ::cancel,
            title = { Text(stringResource(R.string.option_topic_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.plan_reference_explain))
                    for (topic in snapshot.topics) {
                        TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                            if (!busy && options === snapshot && resumed() && vm.projectInput() == snapshot.input) {
                                cancel()
                                if (vm.optionChoices(snapshot.input.text) != snapshot) notice(R.string.reply_expired)
                                else {
                                    val qualified = "$topic：${snapshot.input.text.trim()}"
                                    vm.setInputText(qualified, caretOverride = qualified.length)
                                }
                            }
                        }) { Text(topic) }
                    }
                }
            }, confirmButton = { TextButton(onClick = ::cancel) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    return submit@{ raw, menu ->
        val submittedAt = android.os.SystemClock.elapsedRealtime()
        if (!resumed() || busy || dialog != null || choices != null || options != null) return@submit
        val option = if (menu == null) vm.optionChoices(raw) else null
        if (option != null) {
            options = option
            vm.localTrial(raw, submittedAt, vm.projectTrial.armed())
        } else if (menu == null && TaskPlan.parse(raw)?.unsupported == true) {
            notice(R.string.sysmsg_revision_conflict)
            vm.localTrial(raw, submittedAt, vm.projectTrial.armed())
        } else if (menu == null && TaskPlan.parse(raw) != null) {
            val input = vm.projectInput()
            if (raw != input.text) {
                vm.projectTrial.abandonIfArmed(vm.projectTrial.armed())
                notice(R.string.reply_expired)
            } else resolve(input, submittedAt)
        } else if (menu == null && !ProjectActions.intercept(raw, vm.attachments.value.isNotEmpty())) {
            sendNow(raw, null, submittedAt, null, vm.projectTrial.armed())
        } else {
            val input = vm.projectInput()
            // Opening management to inspect/discard/export is not a task. If a task opens
            // a confirmation instead of sending, its ticket ends with the preparation job.
            val measurement = if (menu == null && !ProjectLessons.manage(raw) && !ProjectActions.isPrefs(raw))
                vm.projectTrial.armed() else null
            if (input.text != raw) {
                vm.projectTrial.abandonIfArmed(measurement)
                notice(R.string.reply_expired)
            } else runAction(input, null, measurement) { actions.prepare(input, menu == "prefs", lessonsMenu = menu == "learn") }
        }
    }
}

@Composable
private fun PreferenceDialog(
    state: ProjectDialog.Preferences, enabled: Boolean, dismiss: () -> Unit,
    once: () -> Unit, suggest: (ReplyKey) -> Unit, apply: (ReplyKey?) -> Unit,
) {
    val proposal = state.proposal
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.reply_title, state.project)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (proposal == null) {
                    Text(stringResource(if (state.profile.values.isEmpty()) R.string.reply_empty else R.string.reply_explain))
                    if (ProjectActions.isPrefs(state.input.text) && !state.input.hasAttachments) {
                        if (ReplyKey.RESEARCH !in state.profile.values) {
                            TextButton(onClick = { suggest(ReplyKey.RESEARCH) }, enabled = enabled) { Text(stringResource(R.string.analysis_suggest)) }
                        }
                        val openSlots = ProjectStyle.slots.filterNot { it in state.profile.values }
                        if (openSlots.isNotEmpty()) Text(stringResource(R.string.style_check))
                        for (slot in openSlots) {
                            val label = when (slot) {
                                ReplyKey.FORMAT -> R.string.style_format
                                ReplyKey.LENGTH -> R.string.style_length
                                ReplyKey.LANGUAGE -> R.string.style_language
                                else -> continue
                            }
                            TextButton(onClick = { suggest(slot) }, enabled = enabled) { Text(stringResource(label)) }
                        }
                    }
                    state.profile.values.forEach { (key, value) ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(value.displayLabel())
                                state.profile.provenance[key]?.let { event ->
                                    val time = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(event.createdAt))
                                    val imported = event.provenance == com.openminis.app.conversation.PreferenceProvenance.LEGACY_IMPORT
                                    Text(stringResource(if (imported) R.string.reply_imported_source else R.string.reply_confirmed_source, time))
                                    if (!imported) Text(stringResource(R.string.reply_composer_source))
                                }
                            }
                            TextButton(onClick = { apply(key) }, enabled = enabled) { Text(stringResource(R.string.reply_remove)) }
                        }
                    }
                } else {
                    Text(stringResource(R.string.reply_ask, proposal.choice.displayLabel()))
                    state.profile.values[proposal.choice.key]?.let { old ->
                        Text(stringResource(R.string.reply_replace, old.displayLabel()))
                    }
                    state.suggestion?.let {
                        val reason = if (it.fromCorrections) R.string.analysis_source_count else R.string.analysis_suggestion_count
                        Text(stringResource(reason, it.approvals, it.tasks))
                    }
                    state.style?.let { preview ->
                        val labels = mutableListOf<String>()
                        for (scene in preview.scenes) labels += scene.sceneLabel()
                        Text(stringResource(R.string.style_source, preview.approvals, preview.chats, labels.joinToString(" · ")))
                    }
                    val preview = proposal.onceText.takeIf { state.suggestion == null && state.style == null }
                    if (preview != null) Text(stringResource(R.string.reply_analysis_preview, preview))
                    else Text(stringResource(if (proposal.localOnly) R.string.reply_local else R.string.reply_send))
                    if (!proposal.localOnly || preview != null) {
                        TextButton(onClick = once, enabled = enabled) { Text(stringResource(R.string.reply_once)) }
                    }
                }
            }
        },
        confirmButton = {
            if (proposal == null) TextButton(onClick = dismiss, enabled = enabled) { Text(stringResource(R.string.reply_close)) }
            else TextButton(onClick = { apply(null) }, enabled = enabled) {
                Text(stringResource(if (proposal.localOnly) R.string.reply_save else R.string.reply_save_send))
            }
        },
        dismissButton = {
            if (proposal != null) TextButton(onClick = dismiss, enabled = enabled) { Text(stringResource(R.string.reply_cancel)) }
        },
    )
}

@Composable
private fun ResumeDialog(
    state: ProjectDialog.Resume, enabled: Boolean, dismiss: () -> Unit,
    open: () -> Unit, here: () -> Unit,
) {
    val target = state.target
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.reply_resume_title, state.project)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (target == null) {
                    Text(stringResource(R.string.reply_resume_none))
                } else {
                    Text(target.title ?: stringResource(R.string.reply_resume_untitled))
                    val time = java.text.DateFormat.getDateTimeInstance(
                        java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT,
                    ).format(java.util.Date(target.updatedAt))
                    Text(stringResource(if (target.paused) R.string.reply_resume_paused else R.string.reply_resume_recent, time))
                    Text(stringResource(R.string.reply_resume_info))
                    TextButton(onClick = here, enabled = enabled) { Text(stringResource(R.string.reply_resume_current)) }
                }
            }
        },
        confirmButton = {
            if (target == null) TextButton(onClick = here, enabled = enabled) { Text(stringResource(R.string.reply_resume_current)) }
            else TextButton(onClick = open, enabled = enabled) { Text(stringResource(R.string.reply_resume_open)) }
        },
        dismissButton = {
            TextButton(onClick = dismiss, enabled = enabled) { Text(stringResource(R.string.reply_cancel)) }
        },
    )
}

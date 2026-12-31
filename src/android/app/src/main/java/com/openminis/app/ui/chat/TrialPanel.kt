package com.openminis.app.ui.chat

import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import com.openminis.app.R
import com.openminis.app.conversation.ProjectDialog
import com.openminis.app.conversation.ProjectTrial
import com.openminis.app.conversation.ProjectTrial.Outcome
import com.openminis.app.conversation.ProjectTrial.Stage
import com.openminis.app.conversation.RankingPolicy
import kotlinx.coroutines.launch

/** Deliberately not saveable. No task, marker or label is written to chat or settings. */
@Composable
internal fun TrialPanel(vm: ChatViewModel, dialog: ProjectDialog.Lessons, enabled: Boolean, dismiss: () -> Unit) {
    val trial = vm.projectTrial
    val state by trial.state.collectAsState()
    val v = state
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var expanded by remember(dialog) { mutableStateOf(false) }
    var pair by remember(dialog) { mutableStateOf("") }
    var marker by remember(dialog) { mutableStateOf("") }
    var ambiguous by remember(dialog) { mutableStateOf(false) }
    var decisions by remember(dialog) { mutableStateOf(false) }
    var waiting by remember(dialog) { mutableStateOf(false) }
    val input = dialog.input
    val policy = dialog.book.ranking
    val canAct = enabled && !waiting
    fun checkAndRun(action: () -> Boolean) {
        if (!canAct) return
        waiting = true
        scope.launch {
            try {
                val allowed = vm.trialAllowed(dialog)
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
                if (allowed && action()) dismiss()
                else Toast.makeText(context, R.string.reply_expired, Toast.LENGTH_SHORT).show()
            } finally { waiting = false }
        }
    }
    if (v == null) {
        TextButton(onClick = { expanded = !expanded }, enabled = canAct) { Text(stringResource(R.string.trial_title)) }
        if (!expanded) return
        if (policy == RankingPolicy.SHADOW) {
            Text(stringResource(R.string.trial_shadow))
            return
        }
        Text(stringResource(R.string.trial_explain))
        OutlinedTextField(value = pair, onValueChange = { value ->
            if (value.length <= 6 && value.all { it in '0'..'9' }) pair = value
        }, singleLine = true, label = { Text(stringResource(R.string.trial_pair)) }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = marker, onValueChange = { if (it.length <= 24) marker = it },
            singleLine = true, label = { Text(stringResource(R.string.trial_marker)) }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = ambiguous, onCheckedChange = { ambiguous = it }, enabled = canAct)
            Text(stringResource(R.string.trial_ambiguous))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = decisions, onCheckedChange = { decisions = it }, enabled = canAct)
            Text(stringResource(R.string.trial_decisions))
        }
        Text(stringResource(if (decisions) R.string.trial_decisions_help else R.string.trial_sent_only))
        val number = pair.toIntOrNull() ?: 0
        val valid = number > 0 && !pair.startsWith('0') && (marker.isEmpty() || ProjectTrial.TARGET.matches(marker))
        TextButton(enabled = canAct && valid, onClick = {
            val target = marker
            val expected = ambiguous
            val includeLocal = decisions
            checkAndRun { trial.arm(input.scope, number, policy, expected, target, includeLocal, dialog.book.version) }
        }) { Text(stringResource(R.string.trial_arm)) }
        return
    }
    if (input.scope != v.scope) {
        // A promoted draft must not leave an inaccessible result blocking the next measurement.
        TextButton(onClick = { trial.clear(v.ticket) }, enabled = canAct) { Text(stringResource(R.string.trial_discard)) }
        return
    }
    Text(stringResource(R.string.trial_current, v.pair))
    TextButton(onClick = { trial.clear(v.ticket) }, enabled = canAct) { Text(stringResource(R.string.trial_discard)) }
    if (policy != v.policy || v.bookVersion != dialog.book.version) {
        Text(stringResource(R.string.reply_expired))
        return
    }
    if (v.decisions) Text(stringResource(R.string.trial_decisions))
    when (v.stage) {
        Stage.ARMED -> Text(stringResource(R.string.trial_armed))
        Stage.RUNNING -> Text(stringResource(R.string.trial_running))
        Stage.READY -> {
            Text(stringResource(R.string.trial_export))
            if (v.local) Text(stringResource(R.string.trial_local))
            else if (v.hasTarget) Text(stringResource(if (v.hit) R.string.trial_hit else R.string.trial_miss))
            v.firstMs?.let { Text(stringResource(R.string.trial_latency, it)) }
            fun copy(outcome: Outcome) = checkAndRun {
                val csv = trial.csv(v.ticket, input.scope, outcome, dialog.book.version) ?: return@checkAndRun false
                clipboard.setText(AnnotatedString(csv))
                trial.clear(v.ticket)
                Toast.makeText(context, R.string.trial_copied, Toast.LENGTH_SHORT).show()
                true
            }
            for ((outcome, label) in listOf(Outcome.ANSWER to R.string.trial_answer,
                Outcome.CORRECTION to R.string.trial_correction, Outcome.QUESTION to R.string.trial_question,
                Outcome.UNANSWERED to R.string.trial_unanswered)) {
                if (v.asked && outcome != Outcome.QUESTION) continue
                if (v.firstMs == null && (outcome == Outcome.ANSWER || outcome == Outcome.CORRECTION)) continue
                TextButton(onClick = { copy(outcome) }, enabled = canAct) { Text(stringResource(label)) }
            }
        }
    }
}

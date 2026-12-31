package com.openminis.app.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.conversation.Lesson
import com.openminis.app.conversation.ProjectAnalysis
import com.openminis.app.conversation.StyleScene
import com.openminis.app.conversation.ProjectStyle
import com.openminis.app.conversation.LessonKind
import com.openminis.app.conversation.ProjectDialog
import com.openminis.app.conversation.ProjectLessons
import com.openminis.app.conversation.RankingPolicy
import com.openminis.app.conversation.ProjectLessons.Change

@Composable
private fun describeLesson(item: Lesson): String = when (item.kind) {
    LessonKind.ALIAS -> stringResource(R.string.learn_alias, item.topic, item.value)
    LessonKind.OK -> stringResource(R.string.learn_ok, item.topic, item.value)
    LessonKind.FAIL -> stringResource(R.string.learn_fail, item.topic, item.value)
    LessonKind.STYLE -> stringResource(R.string.style_lesson,
        StyleScene.entries.single { it.topic == item.topic }.sceneLabel(), checkNotNull(ProjectStyle.choice(item)).displayLabel())
    LessonKind.ORDER -> stringResource(R.string.learn_order, localizedSteps(checkNotNull(ProjectAnalysis.fragment(item.value))))
}

private fun RankingPolicy.label() = when (this) {
    RankingPolicy.BASELINE -> R.string.learn_rank_baseline
    RankingPolicy.SHADOW -> R.string.learn_rank_shadow
    RankingPolicy.FEEDBACK -> R.string.learn_rank_feedback
}

@Composable
internal fun LessonsDialog(
    vm: ChatViewModel,
    state: ProjectDialog.Lessons, enabled: Boolean, dismiss: () -> Unit,
    once: () -> Unit, apply: (Change, String?) -> Unit,
) {
    val book = state.book
    val proposal = state.proposal
    val requiresRecord = state.correction != null || proposal != null &&
        com.openminis.app.conversation.ProjectRecordBindings.requiresRecord(book, proposal.lesson)
    var pending by remember(state) { mutableStateOf<Change?>(null) }
    var recordId by remember(state) { mutableStateOf<String?>(null) }
    val selected = state.records.singleOrNull { it.record.id == recordId }
    val choice = pending
    fun back() { if (enabled) { if (choice != null) pending = null else dismiss() } }
    AlertDialog(
        onDismissRequest = ::back,
        title = { Text(stringResource(R.string.learn_title, state.project)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.learn_privacy))
                when {
                    proposal != null -> {
                        Text(describeLesson(proposal.lesson))
                        if (proposal.lesson.kind == LessonKind.ALIAS) {
                            book.active().firstOrNull(proposal.lesson::sameKey)?.let { Text(stringResource(R.string.learn_previous, it.value)) }
                            val prior = state.correction
                            if (requiresRecord) {
                                if (prior != null) Text(stringResource(R.string.learn_correction_source, prior.text))
                                else Text(state.input.text)
                                Text(stringResource(if (proposal.sendCorrection) R.string.learn_pick_record_send
                                    else R.string.learn_pick_record, state.records.size))
                            } else {
                                Text(stringResource(R.string.link_choice))
                                Text(stringResource(R.string.link_source, state.input.text))
                                TextButton(onClick = { recordId = null }, enabled = enabled) {
                                    Text((if (recordId == null) "✓ " else "") + stringResource(R.string.link_label_only))
                                }
                            }
                            state.records.forEachIndexed { number, view ->
                                TextButton(onClick = { recordId = view.record.id }, enabled = enabled) {
                                    Text("${number + 1}. ${if (view.record.id == recordId) "✓ " else ""}${view.summary}\nrecordId=${view.record.id}")
                                }
                            }
                            if (state.records.isEmpty()) Text(stringResource(R.string.link_empty))
                            selected?.let { view ->
                                Text(stringResource(R.string.link_preview, state.book.projectId, view.record.id, view.record.scope, view.record.fingerprint, view.statusLabel))
                                Text(stringResource(R.string.link_original, view.original))
                                Text(stringResource(R.string.link_identity))
                            }
                        }
                        if (ProjectLessons.isFull(book)) Text(stringResource(R.string.learn_full))
                        Text(stringResource(when {
                            proposal.lesson.kind == LessonKind.STYLE -> R.string.style_send
                            proposal.lesson.kind == LessonKind.ORDER -> R.string.learn_order_send
                            proposal.sendCorrection -> R.string.reply_send
                            else -> R.string.learn_local
                        }))
                        if (proposal.sendCorrection) TextButton(onClick = once, enabled = enabled) { Text(stringResource(R.string.reply_once)) }
                    }
                    choice == Change.Clear -> Text(stringResource(R.string.learn_clear_ask))
                    choice == Change.Undo -> Text(stringResource(R.string.learn_undo_ask, describeLesson(book.history.last())))
                    choice is Change.Forget -> Text(stringResource(R.string.learn_forget_ask, describeLesson(choice.item)))
                    choice is Change.Rank -> Text(stringResource(R.string.learn_rank_confirm, stringResource(choice.policy.label())))
                    choice is Change.Stats -> {
                        Text(stringResource(if (choice.enabled) R.string.learn_enable else R.string.learn_disable))
                        Text(stringResource(R.string.learn_stats_explain))
                    }
                    else -> {
                        TrialPanel(vm, state, enabled, dismiss)
                        Text(stringResource(R.string.learn_examples))
                        Text(stringResource(R.string.learn_order_example))
                        Text(stringResource(R.string.style_example))
                        Text(stringResource(R.string.learn_recovery_example))
                        if (book.history.isNotEmpty()) TextButton(onClick = { pending = Change.Undo }, enabled = enabled) { Text(stringResource(R.string.learn_undo)) }
                        for (item in book.active()) {
                            if (item.kind == LessonKind.ALIAS) {
                                Text(describeLesson(item))
                                val approval = book.approvals.getOrNull(book.history.indexOfLast { it == item })
                                approval?.binding?.let { binding ->
                                    Text(stringResource(R.string.link_active, binding.projectId, binding.recordId, binding.scope, binding.fingerprint, binding.correction))
                                    Text(stringResource(R.string.link_proof, approval.confirmationId, approval.source?.toString() ?: stringResource(R.string.link_no_source)))
                                }
                            } else if (item.kind.correction) {
                                Text(describeLesson(item))
                                val rows = book.history.indices.filter { book.history[it] == item }
                                val linked = rows.count { book.approvals[it]?.source != null }
                                Text(stringResource(R.string.learn_order_count, rows.size, linked))
                            } else {
                                val score = book.count(item)
                                Text(stringResource(R.string.learn_counts, "${item.topic} · ${item.value}", score.ok, score.fail))
                            }
                            TextButton(onClick = { pending = Change.Forget(item) }, enabled = enabled) { Text(stringResource(R.string.learn_forget)) }
                        }
                        if (book.revokedBindings.isNotEmpty()) {
                            Text(stringResource(R.string.link_audit))
                            for (row in book.revokedBindings.asReversed()) {
                                val approval = row.approval
                                val binding = checkNotNull(approval.binding)
                                Text(stringResource(R.string.link_revoked, row.lesson.topic, row.lesson.value))
                                Text(stringResource(R.string.link_active, binding.projectId, binding.recordId, binding.scope, binding.fingerprint, binding.correction))

                                Text(stringResource(R.string.link_proof, approval.confirmationId, approval.source?.toString() ?: stringResource(R.string.link_no_source)))
                                Text(stringResource(R.string.link_trace, approval.trace?.toString() ?: stringResource(R.string.link_no_trace)))
                            }
                        }
                        Text(stringResource(R.string.learn_stats_explain))
                        if (book.consent != null) for (tool in ProjectLessons.services) {
                            val score = book.count(tool)
                            Text(stringResource(R.string.learn_counts, tool, score.ok, score.fail))
                        }
                        TextButton(onClick = { pending = Change.Stats(book.consent == null) }, enabled = enabled) {
                            Text(stringResource(if (book.consent == null) R.string.learn_enable else R.string.learn_disable))
                        }
                        Text(stringResource(R.string.learn_rank_title, stringResource(book.ranking.label())))
                        RankingPolicy.entries.filterNot { it == book.ranking }.forEach { policy ->
                            TextButton(onClick = { pending = Change.Rank(policy) }, enabled = enabled) {
                                Text(stringResource(policy.label()))
                            }
                        }
                        if (book.history.isNotEmpty() || book.consent != null || book.ranking != RankingPolicy.BASELINE) {
                            TextButton(onClick = { pending = Change.Clear }, enabled = enabled) { Text(stringResource(R.string.learn_clear)) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                proposal != null -> TextButton(onClick = { apply(Change.Add(proposal.lesson), recordId) }, enabled = enabled && !ProjectLessons.isFull(book) &&
                    (!requiresRecord || selected != null)) {
                    if (requiresRecord) Text(stringResource(if (proposal.sendCorrection) R.string.reply_save_send
                        else R.string.learn_bind_only))
                    else if (selected != null) Text(stringResource(if (proposal.sendCorrection) R.string.link_and_send else R.string.learn_bind_only))
                    else Text(stringResource(if (proposal.sendCorrection) R.string.reply_save_send else R.string.reply_save))
                }
                choice != null -> TextButton(onClick = { apply(choice, null) }, enabled = enabled) { Text(stringResource(R.string.learn_confirm)) }
                else -> TextButton(onClick = dismiss, enabled = enabled) { Text(stringResource(R.string.reply_close)) }
            }
        },
        dismissButton = {
            if (proposal != null || choice != null) TextButton(onClick = ::back, enabled = enabled) { Text(stringResource(R.string.reply_cancel)) }
        },
    )
}

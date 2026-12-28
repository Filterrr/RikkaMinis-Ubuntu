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
import com.openminis.app.conversation.LessonKind
import com.openminis.app.conversation.ProjectDialog
import com.openminis.app.conversation.ProjectLessons
import com.openminis.app.conversation.RankingPolicy
import com.openminis.app.conversation.ProjectLessons.Change

@Composable
private fun describeLesson(item: Lesson): String = stringResource(when (item.kind) {
    LessonKind.ALIAS -> R.string.learn_alias
    LessonKind.OK -> R.string.learn_ok
    LessonKind.FAIL -> R.string.learn_fail
}, item.topic, item.value)

private fun RankingPolicy.label() = when (this) {
    RankingPolicy.BASELINE -> R.string.learn_rank_baseline
    RankingPolicy.SHADOW -> R.string.learn_rank_shadow
    RankingPolicy.FEEDBACK -> R.string.learn_rank_feedback
}

@Composable
internal fun LessonsDialog(
    vm: ChatViewModel,
    state: ProjectDialog.Lessons, enabled: Boolean, dismiss: () -> Unit,
    once: () -> Unit, apply: (Change) -> Unit,
) {
    val book = state.book
    val proposal = state.proposal
    var pending by remember(state) { mutableStateOf<Change?>(null) }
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
                        }
                        if (ProjectLessons.isFull(book)) Text(stringResource(R.string.learn_full))
                        Text(stringResource(if (proposal.sendCorrection) R.string.reply_send else R.string.learn_local))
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
                        if (book.history.isNotEmpty()) TextButton(onClick = { pending = Change.Undo }, enabled = enabled) { Text(stringResource(R.string.learn_undo)) }
                        for (item in book.active()) {
                            if (item.kind == LessonKind.ALIAS) Text(describeLesson(item)) else {
                                val score = book.count(item)
                                Text(stringResource(R.string.learn_counts, "${item.topic} · ${item.value}", score.ok, score.fail))
                            }
                            TextButton(onClick = { pending = Change.Forget(item) }, enabled = enabled) { Text(stringResource(R.string.learn_forget)) }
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
                proposal != null -> TextButton(onClick = { apply(Change.Add(proposal.lesson)) }, enabled = enabled && !ProjectLessons.isFull(book)) {
                    Text(stringResource(if (proposal.sendCorrection) R.string.reply_save_send else R.string.reply_save))
                }
                choice != null -> TextButton(onClick = { apply(choice) }, enabled = enabled) { Text(stringResource(R.string.learn_confirm)) }
                else -> TextButton(onClick = dismiss, enabled = enabled) { Text(stringResource(R.string.reply_close)) }
            }
        },
        dismissButton = {
            if (proposal != null || choice != null) TextButton(onClick = ::back, enabled = enabled) { Text(stringResource(R.string.reply_cancel)) }
        },
    )
}

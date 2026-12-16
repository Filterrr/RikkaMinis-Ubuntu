package com.openminis.app.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.db.PendingQuestionEntity

/** In-transcript assistant question. The step index is captured when submitting to reject stale taps. */
@Composable
fun AssistantQuestionCard(
    question: PendingQuestionEntity,
    onAnswer: (id: String, expectedStep: Int, selectedIndex: Int?, text: String?, skip: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val steps = remember(question.stepsJson) { question.steps() }
    val answers = remember(question.answersJson) { question.answers() }
    val stepIndex = question.currentStep
    val active = steps.getOrNull(stepIndex)
    var selectedIndex by rememberSaveable(question.id, stepIndex) { mutableIntStateOf(-1) }
    var text by rememberSaveable(question.id, stepIndex) { mutableStateOf("") }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 2.dp,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(question.title.ifBlank { stringResource(R.string.assistant_question_title) }, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.assistant_question_step_count, (stepIndex + 1).coerceAtMost(steps.size), steps.size), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            answers.forEachIndexed { index, answer ->
                val label = steps.getOrNull(index)?.question.orEmpty()
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (label.isNotBlank()) Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(answer, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (active != null) {
                Text(active.question, style = MaterialTheme.typography.bodyLarge)
                Column(Modifier.selectableGroup()) {
                active.options.forEachIndexed { index, option ->
                    val chosen = selectedIndex == index
                    Row(
                        Modifier.fillMaxWidth().selectable(
                            selected = chosen,
                            role = Role.RadioButton,
                            onClick = {
                                selectedIndex = index
                                text = ""
                            },
                        ).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (chosen) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 10.dp),
                        )
                        Text(option, modifier = Modifier.padding(vertical = 9.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                }
                if (active.allowFreeText) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = {
                            text = it
                            selectedIndex = -1
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.assistant_question_free_text)) },
                        minLines = 2,
                        maxLines = 6,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onAnswer(question.id, stepIndex, null, null, true) }) {
                        Text(stringResource(R.string.assistant_question_skip))
                    }
                    TextButton(
                        enabled = selectedIndex >= 0 || (active.allowFreeText && text.isNotBlank()),
                        onClick = { onAnswer(question.id, stepIndex, selectedIndex.takeIf { it >= 0 }, text.trim().takeIf { it.isNotEmpty() }, false) },
                    ) { Text(stringResource(R.string.assistant_question_continue)) }
                }
            } else {
                TextButton(onClick = { onAnswer(question.id, stepIndex, null, null, true) }, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.assistant_question_skip))
                }
            }
        }
    }
}

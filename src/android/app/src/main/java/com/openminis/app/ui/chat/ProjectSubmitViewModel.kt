package com.openminis.app.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.openminis.app.conversation.*

/** Production adapter: no shadow state, no alternate submit implementation. */
@Composable
internal fun rememberProjectSubmit(
    vm: ChatViewModel,
    send: (String, LessonTrace?, Long, TaskPlan.Decision?, ProjectTrial.Ticket?) -> Unit,
    open: (String) -> Unit,
): (String, String?) -> Unit {
    val port = remember(vm) {
        object : ProjectSubmitPort {
            override val projectChoiceRevision = vm.projectChoiceRevision
            override val projectComposerRevision = vm.projectComposerRevision
            override val inputText = vm.inputText
            override val memoryEnabled = vm.memoryEnabled
            override val attachments = vm.attachments
            override val sessionLoaded = vm.sessionLoaded
            override val projectTrial = vm.projectTrial
            override fun projectInput() = vm.projectInput()
            override fun newProjectActions() = vm.newProjectActions()
            override suspend fun resolvePlan(input: ProjectInput) = vm.resolvePlan(input)
            override fun optionChoices(text: String) = vm.optionChoices(text)?.let {
                ProjectOptionChoices(it.input, it.owner, it.topics)
            }
            override fun setInputText(value: String, caretOverride: Int?) = vm.setInputText(value, caretOverride)
            override fun localTrial(raw: String, at: Long, ticket: ProjectTrial.Ticket?) = vm.localTrial(raw, at, ticket)
        }
    }
    return rememberProjectSubmit(port, send, open) { pending, enabled, dismiss ->
        TrialPanel(vm, pending, enabled, dismiss)
    }
}

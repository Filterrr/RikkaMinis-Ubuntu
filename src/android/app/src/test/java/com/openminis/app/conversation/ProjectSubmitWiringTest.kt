package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import org.junit.Assert.*
import org.junit.Test

/** Static drift guards only; runtime Compose coverage lives in the standalone host. */
class ProjectSubmitWiringTest {
    @Test fun productionAdapterUsesOwnerFlowsAndLiveActionsWithoutShadowCopies() {
        val adapter = ProductionSources.read("ui/chat/ProjectSubmitViewModel.kt")
        for (field in listOf("projectChoiceRevision", "projectComposerRevision", "inputText",
            "memoryEnabled", "attachments", "sessionLoaded", "projectTrial"))
            assertTrue(field, "override val $field = vm.$field" in adapter)
        for (call in listOf("vm.projectInput()", "vm.newProjectActions()", "vm.resolvePlan(input)",
            "vm.optionChoices(text)", "vm.setInputText(value, caretOverride)", "TrialPanel(vm, pending, enabled, dismiss)"))
            assertTrue(call, call in adapter)
        assertFalse("adapter must not own shadow StateFlows", "MutableStateFlow" in adapter)
    }

    @Test fun textMemoryAndEveryAttachmentMutationPermanentlyInvalidateOldApproval() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val edit = vm.substringAfter("fun setInputText(value:").substringBefore("private fun syncComposerDraft")
        assertTrue("text edit bumps revision", "reviseProjectComposer()" in edit)
        val replace = vm.substringAfter("internal fun replaceProjectAttachments(value:").substringBefore("private var sessionComposerDraftEnabled")
        assertTrue("same-list updates do not add fake revisions", "if (_attachments.value == value) return" in replace)
        assertTrue(replace.indexOf("reviseProjectComposer()") in 0 until replace.indexOf("_attachments.value = value"))
        val writes = Regex("_attachments\\.value\\s*=(?!=)").findAll(vm).count()
        assertEquals("all attachment writes must use the versioned helper", 1, writes)
        val extensions = ProductionSources.read("ui/chat/ChatViewModelUiStateExt.kt")
        for (method in listOf("addAttachment", "removeAttachment", "clearAttachments")) {
            val body = extensions.substringAfter("internal fun ChatViewModel.$method(").substringBefore("\n}")
            assertTrue(method, "replaceProjectAttachments(" in body)
            assertFalse(method, Regex("_attachments\\.value\\s*=(?!=)").containsMatchIn(body))
        }
        val memory = vm.substringAfter("private fun toggleMemoryEnabled()").substringBefore("internal fun setPlanMode")
        assertTrue(memory.indexOf("reviseProjectComposer()") in 0 until memory.indexOf("_memoryEnabled.value = newValue"))
        val host = ProductionSources.read("ui/chat/ProjectActionDialogs.kt")
        assertTrue("host observes non-text ABA changes", "vm.projectComposerRevision.collectAsState()" in host)
    }

    @Test fun bothAsyncEntryPointsEstablishCancellationCleanupBeforeDispatch() {
        val source = ProductionSources.read("ui/chat/ProjectActionDialogs.kt")
        assertEquals(2, source.split("scope.launch(context = Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED)").size - 1)
        assertEquals(2, source.split("currentCoroutineContext().ensureActive()\n                vm.sessionLoaded.first").size - 1)
        assertTrue("resuming cannot replay a gesture", "event == Lifecycle.Event.ON_PAUSE" in source)
    }
}

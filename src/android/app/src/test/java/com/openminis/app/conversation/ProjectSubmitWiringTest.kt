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

    @Test fun realComposerPublishesEveryEditBeforeCoalescingAndCannotReplayCapturedText() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val ime = vm.substringAfter("internal fun setInputTextFromIme(").substringBefore("internal fun flushComposerInputEffects")
        assertTrue(ime.indexOf("reviseProjectComposer()") in 0 until ime.indexOf("_inputText.value = value"))
        assertTrue(ime.indexOf("_inputText.value = value") in 0 until ime.indexOf("composerInputEffects.submit("))
        val external = vm.substringAfter("fun setInputText(value:").substringBefore("internal fun setInputTextFromIme")
        assertTrue(external.indexOf("composerInputEffects.cancel()") in 0 until external.indexOf("_inputText.value = value"))
        val screen = ProductionSources.read("ui/chat/ChatScreen.kt")
        assertFalse("no local delayed text buffer", "imeBurstBuffer" in screen)
        assertTrue("editor uses real owner method", "viewModel.setInputTextFromIme(" in screen)
        assertTrue("send reads live owner", "submit(viewModel.inputText.value, null)" in screen)
        assertTrue("screen pause/disposal flushes effects", "viewModel.flushComposerInputEffects()" in screen)
        assertTrue("test selector is the real editor", ".testTag(\"chat-composer\")" in screen)
    }

    @Test fun releasedOwnerDropsProcessListenerAndPendingComposerEffects() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val register = "safeModeListenerUnsubscribe = com.openminis.app.crash.CrashFrequencyDetector"
        assertTrue("owner keeps unsubscribe handle", register in vm)
        assertTrue("handle initializes before constructor init", vm.indexOf("private var safeModeListenerUnsubscribe:") in 0 until vm.indexOf("\n    init {"))
        val clear = vm.substringAfter("override fun onCleared() {").substringBefore("fun cleanupIfEmptyOnExit()")
        assertTrue("unsubscribe before owner cleanup", clear.indexOf("safeModeListenerUnsubscribe?.invoke()") in 0 until clear.indexOf("super.onCleared()"))
        assertTrue("no retained unsubscribe closure", "safeModeListenerUnsubscribe = null" in clear)
        assertTrue("old input work invalidated", "composerInputEffects.cancel()" in clear)
    }

    @Test fun bothAsyncEntryPointsEstablishCancellationCleanupBeforeDispatch() {
        val source = ProductionSources.read("ui/chat/ProjectActionDialogs.kt")
        assertEquals(2, source.split("scope.launch(context = Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED)").size - 1)
        assertEquals(2, source.split("currentCoroutineContext().ensureActive()\n                vm.sessionLoaded.first").size - 1)
        assertTrue("resuming cannot replay a gesture", "event == Lifecycle.Event.ON_PAUSE" in source)
    }
}

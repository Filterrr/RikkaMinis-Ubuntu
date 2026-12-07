package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.*
import org.junit.Test

class SubagentUsabilityWiringTest {
    private fun src(path: String) = SubagentSourceText.stripComments(ProductionSources.read(path))

    @Test fun `all imports and copies open a draft without directly changing the roster`() {
        val editor = src("ui/settings/SubAgentManagementScreen.kt")
        val documents = src("ui/settings/SubagentRoleDocumentsViewModel.kt")
        assertTrue(documents.contains("SubagentRoleTransfer.decode("))
        assertTrue(editor.contains("SubagentRoleTransfer.duplicate("))
        assertTrue(editor.contains("openDraft(result.result.definition, true)"))
        assertTrue(editor.contains("SubAgentTemplates.draft(kind)"))
        assertTrue(editor.contains("currentDefinitions.size >= SubAgentLimits.MAX_COUNT"))
        assertEquals("Only the explicit save may upsert", 1, Regex("onUpsert\\(def\\)").findAll(editor).count())
        assertTrue(editor.contains("SubAgentRoster.nameConflict(def.name, currentDefinitions, def.id)"))
    }

    @Test fun `documents use system pickers bounded decoding and background IO`() {
        val editor = src("ui/settings/SubAgentManagementScreen.kt")
        assertTrue(editor.contains("ActivityResultContracts.OpenDocument()"))
        assertTrue(editor.contains("ActivityResultContracts.CreateDocument(\"application/json\")"))
        val documents = src("ui/settings/SubagentRoleDocumentsViewModel.kt")
        val operation = src("ui/subagent/SubagentDocumentOperation.kt")
        assertTrue(documents.contains("SubagentRoleTransfer.MAX_BYTES + 1 - output.size()"))
        assertTrue(documents.contains("Charsets.UTF_8.newDecoder()"))
        assertTrue(documents.contains("withContext(Dispatchers.IO)"))
        assertTrue(operation.contains("catch (cancelled: CancellationException)"))
        assertTrue(operation.contains("throw cancelled"))
        assertTrue(editor.contains("!busy && !importPicking && exportJson.isEmpty()"))
    }

    @Test fun `role deletion is confirmed and cannot remove built in identity`() {
        val editor = src("ui/settings/SubAgentManagementScreen.kt")
        assertTrue(editor.contains("if (deletingId != null)"))
        assertTrue(editor.contains("R.string.sub_agent_role_delete_message"))
        assertTrue(editor.contains("it.id == deletingId && !it.isBuiltIn && it.id != SubAgentDefinition.BUILT_IN_ID"))
    }

    @Test fun `task export is mounted independently of the overflow menu`() {
        val detail = src("ui/subagent/SubagentDetailScreen.kt")
        val export = src("ui/subagent/SubagentRunExportActions.kt")
        assertTrue(detail.indexOf("rememberSubagentExportActions(") < detail.indexOf("DropdownMenu("))
        assertTrue(detail.contains("exportActions.copy()"))
        assertTrue(detail.contains("exportActions.save()"))
        assertTrue(export.contains("ActivityResultContracts.CreateDocument(\"text/markdown\")"))
        assertTrue(src("ui/subagent/SubagentRunExportViewModel.kt").contains("withContext(Dispatchers.IO)"))
        assertTrue(export.contains("pendingText = SubagentRunExport.markdown(run, labels, statusLabel)"))
    }

    @Test fun `document work belongs to retained viewmodels and completion is acknowledged after UI delivery`() {
        val editor = src("ui/settings/SubAgentManagementScreen.kt")
        val export = src("ui/subagent/SubagentRunExportActions.kt")
        val roles = src("ui/settings/SubagentRoleDocumentsViewModel.kt")
        val runs = src("ui/subagent/SubagentRunExportViewModel.kt")
        val operation = src("ui/subagent/SubagentDocumentOperation.kt")
        for (ui in listOf(editor, export)) {
            assertFalse(ui.contains("rememberCoroutineScope"))
            assertFalse(ui.contains("withContext(Dispatchers.IO)"))
            assertTrue(ui.contains(".state.collectAsState()"))
            assertTrue(ui.contains("LaunchedEffect("))
        }
        for (vm in listOf(roles, runs)) {
            assertTrue(vm.contains("AndroidViewModel(application)"))
            assertTrue(vm.contains("(viewModelScope)"))
            assertTrue(vm.contains("getApplication<Application>().contentResolver"))
            assertFalse(vm.contains("LocalContext"))
        }
        assertTrue(export.contains("viewModel(key = \"subagent-run-export:"))
        assertTrue(export.contains("key(exporter) { exporter.state.collectAsState() }"))
        assertTrue(editor.contains("documents.exportRole(uri, exportJson)"))
        assertTrue(export.contains("exporter.write(uri, text)"))
        assertTrue(editor.indexOf("openDraft(result.result.definition, true)") < editor.indexOf("documents.consume(completion.id)"))
        assertTrue(export.indexOf("toast(saved)") < export.indexOf("exporter.consume(completion.id)"))
        assertFalse(editor.substringAfter("val exportLauncher =").substringBefore("val importLauncher =").contains("val payload = exportJson"))
        assertFalse(export.substringAfter("val launcher =").substringBefore("return SubagentExportActions(").contains("pendingText = null\n        if"))
        assertTrue(roles.contains("val existing = definitions.map"))
        assertTrue(roles.contains("allowedTools = it.allowedTools?.toList()"))
        assertTrue(roles.contains("disallowedTools = it.disallowedTools.toList()"))
        assertTrue(roles.contains("val availableModelGroupIds = modelGroupIds.toSet()"))
        assertTrue(operation.contains("StateFlow<State<T>>"))
        assertTrue(operation.contains("completion?.id == id"))
        assertTrue(operation.contains("Outcome.Cancelled"))
    }

    @Test fun `details preserve unsent corrections and distinguish retry from continuation`() {
        val detail = src("ui/subagent/SubagentDetailScreen.kt")
        assertTrue(detail.contains("var steerText by rememberSaveable(runId)"))
        assertTrue(detail.contains("var text by rememberSaveable(runId)"))
        assertTrue(detail.contains("if (feedback?.startsWith(\"Queued\") == true)"))
        assertTrue(detail.contains("if (feedback.startsWith(\"Queued\")) text = \"\""))
        assertTrue(detail.contains("ChatSubagentRunsHolder.isDetached(run.id)"))
        assertTrue(detail.contains("!run.isActive && ChatSubagentRunsHolder.retryRun != null"))
        assertTrue(detail.contains("!run.isActive && ChatSubagentRunsHolder.resumeRun != null"))
        assertTrue(detail.contains("SubagentStackSummary::identity"))
        assertFalse(detail.contains("Text(\"Continue"))
    }
}

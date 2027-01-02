package com.openminis.app.ui.project

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guard the list wiring in addition to the device gesture tests. */
class ProjectsSwipeRevealTest {
    private val screen by lazy {
        ProductionSources.read("ui/project/ProjectsScreen.kt")
            .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("//[^\\n]*"), "")
    }
    private val row get() = screen.substringAfter("private fun ProjectRow(")
        .substringBefore("fun ProjectEditorDialog(")

    @Test fun leftSwipeRevealsBothActionsWithoutDismissingTheProject() {
        assertTrue(row.contains("SwipeRowActions("))
        assertTrue(row.contains("label = stringResource(R.string.common_edit)"))
        assertTrue(row.contains("label = stringResource(R.string.common_delete)"))
        assertTrue(row.contains("onClick = onEdit"))
        assertTrue(row.contains("onClick = onDelete"))
        assertFalse(screen.contains("SwipeToDismissBox"))
        assertFalse(screen.contains("rememberSwipeToDismissBoxState"))
    }

    @Test fun foregroundMatchesClassicBackgroundOrPorcelainCardAndArchiveRemainsAvailable() {
        assertTrue(row.contains("rowColor = if (porcelain) chatPalette.secondaryBg else palette.background"))
        assertTrue(row.contains(".background(chatPalette.secondaryBg)"))
        assertTrue(row.contains("IconButton(onClick = onArchive)"))
        assertFalse(row.contains("IconButton(onClick = onDelete)"))
        assertTrue(row.contains(".clickable(onClick = onOpen)"))
        assertTrue(screen.contains("items(state.rows, key = { it.project.id })"))
    }

    @Test fun editingPrefillsAllExistingProjectDefaults() {
        val editor = screen.substringAfter("pendingEdit?.let { project ->")
            .substringBefore("pendingDelete?.let")
        assertTrue(editor.contains("key(project.id)"))
        assertTrue(editor.contains("initialName = project.name"))
        assertTrue(editor.contains("initialDescription = project.description.orEmpty()"))
        assertTrue(editor.contains("initialMemory = project.memoryOn"))
        assertTrue(editor.contains("initialModelBinding = project.defaultModelBinding"))
        assertTrue(editor.contains("initialThinkingLevel = project.defaultThinkingLevel"))
        assertTrue(editor.contains("onUpdate(project, name, description, memory, modelBinding, thinkingLevel)"))
    }

    @Test fun deleteOnlyRunsAfterTheExistingNamedConfirmation() {
        assertTrue(screen.contains("onDelete = { pendingDelete = row.project }"))
        val confirmation = screen.substringAfter("pendingDelete?.let { project ->")
            .substringBefore("private fun Notice")
        assertTrue(confirmation.contains("AlertDialog("))
        assertTrue(confirmation.contains("projects_delete_body, project.name"))
        assertTrue(confirmation.contains("confirmButton ="))
        assertTrue(confirmation.contains("onDelete(project)"))
        assertTrue(confirmation.contains("onDismissRequest = { pendingDelete = null }"))
        assertTrue(confirmation.contains("common_cancel"))
    }

    // Source guards only: these do not inject Room failures or execute the ViewModel.
    @Test fun allMutationsUseTheGuardedHelperAndReloadEvenAfterRejection() {
        val viewModel = ProductionSources.read("ui/project/ProjectsViewModel.kt")
        listOf("create", "update", "archive", "delete").forEach { method ->
            val body = viewModel.substringAfter("fun $method(").substringBefore("\n    fun ")
            assertTrue("$method must use exception-safe mutation handling", body.contains("mutate(\"$method\""))
            assertTrue("$method must still call the store", body.contains("store.$method("))
        }
        val helper = viewModel.substringAfter("private suspend fun <T> mutate(").substringBefore("    fun create(")
        assertTrue(helper.contains("copy(error = outcome.reason, message = null)"))
        assertTrue(helper.contains("copy(error = null, message = successMessage(outcome.value))"))
        assertTrue(helper.contains("ProjectStore.Result.Rejected(e.message ?:"))
        assertTrue(helper.contains("AppLogger.warning(TAG,"))
        assertTrue(helper.contains("catch (e: CancellationException) {\n            throw e"))
        assertTrue(helper.contains("catch (e: Exception)"))
        assertTrue("Reload must follow the entire result branch", helper.contains("}\n        refreshRows()"))
        assertFalse(helper.contains("if (outcome"))
        assertFalse(helper.contains("refresh()"))
    }

    @Test fun reloadPreservesNoticesAndPropagatesCancellation() {
        val viewModel = ProductionSources.read("ui/project/ProjectsViewModel.kt")
        val reload = viewModel.substringAfter("private suspend fun refreshRows()").substringBefore("private suspend fun <T> mutate(")
        assertTrue(reload.contains("store.listActive().map"))
        assertTrue(reload.contains("dao.countSessionsInProject(project.id)"))
        assertTrue(reload.contains("copy(loading = false, rows = rows)"))
        assertTrue(reload.contains("error = _state.value.error ?: (e.message ?:"))
        assertTrue(reload.contains("AppLogger.warning(TAG,"))
        assertTrue(reload.contains("catch (e: CancellationException) {\n            throw e"))
        assertFalse(reload.contains("error = null"))
        assertFalse(reload.contains("message ="))
        assertTrue(viewModel.contains("fun refresh() {"))
        val publicRefresh = viewModel.substringAfter("fun refresh() {").substringBefore("private suspend fun refreshRows()")
        assertTrue(publicRefresh.contains("refreshRows()"))
        assertFalse(publicRefresh.contains("error = null"))
    }

    @Test fun realViewModelStillOwnsPersistence() {
        assertTrue(screen.contains("onCreate = viewModel::create"))
        assertTrue(screen.contains("onUpdate = viewModel::update"))
        assertTrue(screen.contains("onArchive = viewModel::archive"))
        assertTrue(screen.contains("onDelete = viewModel::delete"))
        val viewModel = ProductionSources.read("ui/project/ProjectsViewModel.kt")
        assertTrue(viewModel.contains("skillsAllowJson = project.skillsAllowJson"))
    }
}

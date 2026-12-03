package com.openminis.app.ui.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.openminis.app.ProductionSources

/**
 * [T-modelgroups-swipe-reveal-actions] The model-group list row must REVEAL
 * Edit + Delete buttons on a left swipe, not delete on the swipe itself.
 *
 * Why a source guard instead of a UI test: the row is a private composable
 * inside ModelGroupsScreen and pulling it out just to assert on it would need
 * a Compose test harness this module doesn't run. The load-bearing decisions
 * are all textual anyway — which swipe primitive wraps the row, whether the
 * actions include both buttons, and whether delete still routes through a
 * confirmation — so assert them here.
 *
 * The old shape (SwipeToDismissBox + LaunchedEffect on EndToStart calling
 * removeGroup) deleted a group with no confirmation and no way to offer a
 * second action. If that wiring comes back, this test fails.
 */
class ModelGroupsSwipeRevealTest {

    private val screen: String by lazy {
        ProductionSources.read("ui/settings/ModelGroupsScreen.kt")
    }

    private fun stripComments(text: String): String =
        text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("//[^\n]*"), "")

    @Test
    fun `the row reveals actions instead of dismissing on swipe`() {
        val code = stripComments(screen)
        assertTrue(
            "the group row must be wrapped in SwipeRowActions",
            code.contains("SwipeRowActions("),
        )
        assertFalse(
            "SwipeToDismissBox must be gone from the model-group list",
            code.contains("SwipeToDismissBox"),
        )
        assertFalse(
            "rememberSwipeToDismissBoxState must be gone — the row must survive the swipe",
            code.contains("rememberSwipeToDismissBoxState"),
        )
    }

    @Test
    fun `the revealed actions are edit and delete`() {
        val code = stripComments(screen)
        assertTrue(
            "the reveal must offer an Edit action",
            code.contains("label = stringResource(R.string.common_edit)"),
        )
        assertTrue(
            "the reveal must offer a Delete action",
            code.contains("label = stringResource(R.string.common_delete)"),
        )
        assertTrue(
            "the Edit action must open the rename dialog state",
            code.contains("renamingGroupId = group.id"),
        )
        assertTrue(
            "the Delete action must stage a confirmation, not delete inline",
            code.contains("pendingDeleteId = group.id"),
        )
    }

    @Test
    fun `delete from the list still asks for confirmation by name`() {
        val code = stripComments(screen)
        assertTrue(
            "the delete dialog must name the group it will destroy",
            code.contains("model_group_detail_delete_named_group_confirm"),
        )
        assertTrue(
            "the dialog must actually call removeGroup on confirm",
            code.contains("providerRepository.removeGroup(deletingGroup.id)"),
        )
    }

    @Test
    fun `rename writes through updateGroup`() {
        val code = stripComments(screen)
        assertTrue(
            "the rename dialog must persist through updateGroup",
            code.contains("providerRepository.updateGroup(editingGroup.copy(name = trimmed))"),
        )
        assertTrue(
            "the rename field must be prefilled with the current name",
            code.contains("renameText = group.name"),
        )
    }
}

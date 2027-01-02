package com.openminis.app.ui.project

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import com.openminis.app.ui.theme.PorcelainStyle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.R
import com.openminis.app.data.db.ProjectEntity
import com.openminis.app.data.model.ProviderConfig
import com.openminis.app.ui.theme.MinisTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProjectsSwipeActionsRenderTest {
    @get:Rule val rule = createComposeRule()
    private val project = ProjectEntity(
        id = "first", name = "Project One", description = "Existing description",
        workspaceSubdir = "projects/first", defaultModelBinding = """{"type":"group","groupId":"saved-group"}""",
        memoryEnabled = 0, skillsAllowJson = "[\"saved-skill\"]", createdAt = 1, updatedAt = 1,
        defaultThinkingLevel = "HIGH",
    )
    private val other = project.copy(id = "second", name = "Project Two", description = "Second description")
    private var state by mutableStateOf(ProjectsViewModel.UiState(
        loading = false,
        rows = listOf(ProjectsViewModel.Row(project, 2), ProjectsViewModel.Row(other, 0)),
    ))
    private var opened: ProjectEntity? = null
    private var archived: ProjectEntity? = null
    private var deleted: ProjectEntity? = null
    private var updated: ProjectEntity? = null
    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun content(
        dark: Boolean = false,
        surfaceStyle: String = PorcelainStyle.PORCELAIN,
        systemFontScale: Float = 1f,
        appFontScale: Float = 1f,
    ) {
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, systemFontScale)) {
                MinisTheme(darkTheme = dark, surfaceStyle = surfaceStyle, fontScale = appFontScale) {
                    ProjectsContent(
                        state = state,
                        providerConfig = ProviderConfig(),
                        onBack = {},
                        onOpenSessions = { opened = it },
                        onCreate = { _, _, _, _, _ -> error("Unexpected create") },
                        onUpdate = { target, name, description, memory, binding, thinking ->
                            updated = target.copy(
                                name = name, description = description, memoryEnabled = if (memory) 1 else 0,
                                defaultModelBinding = binding, defaultThinkingLevel = thinking,
                            )
                        },
                        onArchive = { archived = it },
                        onDelete = { deleted = it },
                    )
                }
            }
        }
    }
    private fun reveal(id: String = project.id) {
        rule.onNodeWithTag("project-row-$id").performTouchInput { swipeLeft() }
        rule.waitForIdle()
    }

    private fun action(id: Int, projectId: String = project.id) = rule.onNode(
        hasText(text(id)) and hasAnyAncestor(hasTestTag("project-row-$projectId")),
    )
    private fun dialogButton(id: Int) = rule.onNode(hasText(text(id)) and hasAnyAncestor(isDialog()))

    @Test fun swipeOnlyRevealsAndRightSwipeClosesWithoutDeletingOrOpening() {
        content()
        val foreground = rule.onNodeWithTag("project-open-first")
        val rowBounds = rule.onNodeWithTag("project-row-first").fetchSemanticsNode().boundsInRoot
        val resting = foreground.fetchSemanticsNode().boundsInRoot
        // boundsInRoot is clipped at the row's left edge while revealing, so check
        // the moving right edge rather than assuming the left edge becomes negative.
        assertEquals("Foreground starts at the row origin", rowBounds.left, resting.left, 1f)
        assertEquals("Foreground initially covers the actions", rowBounds.right, resting.right, 1f)
        reveal()
        val revealed = foreground.fetchSemanticsNode().boundsInRoot
        assertTrue("Left swipe must actually translate the foreground", revealed.right < resting.right - 1f)
        assertEquals(resting.top, revealed.top, 1f)
        action(R.string.common_edit).assertIsDisplayed()
        action(R.string.common_delete).assertIsDisplayed()
        rule.runOnIdle {
            assertNull(opened)
            assertNull(deleted)
            assertNull(updated)
        }
        rule.onNodeWithTag("project-row-first").performTouchInput { swipeRight() }
        rule.waitForIdle()
        val closed = foreground.fetchSemanticsNode().boundsInRoot
        assertEquals("Right swipe restores the foreground left edge", resting.left, closed.left, 1f)
        assertEquals("Right swipe restores the foreground right edge", resting.right, closed.right, 1f)
        assertEquals(resting.top, closed.top, 1f)
        assertEquals(resting.bottom, closed.bottom, 1f)
        // A coordinate tap, not a semantic OnClick that also works through an overlay.
        foreground.performTouchInput { click() }
        rule.runOnIdle { assertEquals(project, opened) }
    }

    @Test fun editPrefillsAndSavesTheSelectedProjectWithoutResettingDefaults() {
        content()
        reveal(other.id)
        action(R.string.common_edit, other.id).performTouchInput { click() }
        rule.onNode(hasSetTextAction() and hasText(other.name)).performTextReplacement("Renamed project")
        rule.onNode(hasSetTextAction() and hasText(other.description!!)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.common_save)).performClick()
        rule.runOnIdle {
            assertEquals(other.copy(name = "Renamed project"), updated)
            assertNull(opened)
            assertNull(deleted)
        }
    }

    @Test fun cancelEditDoesNotWriteAndAnotherProjectGetsItsOwnValues() {
        content()
        reveal()
        action(R.string.common_edit).performTouchInput { click() }
        rule.onNode(hasSetTextAction() and hasText(project.name)).performTextReplacement("Discarded name")
        rule.onNodeWithText(text(R.string.common_cancel)).performClick()
        rule.runOnIdle { assertNull(updated) }
        reveal(other.id)
        action(R.string.common_edit, other.id).performTouchInput { click() }
        rule.onNode(hasSetTextAction() and hasText(other.name)).assertIsDisplayed()
        rule.onNodeWithText("Discarded name").assertDoesNotExist()
    }

    @Test fun deleteRequiresConfirmationAndCancelDoesNotDelete() {
        content()
        reveal()
        action(R.string.common_delete).performTouchInput { click() }
        rule.onNodeWithText(text(R.string.projects_delete_title)).assertIsDisplayed()
        rule.runOnIdle { assertNull(deleted) }
        rule.onNodeWithText(text(R.string.common_cancel)).performClick()
        rule.runOnIdle { assertNull(deleted) }
        reveal(other.id)
        action(R.string.common_delete, other.id).performTouchInput { click() }
        dialogButton(R.string.common_delete).performClick()
        rule.runOnIdle {
            assertEquals(other, deleted)
            assertNull(opened)
        }
    }

    @Test fun porcelainDayLargeFontKeepsLongTitleClearOfArchive() = measureLargeFontRow(dark = false)

    @Test fun porcelainNightLargeFontKeepsLongTitleClearOfArchive() = measureLargeFontRow(dark = true)

    @Test fun classicStillOpensAndArchivesWithItsOriginalRow() {
        content(surfaceStyle = PorcelainStyle.DEFAULT)
        rule.onNodeWithTag("project-open-first").performTouchInput { click() }
        rule.runOnIdle { assertEquals(project, opened) }
        rule.onNode(
            hasContentDescription(text(R.string.projects_archive)) and
                hasAnyAncestor(hasTestTag("project-row-first")),
        ).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        rule.runOnIdle { assertEquals(project, archived) }
    }

    private fun measureLargeFontRow(dark: Boolean) {
        val longName = "Long project 项目名称 ".repeat(12)
        state = state.copy(rows = listOf(ProjectsViewModel.Row(project.copy(name = longName), 234)))
        content(dark = dark, systemFontScale = 1.3f, appFontScale = 1.21f)
        rule.onNodeWithTag("project-open-first").assertHeightIsAtLeast(72.dp)
        val archive = rule.onNode(
            hasContentDescription(text(R.string.projects_archive)) and
                hasAnyAncestor(hasTestTag("project-row-first")),
        )
        archive.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        val titleBounds = rule.onNodeWithText(longName, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val archiveBounds = archive.fetchSemanticsNode().boundsInRoot
        assertTrue("Long title must retain a positive text area", titleBounds.width > 0f)
        assertTrue("Title must not overlap Archive", titleBounds.right <= archiveBounds.left + 1f)
        val rowBounds = rule.onNodeWithTag("project-open-first").fetchSemanticsNode().boundsInRoot
        assertTrue("Row must grow to contain large text", titleBounds.bottom <= rowBounds.bottom)
        reveal()
        action(R.string.common_edit).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            .performTouchInput { click() }
        rule.onNode(
            hasClickAction() and hasAnyAncestor(isDialog()) and
                androidx.compose.ui.test.hasAnyDescendant(hasText(text(R.string.projects_field_model))),
            useUnmergedTree = true,
        ).assertHeightIsAtLeast(48.dp)
    }

    @Test fun deleteTargetSurvivesListReorderingWhileConfirmationIsOpen() {
        content()
        reveal()
        action(R.string.common_delete).performTouchInput { click() }
        rule.runOnIdle { state = state.copy(rows = state.rows.reversed()) }
        dialogButton(R.string.common_delete).performClick()
        rule.runOnIdle { assertEquals(project, deleted) }
    }
}

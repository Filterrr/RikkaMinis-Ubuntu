package com.openminis.app.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.openminis.app.ui.theme.MinisTheme
import com.openminis.app.ui.theme.PorcelainStyle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** CI 编译此契约；没有 connectedAndroidTest 结果就不冒充已跑真机。 */
@RunWith(AndroidJUnit4::class)
class DrawerProjectRenderTest {
    @get:Rule val rule = createComposeRule()
    private var projects by mutableStateOf(listOf(
        DrawerProjectRow("p-empty", "Empty project", sessionCount = 0),
        DrawerProjectRow("p-work", "Work project", sessionCount = 2),
    ))
    private var selectedId: String? = null
    private var manageClicks = 0

    private fun content(style: String, dark: Boolean) {
        rule.setContent {
            MinisTheme(darkTheme = dark, surfaceStyle = style) {
                Column(Modifier.width(300.dp)) {
                    DrawerFilterChips(
                        selected = DrawerFilter.PROJECT,
                        sessions = emptyList(),
                        nowMillis = 1_000L,
                        onSelect = {},
                        projectCount = projects.size,
                    )
                    DrawerProjectList(
                        projects = projects,
                        loading = false,
                        loadFailed = false,
                        searchActive = false,
                        searchPending = false,
                        onProjectClick = { selectedId = it },
                        onManageProjects = { manageClicks++ },
                    )
                }
            }
        }
    }

    private fun exercise(style: String, dark: Boolean) {
        content(style, dark)
        rule.onNodeWithTag("drawer-filter-project").assertIsSelected().assertTextContains("2", substring = true)
        rule.onNodeWithTag("drawer-project-p-empty").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals("p-empty", selectedId) }
        rule.onNodeWithTag("drawer-project-p-work").performClick()
        rule.runOnIdle { assertEquals("p-work", selectedId) }
        rule.onNodeWithTag("drawer-project-manage").performClick()
        rule.runOnIdle { assertEquals(1, manageClicks) }
    }

    @Test fun classicDay() = exercise(PorcelainStyle.DEFAULT, false)
    @Test fun classicNight() = exercise(PorcelainStyle.DEFAULT, true)
    @Test fun porcelainDay() = exercise(PorcelainStyle.PORCELAIN, false)
    @Test fun porcelainNight() = exercise(PorcelainStyle.PORCELAIN, true)

    @Test fun newProjectAppearsAndArchivedProjectDisappearsWithoutSessionChanges() {
        content(PorcelainStyle.DEFAULT, false)
        rule.runOnIdle { projects = projects + DrawerProjectRow("p-new", "Just created") }
        rule.onNodeWithTag("drawer-project-p-new").assertIsDisplayed()
        rule.onNodeWithTag("drawer-filter-project").assertTextContains("3", substring = true)
        rule.runOnIdle { projects = projects.filterNot { it.id == "p-work" } }
        rule.onNodeWithTag("drawer-project-p-work").assertDoesNotExist()
        rule.onNodeWithTag("drawer-filter-project").assertTextContains("2", substring = true)
    }

    @Test fun sameNameProjectsDispatchTheirOwnIds() {
        rule.runOnIdle { projects = listOf(DrawerProjectRow("one", "Same"), DrawerProjectRow("two", "Same")) }
        content(PorcelainStyle.DEFAULT, false)
        rule.onNodeWithTag("drawer-project-two").performClick()
        rule.runOnIdle { assertEquals("two", selectedId) }
    }

    @Test fun zeroProjectsShowsAnEmptyPageAndKeepsACreationEntry() {
        rule.runOnIdle { projects = emptyList() }
        content(PorcelainStyle.DEFAULT, false)
        rule.onNodeWithTag("drawer-project-empty").assertIsDisplayed()
        rule.onNodeWithTag("drawer-project-manage").assertIsDisplayed()
        rule.onNodeWithText("Work project").assertDoesNotExist()
    }
}

package com.openminis.app.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.openminis.app.ui.theme.MinisTheme
import com.openminis.app.ui.theme.PorcelainStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 真 Compose 交互契约。CI 编译不等于已在设备执行。 */
@RunWith(AndroidJUnit4::class)
class DrawerSearchRenderTest {
    @get:Rule val rule = createComposeRule()
    private val search = DrawerSearchState()
    private var filter by mutableStateOf(DrawerFilter.PROJECT)

    private fun exercise(style: String, dark: Boolean) {
        rule.setContent {
            MinisTheme(darkTheme = dark, surfaceStyle = style) {
                val focus = remember { FocusRequester() }
                Column(Modifier.width(300.dp)) {
                    DrawerSearchActions(
                        expanded = search.expanded,
                        query = search.query,
                        searchFocus = focus,
                        onQueryChange = search::updateQuery,
                        onOpen = search::open,
                        onClose = search::close,
                        onNewChat = {},
                    )
                    DrawerFilterChips(
                        selected = filter,
                        sessions = emptyList(),
                        nowMillis = 1_000_000_000L,
                        onSelect = { filter = it },
                    )
                }
            }
        }
        val filtersBefore = rule.onNodeWithTag("drawer-filter-chips").fetchSemanticsNode().boundsInRoot
        val actionsBefore = rule.onNodeWithTag("drawer-search-actions").fetchSemanticsNode().boundsInRoot
        rule.onNodeWithTag("drawer-search-input").assertDoesNotExist()
        rule.onNodeWithTag("drawer-filter-project").assertIsSelected()
        rule.onNodeWithTag("drawer-search-button").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("drawer-search-input").assertIsDisplayed().performTextInput("needle")
        rule.onNodeWithTag("drawer-filter-chips").assertIsDisplayed()
        rule.onNodeWithTag("drawer-filter-project").assertIsSelected()
        val filtersAfter = rule.onNodeWithTag("drawer-filter-chips").fetchSemanticsNode().boundsInRoot
        val actionsAfter = rule.onNodeWithTag("drawer-search-actions").fetchSemanticsNode().boundsInRoot
        assertEquals(filtersBefore.top, filtersAfter.top, 0.5f)
        assertEquals(actionsBefore.height, actionsAfter.height, 0.5f)
        rule.runOnIdle {
            assertTrue(search.expanded)
            assertEquals("needle", search.query)
        }
        rule.onNodeWithTag("drawer-search-close", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("drawer-search-input").assertDoesNotExist()
        rule.onNodeWithTag("drawer-search-button").assertIsDisplayed()
        rule.onNodeWithTag("drawer-filter-project").assertIsSelected()
        rule.runOnIdle { assertEquals("", search.query) }
        // 项目数为零也能保留选择；再切最近不应打开搜索。
        rule.onNodeWithTag("drawer-filter-recent").performClick().assertIsSelected()
        rule.runOnIdle { assertTrue(!search.expanded) }
    }

    @Test fun porcelainDay() = exercise(PorcelainStyle.PORCELAIN, false)
    @Test fun porcelainNight() = exercise(PorcelainStyle.PORCELAIN, true)
    @Test fun classicDay() = exercise(PorcelainStyle.DEFAULT, false)
    @Test fun classicNight() = exercise(PorcelainStyle.DEFAULT, true)
}

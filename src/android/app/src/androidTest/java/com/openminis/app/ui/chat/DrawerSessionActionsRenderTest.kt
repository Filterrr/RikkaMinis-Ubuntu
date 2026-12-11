package com.openminis.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.R
import com.openminis.app.ui.components.MinisAlertDialog
import com.openminis.app.ui.theme.MinisTheme
import com.openminis.app.ui.theme.PorcelainStyle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 真交互测试；CI 只编译，不冒充已在设备跑过。 */
@RunWith(AndroidJUnit4::class)
class DrawerSessionActionsRenderTest {
    @get:Rule val rule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val addLabel get() = context.getString(R.string.drawer_session_add_to_project)
    private val deleteLabel get() = context.getString(R.string.delete)
    private val cancelLabel get() = context.getString(R.string.cancel)
    private var showing by mutableStateOf(true)
    private var confirmingDelete by mutableStateOf(false)
    private var picks = 0
    private var deletes = 0

    private fun mount(style: String, dark: Boolean, projectAvailable: Boolean = true) {
        rule.setContent {
            MinisTheme(darkTheme = dark, surfaceStyle = style) {
                if (showing) {
                    DrawerSessionActionsDialog(
                        title = "Target chat",
                        onDismissRequest = { showing = false },
                        onDelete = {
                            showing = false
                            confirmingDelete = true
                        },
                        onPickProject = if (projectAvailable) {
                            {
                                showing = false
                                picks++
                            }
                        } else null,
                    )
                }
                if (confirmingDelete) {
                    MinisAlertDialog(
                        title = "Confirm deletion",
                        onDismissRequest = { confirmingDelete = false },
                        confirmText = deleteLabel,
                        onConfirm = {
                            deletes++
                            confirmingDelete = false
                        },
                    )
                }
            }
        }
    }

    private fun exercise(style: String, dark: Boolean) {
        mount(style, dark)
        rule.onNodeWithText("Target chat").assertIsDisplayed()
        rule.onNodeWithText(deleteLabel).assertIsDisplayed()
        rule.onNodeWithText(addLabel).assertIsDisplayed().performClick()
        rule.runOnIdle {
            assertEquals(1, picks)
            assertEquals(0, deletes)
            assertEquals(false, confirmingDelete)
            showing = true
        }
        rule.onNodeWithText(deleteLabel).performClick()
        rule.onNodeWithText("Confirm deletion").assertIsDisplayed()
        rule.runOnIdle { assertEquals("选择删除还不能直接删", 0, deletes) }
        rule.onNodeWithText(cancelLabel).performClick()
        rule.runOnIdle {
            assertEquals(1, picks)
            assertEquals(0, deletes)
            showing = true
        }
        rule.onNodeWithText(deleteLabel).performClick()
        rule.onNodeWithText(deleteLabel).performClick()
        rule.runOnIdle {
            assertEquals(1, picks)
            assertEquals(1, deletes)
        }
    }

    @Test fun classicDay() = exercise(PorcelainStyle.DEFAULT, false)
    @Test fun classicNight() = exercise(PorcelainStyle.DEFAULT, true)
    @Test fun porcelainDay() = exercise(PorcelainStyle.PORCELAIN, false)
    @Test fun porcelainNight() = exercise(PorcelainStyle.PORCELAIN, true)

    @Test fun backDismissesWithoutPerformingAnAction() {
        mount(PorcelainStyle.DEFAULT, false)
        rule.onNodeWithText(addLabel).assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
        )
        rule.waitForIdle()
        rule.onNodeWithText("Target chat").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(0, picks)
            assertEquals(0, deletes)
            assertEquals(false, confirmingDelete)
        }
    }

    @Test fun hostWithoutProjectNavigationOffersCancel() {
        mount(PorcelainStyle.DEFAULT, false, projectAvailable = false)
        rule.onNodeWithText(addLabel).assertDoesNotExist()
        rule.onNodeWithText(cancelLabel).assertIsDisplayed().performClick()
        rule.onNodeWithText("Target chat").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(0, picks)
            assertEquals(0, deletes)
            assertEquals(false, confirmingDelete)
        }
    }
}

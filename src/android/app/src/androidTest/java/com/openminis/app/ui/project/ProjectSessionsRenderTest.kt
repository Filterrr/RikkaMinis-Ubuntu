package com.openminis.app.ui.project

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.db.ProjectEntity
import com.openminis.app.ui.theme.MinisTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProjectSessionsRenderTest {
    @get:Rule val rule = createComposeRule()
    private val project = ProjectEntity(
        id = "p-work", name = "Project Work", description = null, workspaceSubdir = "p-work",
        defaultModelBinding = null, skillsAllowJson = null, createdAt = 1, updatedAt = 1,
    )
    private fun session(id: String, pid: String?, parent: String? = null) = ChatSessionEntity(
        id = id, title = "Title $id", modelId = "m", createdAt = 1, updatedAt = 1,
        projectId = pid, parentSessionId = parent,
    )
    private var state by mutableStateOf(ProjectSessionsViewModel.UiState(
        loading = false,
        project = project,
        sessions = listOf(session("joined", "p-work"), session("foreign", "p-other"), session("child", "p-work", "joined")),
    ))
    private var opened: String? = null
    private var newProject: String? = null
    private var backs = 0

    private fun content() {
        rule.setContent {
            MinisTheme {
                ProjectSessionsContent(
                    state = state,
                    onBack = { backs++ },
                    onOpenSession = { opened = it },
                    onNewSession = { newProject = it },
                )
            }
        }
    }

    @Test fun onlyJoinedRootsAreVisibleAndClickableIncludingZeroMessageSessions() {
        content()
        rule.onNodeWithTag("project-session-joined").assertIsDisplayed().performClick()
        rule.onNodeWithTag("project-session-foreign").assertDoesNotExist()
        rule.onNodeWithTag("project-session-child").assertDoesNotExist()
        rule.runOnIdle { assertEquals("joined", opened) }
    }

    @Test fun membershipStateChangesUpdateTheVisibleList() {
        content()
        rule.runOnIdle { state = state.copy(sessions = listOf(session("added", "p-work"))) }
        rule.onNodeWithTag("project-session-added").assertIsDisplayed()
        rule.onNodeWithTag("project-session-joined").assertDoesNotExist()
    }

    @Test fun emptyProjectStillPermitsCreatingACorrectlyBoundChatAndGoingBack() {
        rule.runOnIdle { state = state.copy(sessions = emptyList()) }
        content()
        rule.onNodeWithTag("project-sessions-list").assertDoesNotExist()
        rule.onNodeWithTag("project-sessions-new").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals("p-work", newProject) }
        rule.onNodeWithTag("project-sessions-back").performClick()
        rule.runOnIdle { assertEquals(1, backs) }
    }

    @Test fun deletedProjectDoesNotLeakStaleRowsOrOfferANewChatInADeadProject() {
        content()
        rule.runOnIdle { state = state.copy(project = null) }
        rule.onNodeWithText("Project Work").assertDoesNotExist()
        rule.onNodeWithTag("project-session-joined").assertDoesNotExist()
        rule.onNodeWithTag("project-sessions-new").assertDoesNotExist()
        rule.onNodeWithTag("project-sessions-back").assertIsDisplayed()
    }
}

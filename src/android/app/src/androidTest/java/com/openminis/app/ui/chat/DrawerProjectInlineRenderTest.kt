package com.openminis.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.R
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.db.ProjectEntity
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.ui.theme.MinisTheme
import com.openminis.app.ui.theme.PorcelainStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 使用真实抽屉与内存 Room，不拿一份测试专用界面冒充页内交互。CI 只编译，设备执行另计。 */
@RunWith(AndroidJUnit4::class)
class DrawerProjectInlineRenderTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var db: AppDatabase
    private lateinit var repo: ChatRepository
    private val browse = DrawerBrowseState()
    private val search = DrawerSearchState()
    private var mounted by mutableStateOf(true)
    private var openedSession: String? = null
    private var pickedSession: String? = null
    private var newProject: String? = "not-clicked"
    private var newClicks = 0
    private var manageClicks = 0
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun project(id: String, name: String) = ProjectEntity(
        id = id, name = name, description = null, workspaceSubdir = id,
        defaultModelBinding = null, skillsAllowJson = null, createdAt = 1, updatedAt = 1,
    )
    private fun session(id: String, title: String, projectId: String, parent: String? = null) = ChatSessionEntity(
        id = id, title = title, modelId = "m", createdAt = 1, updatedAt = 1,
        projectId = projectId, parentSessionId = parent,
    )

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repo = ChatRepository(db.chatDao(), projectDao = db.projectDao())
        runBlocking(Dispatchers.IO) {
            db.projectDao().insert(project("p-work", "Work project"))
            db.projectDao().insert(project("p-other", "Other project"))
            db.projectDao().insert(project("p-empty", "Empty project"))
            db.chatDao().insertSession(session("joined", "Joined chat", "p-work"))
            db.chatDao().insertSession(session("foreign", "Foreign chat", "p-other"))
            db.chatDao().insertSession(session("child", "Hidden child", "p-work", "joined"))
        }
        browse.selectFilter(DrawerFilter.PROJECT)
    }

    @After fun tearDown() {
        // 先卸载订阅再关库，避免测试清理本身制造 closed-database 异常。
        rule.runOnIdle { mounted = false }
        rule.waitForIdle()
        db.close()
    }

    private fun mount(style: String = PorcelainStyle.DEFAULT, dark: Boolean = false) {
        rule.setContent {
            MinisTheme(darkTheme = dark, surfaceStyle = style) {
                if (mounted) {
                    ChatHistoryDrawer(
                        chatRepository = repo,
                        currentSessionId = "current",
                        onSessionClick = { openedSession = it },
                        onNewChat = { newProject = it; newClicks++ },
                        onOpenProjects = { manageClicks++ },
                        onPickProjectSession = { pickedSession = it },
                        browseState = browse,
                        searchState = search,
                    )
                }
            }
        }
        waitForTag("drawer-project-p-work")
    }

    private fun waitForTag(tag: String) {
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun waitForText(text: String) {
        rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun waitUntilTextGone(text: String) {
        rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    }
    private fun openWork() {
        rule.onNodeWithTag("drawer-project-p-work").performClick()
        waitForText("Joined chat")
    }

    private fun exercise(style: String, dark: Boolean) {
        mount(style, dark)
        openWork()
        rule.onNodeWithTag("drawer-project-back").assertIsDisplayed()
        rule.onNodeWithTag("drawer-project-list").assertDoesNotExist()
        rule.onNodeWithText("Joined chat").assertIsDisplayed()
        rule.onNodeWithText("Foreign chat").assertDoesNotExist()
        rule.onNodeWithText("Hidden child").assertDoesNotExist()
        rule.onNodeWithTag("drawer-filter-project").assertIsSelected()
        rule.runOnIdle {
            assertEquals("p-work", browse.selectedProjectId)
            assertNull(openedSession)
            assertEquals(0, manageClicks)
        }
        rule.onNodeWithTag("drawer-project-back").performClick()
        waitForTag("drawer-project-p-work")
        rule.onNodeWithText("Joined chat").assertDoesNotExist()
        rule.runOnIdle { assertNull(browse.selectedProjectId) }
        openWork()
        rule.onNodeWithText("Joined chat").performClick()
        rule.runOnIdle { assertEquals("joined", openedSession) }
    }

    @Test fun classicDay() = exercise(PorcelainStyle.DEFAULT, false)
    @Test fun classicNight() = exercise(PorcelainStyle.DEFAULT, true)
    @Test fun porcelainDay() = exercise(PorcelainStyle.PORCELAIN, false)
    @Test fun porcelainNight() = exercise(PorcelainStyle.PORCELAIN, true)

    @Test fun emptyProjectStaysInlineAndNewChatUsesSelectedProject() {
        mount()
        rule.onNodeWithTag("drawer-project-p-empty").performClick()
        rule.onNodeWithTag("drawer-project-back").assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.projects_sessions_empty)).assertIsDisplayed()
        rule.onNodeWithText("Joined chat").assertDoesNotExist()
        rule.onNodeWithTag("drawer-new-chat").performClick()
        rule.runOnIdle { assertEquals(1, newClicks); assertEquals("p-empty", newProject) }
    }

    @Test fun selectingProjectAfterSearchClearsProjectQueryAndScopesMemberSearch() {
        mount()
        rule.runOnIdle { search.open(); search.updateQuery("Work project") }
        waitForTag("drawer-search-input")
        rule.onNodeWithTag("drawer-project-p-work").performClick()
        waitForText("Joined chat")
        rule.runOnIdle { assertFalse(search.expanded); assertEquals("", search.query) }
        rule.onNodeWithTag("drawer-search-button").performClick()
        waitForTag("drawer-search-input")
        rule.onNodeWithTag("drawer-search-input").performTextInput("Foreign chat")
        waitForText(context.getString(R.string.drawer_search_empty))
        rule.onNodeWithText("Foreign chat").assertDoesNotExist()
        rule.onNodeWithTag("drawer-project-back").assertIsDisplayed()
        rule.runOnIdle { assertEquals("p-work", browse.selectedProjectId) }
    }

    @Test fun roomMembershipChangesUpdateInlineMembersWithoutReopening() {
        mount()
        openWork()
        runBlocking(Dispatchers.IO) { db.projectDao().bindSession("foreign", "p-work") }
        waitForText("Foreign chat")
        runBlocking(Dispatchers.IO) { db.projectDao().bindSession("joined", "p-other") }
        waitUntilTextGone("Joined chat")
        rule.onNodeWithText("Foreign chat").assertIsDisplayed()
        rule.runOnIdle { assertEquals("p-work", browse.selectedProjectId) }
    }

    @Test fun archivingSelectedProjectReturnsToProjectListInsteadOfShowingOtherChats() {
        mount()
        openWork()
        runBlocking(Dispatchers.IO) { db.projectDao().setArchived("p-work", 2, 2) }
        waitForTag("drawer-project-p-other")
        rule.onNodeWithTag("drawer-project-p-work").assertDoesNotExist()
        rule.onNodeWithText("Joined chat").assertDoesNotExist()
        rule.runOnIdle { assertNull(browse.selectedProjectId); assertNull(openedSession) }
    }

    @Test fun memberLongPressKeepsTheTargetIdAndDoesNotOpenAChat() {
        mount()
        openWork()
        rule.onNodeWithText("Joined chat").performTouchInput { longClick() }
        val add = context.getString(R.string.drawer_session_add_to_project)
        waitForText(add)
        rule.onNodeWithText(add).performClick()
        rule.runOnIdle { assertEquals("joined", pickedSession); assertNull(openedSession) }
    }

    @Test fun switchingTabsOrTappingProjectTabResetsInlineSelection() {
        mount()
        openWork()
        rule.onNodeWithTag("drawer-filter-all").performClick()
        rule.onNodeWithTag("drawer-project-back").assertDoesNotExist()
        rule.runOnIdle { assertNull(browse.selectedProjectId); assertEquals(DrawerFilter.ALL, browse.filter) }
        rule.onNodeWithTag("drawer-filter-project").performClick()
        waitForTag("drawer-project-p-work")
        openWork()
        rule.onNodeWithTag("drawer-filter-project").performClick()
        waitForTag("drawer-project-p-work")
        rule.onNodeWithTag("drawer-project-back").assertDoesNotExist()
    }
}

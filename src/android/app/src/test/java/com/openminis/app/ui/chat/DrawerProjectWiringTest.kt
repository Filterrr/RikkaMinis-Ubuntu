package com.openminis.app.ui.chat

import com.openminis.app.ProductionSources
import com.openminis.app.tools.SubagentSourceText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 接线守卫不是界面实测；关键行为还由 SQLite 和 Compose 测试钉住。 */
class DrawerProjectWiringTest {
    private fun source(path: String) = SubagentSourceText.stripComments(ProductionSources.read(path))
        .replace(Regex("\\s+"), " ")

    @Test fun `drawer subscribes to projects independently of member sessions`() {
        val drawer = source("ui/chat/ChatHistoryDrawer.kt")
        assertTrue(drawer.contains("LaunchedEffect(drawerOpen, chatRepository)"))
        assertTrue(drawer.contains("dao.observeActive().collect"))
        assertFalse("不准退回一次性项目名查询", drawer.contains("listActive()"))
        assertTrue(drawer.contains("projects.map { DrawerProjectRow(it.id, it.name, it.description, counts[it.id] ?: 0) }"))
    }

    @Test fun `project tab renders projects before the flat search or session list`() {
        val drawer = source("ui/chat/ChatHistoryDrawer.kt")
        assertTrue(drawer.contains("if (showingProjects) { DrawerProjectList("))
        assertTrue(drawer.contains("val showingProjects = filter == DrawerFilter.PROJECT && selectedProject == null"))
        assertTrue(drawer.contains("onManageProjects = onOpenProjects"))
        assertTrue(drawer.contains("projectCount = projects.size"))
        assertTrue(drawer.contains("if (value == DrawerFilter.PROJECT) projectCount else sessions.count"))
        assertTrue("项目页不混入无关草稿", drawer.contains("draft?.takeIf { filter != DrawerFilter.PROJECT }"))
    }

    @Test fun `project search keeps metadata and member content matches grouped`() {
        val drawer = source("ui/chat/ChatHistoryDrawer.kt")
        assertTrue(drawer.contains("DrawerProjectFilter.apply("))
        assertTrue(drawer.contains("rootsById[it.id]?.projectId"))
        assertTrue(drawer.contains("DrawerProjectFilter.sessionCounts(sessions)"))
        assertFalse("成员计数不能只算有消息的会话", drawer.contains("DrawerProjectFilter.sessionCounts(visibleSessions)"))
    }

    @Test fun `project click selects inline without navigating or closing the drawer`() {
        val drawer = source("ui/chat/ChatHistoryDrawer.kt")
        val start = drawer.indexOf("onProjectClick = { projectId ->")
        assertTrue(start >= 0)
        val callback = drawer.substring(start, drawer.indexOf("onManageProjects =", start))
        assertTrue("点击只记下选择", callback.contains("browseState.selectProject(projectId)"))
        assertTrue("项目搜索关键词不能带进成员列表", callback.contains("if (searchExpanded) closeSearch()"))
        assertFalse(callback.contains("navigate("))
        assertFalse(callback.contains("historyDrawerState.close()"))
        for (path in listOf("ui/chat/ChatHistoryDrawer.kt", "ui/chat/ChatScreen.kt", "ui/navigation/AppNavigation.kt")) {
            assertFalse("旧的项目跳页回调必须拆掉: $path", source(path).contains("onOpenProjectSessions"))
        }
        assertTrue(drawer.contains("DrawerProjectHeader(project = selectedProject, onBack = backToProjects)"))
    }

    @Test fun `inline members use complete live roots and intersect search hits with current membership`() {
        val drawer = source("ui/chat/ChatHistoryDrawer.kt")
        assertTrue(drawer.contains("DrawerProjectFilter.members(sessions, selectedProject?.id) { it.projectId }"))
        assertTrue(drawer.contains("val scopedById = scopedSessions.associateBy { it.id }"))
        assertTrue(drawer.contains("searchResults.mapNotNull { scopedById[it.id] }"))
        assertTrue(drawer.contains("selectedProject != null -> R.string.projects_sessions_empty"))
        assertTrue("成员仍用搜索/普通两套现有会话行", Regex("DrawerSessionRow\\(").findAll(drawer).count() == 3)
    }

    @Test fun `host back returns to projects before closing the drawer and shares the same state`() {
        val drawer = source("ui/chat/ChatHistoryDrawer.kt")
        val chat = source("ui/chat/ChatScreen.kt")
        assertTrue(chat.contains("browseState = historyBrowseState"))
        val start = chat.indexOf("historyDrawerState.isOpen ->")
        assertTrue(start >= 0)
        val back = chat.substring(start, chat.indexOf("slashMenuOpen ||", start))
        val searchBranch = back.indexOf("historySearchState.expanded")
        val projectBranch = back.indexOf("historyBrowseState.selectedProjectId != null")
        val returnToProjects = back.indexOf("historyBrowseState.backToProjects()")
        val closeDrawer = back.indexOf("historyDrawerState.close()")
        assertTrue("搜索返回优先于项目返回", searchBranch >= 0 && projectBranch > searchBranch)
        assertTrue("项目返回必须存在并先于关抽屉", returnToProjects > projectBranch && closeDrawer > returnToProjects)
        assertTrue(drawer.contains("active.none { it.id == selectedId }"))
        assertTrue(drawer.contains("browseState.backToProjects()"))
        assertTrue(drawer.contains("listState = projectListState"))
    }

    @Test fun `new chat inside inline project keeps its binding but ordinary new chats remain unbound`() {
        val drawer = source("ui/chat/ChatHistoryDrawer.kt")
        val chat = source("ui/chat/ChatScreen.kt")
        val nav = source("ui/navigation/AppNavigation.kt")
        assertTrue(drawer.contains("onNewChat(selectedProject?.id)"))
        assertTrue(chat.contains("onNewChat = { projectId ->"))
        assertTrue(chat.contains("onNewChat(projectId)"))
        assertTrue(chat.contains("onNewChat(null)"))
        assertTrue(nav.contains("Routes.chat(draftId, projectId = projectId)"))
    }

    @Test fun `member page observes live project and root sessions with cancellation propagation`() {
        val vm = source("ui/project/ProjectSessionsViewModel.kt")
        assertTrue(vm.contains("combine(dao.observeActive(), dao.observeRootSessionsInProject(projectId))"))
        assertTrue(vm.contains("observationJob?.cancel()"))
        assertTrue(vm.contains("sessions = if (project == null) emptyList() else sessions"))
        assertTrue(vm.contains("catch (cancelled: CancellationException) { throw cancelled }"))
        assertFalse("不能只在打开页时查一次", vm.contains("store.sessionsInProject("))
    }

    @Test fun `member observation is scoped to navigation lifetime and rejects foreign rows`() {
        val nav = source("ui/navigation/AppNavigation.kt")
        val start = nav.indexOf("route = Routes.PROJECT_SESSIONS,")
        val projectRoute = nav.substring(start, nav.indexOf("route = Routes.TRACE_DETAIL,", start))
        assertTrue(projectRoute.contains("viewModelStoreOwner = backStackEntry"))
        assertTrue(projectRoute.contains("ProjectSessionsViewModel.factory("))
        val screen = source("ui/project/ProjectSessionsScreen.kt")
        assertTrue(screen.contains("it.projectId == state.project.id && !it.isChild"))
        assertTrue(screen.contains("items(memberSessions, key = { it.id })"))
        assertTrue(screen.contains("R.string.projects_unavailable"))
    }
}

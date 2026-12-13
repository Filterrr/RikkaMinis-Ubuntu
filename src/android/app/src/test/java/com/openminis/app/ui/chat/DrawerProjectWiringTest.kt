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
        assertTrue(drawer.contains("if (filter == DrawerFilter.PROJECT) { DrawerProjectList("))
        assertTrue(drawer.contains("onProjectClick = onOpenProjectSessions"))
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

    @Test fun `project click closes drawer before navigating with the selected project id`() {
        val chat = source("ui/chat/ChatScreen.kt")
        val start = chat.indexOf("onOpenProjectSessions = { projectId ->")
        assertTrue(start >= 0)
        val callback = chat.substring(start, chat.indexOf("onOpenWorkflows =", start))
        assertTrue(callback.indexOf("historyDrawerState.close()") < callback.indexOf("onOpenProjectSessions(projectId)"))
        val nav = source("ui/navigation/AppNavigation.kt")
        assertTrue(nav.contains("onOpenProjectSessions = { projectId -> navController.safeNavigate(Routes.projectSessions(projectId)) }"))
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

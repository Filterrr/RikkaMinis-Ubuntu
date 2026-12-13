package com.openminis.app.ui.chat

/** 项目列表按项目行建，别再从会话反推；零会话项目也得占一行。 */
data class DrawerProjectRow(
    val id: String,
    val name: String,
    val description: String? = null,
    val sessionCount: Int = 0,
)

object DrawerProjectFilter {
    /** 调用方传根会话，不套消息数门槛，已归入项目的空会话也算成员。 */
    fun <T> sessionCounts(sessions: List<T>, projectId: (T) -> String?): Map<String, Int> =
        sessions.mapNotNull { projectId(it)?.takeIf { id -> id.isNotBlank() } }
            .groupingBy { it }.eachCount()

    /** 与项目计数共用根会话源。没有有效选择时只显示项目列表，绝不回退到全部会话。 */
    fun <T> members(
        roots: List<T>,
        selectedProjectId: String?,
        projectId: (T) -> String?,
    ): List<T> {
        if (selectedProjectId.isNullOrBlank()) return emptyList()
        return roots.filter { projectId(it) == selectedProjectId }
    }

    /** 项目名/说明和成员会话正文都能搜；返回的仍是项目，不把成员打平。 */
    fun apply(
        projects: List<DrawerProjectRow>,
        query: String,
        matchingProjectIds: Set<String> = emptySet(),
    ): List<DrawerProjectRow> {
        val needle = query.trim()
        if (needle.isEmpty()) return projects
        return projects.filter { project ->
            project.name.contains(needle, ignoreCase = true) ||
                project.description.orEmpty().contains(needle, ignoreCase = true) ||
                project.id in matchingProjectIds
        }
    }
}

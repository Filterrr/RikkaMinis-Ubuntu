package com.openminis.app.ui.chat

enum class DrawerFilter { ALL, PROJECT, RECENT }

/** 与搜索结果叠加使用；可见性规则仍由调用方处理。 */
object DrawerSessionFilter {
    const val RECENT_WINDOW_MILLIS = 7L * 24 * 60 * 60 * 1000

    fun matches(
        filter: DrawerFilter,
        projectId: String?,
        updatedAt: Long,
        nowMillis: Long,
    ): Boolean = when (filter) {
        DrawerFilter.ALL -> true
        DrawerFilter.PROJECT -> !projectId.isNullOrBlank()
        DrawerFilter.RECENT -> updatedAt >= maxOf(0L, nowMillis - RECENT_WINDOW_MILLIS)
    }

    fun <T> apply(
        sessions: List<T>,
        filter: DrawerFilter,
        nowMillis: Long,
        projectId: (T) -> String?,
        updatedAt: (T) -> Long,
    ): List<T> = when (filter) {
        DrawerFilter.ALL -> sessions
        else -> sessions.filter { matches(filter, projectId(it), updatedAt(it), nowMillis) }
    }
}

package com.openminis.app.conversation

import com.openminis.app.data.SessionTitleSanitizer
import com.openminis.app.data.db.ResumeRow

internal enum class ResumeOrder { RECENT, INTERRUPTED_FIRST }

/** No transcript, preview or serialized messages in UI state. */
internal data class ResumeTarget(
    val id: String,
    val title: String?,
    val updatedAt: Long,
    val tailId: String,
    val paused: Boolean,
)

internal object ProjectResume {
    private val explicit = Regex(
        "(?:请)?(?:继续[，, ]*接着|接着|接上|继续|接续|延续|着)(?:上一次|上次|上轮|上一轮|之前|刚才)的?(?:会话|对话|任务|工作)(?:[，, ]*(?:继续)?开干)?",
    )
    private val generic = Regex("(?:请)?(?:继续|继续做|继续干|继续开干|接着干|接着开干|开干|go on|continue|resume)", RegexOption.IGNORE_CASE)
    private val navigable = Regex("[A-Za-z0-9_-]{1,128}")

    fun parse(raw: String): ResumeOrder? {
        if (raw.length !in 2..96) return null
        val line = raw.trim().trimEnd('。', '！', '!', '.')
        return when {
            explicit.matches(line) -> ResumeOrder.RECENT
            generic.matches(line) || TaskFrame.planContinuation(line) -> ResumeOrder.INTERRUPTED_FIRST
            else -> null
        }
    }

    // Room supplies updated_at DESC, id ASC. The existing PAUSED badge is reconciled
    // from persisted tails at startup; never load transcript bodies just to rank candidates.
    fun select(
        scope: TurnScope, order: ResumeOrder, rows: List<ResumeRow>,
        busy: (String) -> Boolean, paused: (String) -> Boolean,
    ): ResumeTarget? {
        if (scope.projectId.isNullOrBlank()) return null
        var recent: ResumeTarget? = null
        for (row in rows) {
            if (row.projectId != scope.projectId || row.id == scope.sessionId || row.id.startsWith("__") ||
                !navigable.matches(row.id) || row.tailId.isBlank() || busy(row.id)) continue
            val interrupted = paused(row.id)
            if (recent != null && !interrupted) continue
            val candidate = ResumeTarget(row.id, SessionTitleSanitizer.sanitize(row.title), row.updatedAt, row.tailId, interrupted)
            if (order == ResumeOrder.RECENT || interrupted) return candidate
            recent = candidate
        }
        return recent
    }
}

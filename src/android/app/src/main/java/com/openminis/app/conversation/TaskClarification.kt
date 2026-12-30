package com.openminis.app.conversation

/** A missing-target short-form guard, not a general pronoun resolver.
 * Only direct composer input can trigger it; no model advice or saved lesson.
 */
internal object TaskClarification {
    enum class Reason { MISSING_TARGET }

    data class Context(
        val loaded: Boolean,
        val hasAttachments: Boolean = false,
        val editing: Boolean = false,
        val busy: Boolean = false,
        val hasCurrentTarget: Boolean = false,
        val hasConversation: Boolean = false,
    )

    private val missing = Regex("(?:请)?(?:帮我)?(?:修复|修改|优化|检查|分析)(?:一下)?(?:这个|那个)(?:模块|页面|组件|接口)")

    /** Composer preflight and direct sends must inspect the same submitted text. */
    fun normalize(text: String): String = text.trim()

    fun reason(text: String, context: Context): Reason? {
        val normalized = normalize(text)
        if (!context.loaded || context.hasAttachments || context.editing || context.busy ||
            context.hasCurrentTarget || context.hasConversation || normalized.length !in 6..80 ||
            normalized.any { it == '\n' || it == '\r' }) return null
        val phrase = normalized.trimEnd('。', '！', '!', '.', '？', '?').trimEnd()
        return if (missing.matches(phrase)) Reason.MISSING_TARGET else null
    }
}

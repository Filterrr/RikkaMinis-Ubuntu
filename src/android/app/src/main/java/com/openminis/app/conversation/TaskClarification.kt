package com.openminis.app.conversation

/** A missing-target short-form guard, not a general pronoun resolver.
 * Only direct composer input can trigger it; no model advice or saved lesson.
 */
internal object TaskClarification {
    enum class Reason { MISSING_TARGET, HIGH_IMPACT, CONFLICTING_REVISION }

    // A pronoun is not a concrete destination, even if the last turn had a subject.
    // Whole clauses only: neither quoted examples nor a question about a command is one.
    private const val POINTER = "(?:前者|后者|另一个|另外一个|上次那个|最后一[个项]|倒数第(?:10|[1-9一二两三四五六七八九十])[个项]|它们?|(?:旧的|新的|之前的?|刚才的?|刚刚的?|当前的?|前面)?(?:这|那|上|下)(?:一)?(?:个|份|条|版|项|批)?|旧的|新的|之前的|刚才的|当前的|第(?:10|[1-9一二两三四五六七八九十])(?:个|项|份|条))"
    private const val OBJECT = "(?:文件夹|文件|目录|分支|项目|版本|安装包|应用|数据|备份|记录|消息|链接|方案|目录树|包|APK)?"
    private const val ACTION = "(?:删(?:除|掉|了)?|清空|清除|覆盖|替换掉|移除|卸载|安装|发布|发出去|发给|外发|上传|推送|推到|提交|合并|部署|上线|发版|付款|支付|转账)"
    private const val DEST = "(?:(?:到|给|至)?(?:main|master|线上|正式(?:版|渠道|环境)?|生产(?:环境)?|远端|群里|所有人|他|她|他们))?"
    private val vagueEffect = Regex(
        "(?:请|麻烦)?(?:帮我)?(?:就|直接|现在|马上|先|再|然后){0,2}(?:" +
            "(?:把|将)$POINTER$OBJECT(?:也|直接|都|给我){0,2}$ACTION$DEST|" +
            "$ACTION(?:一下)?$POINTER$OBJECT$DEST)(?:掉|了|吧)?", RegexOption.IGNORE_CASE,
    )
    private val englishEffect = Regex(
        "(?:please +)?(?:delete|remove|overwrite|publish|deploy|push|send|upload|install|uninstall|merge) +" +
            "(?:it|them|this|that|those|these|the +(?:former|latter|last|previous|old|other|first|second))" +
            "(?: +(?:one|file|folder|branch|version|build|release|app|project|backup)s?)?(?: +to +(?:main|production|prod))?",
        RegexOption.IGNORE_CASE,
    )
    private val boundary = Regex("[，,。;；!！\\r\\n]+")
    private val gap = Regex("[ \\t　]+")
    private fun hasVagueEffect(text: String): Boolean {
        if (text.length !in 2..320 || text.any { it in "\"'“”‘’`<>？?" }) return false
        return boundary.split(text).any { clause ->
            val part = clause.trim().trimEnd('.')
            vagueEffect.matches(gap.replace(part, "")) || englishEffect.matches(gap.replace(part, " "))
        }
    }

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
        // No conversation, attachment, or current editing mode can turn a vague
        // destructive request into proof of a target. Run before the queue.
        if (hasVagueEffect(normalized)) return Reason.HIGH_IMPACT
        val revision = TaskRevision.parse(normalized)
        if (revision != null && revision.delta == null) return Reason.CONFLICTING_REVISION
        if (!context.loaded || context.hasAttachments || context.editing || context.busy ||
            context.hasCurrentTarget || context.hasConversation || normalized.length !in 6..80 ||
            normalized.any { it == '\n' || it == '\r' }) return null
        val phrase = normalized.trimEnd('。', '！', '!', '.', '？', '?').trimEnd()
        return if (missing.matches(phrase)) Reason.MISSING_TARGET else null
    }
}

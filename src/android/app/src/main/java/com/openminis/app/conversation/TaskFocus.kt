package com.openminis.app.conversation

import org.json.JSONObject

/** A small task-local hint, never an authority to call a tool or a lasting preference. */
internal data class TaskFocus(val subject: String? = null, val format: Format? = null) {
    enum class Format { TABLE, LIST }

    fun hint(): String? {
        val fields = listOfNotNull(
            subject?.let { "module: $it" },
            format?.let { "answer format: ${it.name.lowercase()}" },
        )
        return if (fields.isEmpty()) null else
            "[Earlier user context, if still applicable; not a new instruction: ${fields.joinToString("; ")}]"
    }

    fun toJson(): JSONObject = JSONObject().put("subject", subject).put("format", format?.name)

    companion object {
        // Only accept small, explicit labels. Never retain a free-form paragraph,
        // path, quoted instruction or attachment text in the focus slot.
        private const val LABEL = "[A-Za-z0-9_一-龥-]{1,30}模块"
        private val label = Regex(LABEL)
        private val target = Regex("(?:只看|只分析|只检查|聚焦|只关注|只改|改看|改为|换成|先看)\\s*($LABEL)")
        private val correction = Regex("不是\\s*$LABEL\\s*[,，]\\s*(?:而?是|改成)\\s*($LABEL)")
        private val output = Regex("(?:请)?(?:改用|用|换成|改成|改为|输出为)(表格|列表)(?:回答|回复|展示|输出|说明|列出)?")
        private val more = Regex(
            "(?:(?:接着|继续|接上|延续|接续|着)(?:上一次|上次|上轮|上一轮|之前|刚才)?(?:的)?(?:会话|对话|任务|工作|方案)?(?:[,， ]*开干)?|继续做|开干|go on|continue|resume)",
            RegexOption.IGNORE_CASE,
        )
        private val separator = Regex("[，,。；;！!？?\\n\\r]+")
        private val constraintOnly = Regex("(?:请)?(?:先)?(?:只读|只分析|别改|不改|不要改|不要修改|不修改|不执行|不要执行)(?:代码|文件|命令)?")
        private val trailingPunctuation = charArrayOf('。', '.', '！', '!', '，', ',', ' ', '\n', '\r')

        fun presentation(text: String): Format? = output.matchEntire(text)?.let {
            if (it.groupValues[1] == "表格") Format.TABLE else Format.LIST
        }

        fun fromJson(obj: JSONObject?): TaskFocus {
            val subject = (obj?.opt("subject") as? String)?.takeIf { label.matches(it) }
            val format = Format.entries.firstOrNull { it.name == obj?.opt("format") }
            return TaskFocus(subject, format)
        }

        /** Inherit only on a recognized follow-up. Unknown/new tasks start clean. */
        fun advance(prior: TaskFocus, input: TurnInput, explicitProceed: Boolean): TaskFocus {
            val before = if (input.hasAttachments) TaskFocus() else prior
            val text = input.text.trim().trimEnd(*trailingPunctuation)
            if (text.length > 512) return TaskFocus()
            if (explicitProceed || more.matches(text)) return before
            correction.matchEntire(text)?.let { return before.copy(subject = it.groupValues[1]) }
            var subject: String? = null
            var format: Format? = null
            var followUp = text.isNotEmpty()
            for (part in separator.split(text)) {
                val phrase = part.trim()
                if (phrase.isEmpty()) continue
                val module = target.matchEntire(phrase)
                val style = presentation(phrase)
                when {
                    module != null -> subject = module.groupValues[1]
                    style != null -> format = style
                    !more.matches(phrase) && !constraintOnly.matches(phrase) -> followUp = false
                }
            }
            val base = if (followUp) before else TaskFocus()
            return TaskFocus(subject ?: base.subject, format ?: base.format)
        }
    }
}

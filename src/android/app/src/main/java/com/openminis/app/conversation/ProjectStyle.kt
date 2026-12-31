package com.openminis.app.conversation

/** These are user-named contexts, never inferred from open chats, tools or task titles. */
internal enum class StyleScene(val topic: String, val phrase: Regex) {
    ANALYSIS("分析项目", Regex("分析(?:本|当前|这个)?项目")),
    RESEARCH("做调研", Regex("(?:做)?调研")),
    PLANNING("制定方案", Regex("(?:制定|设计)(?:方案|计划)")),
    DIAGNOSIS("排查问题", Regex("(?:排查|定位)(?:问题|故障)")),
    BUILD("构建APK", Regex("(?:构建|编译|打包) *APK", RegexOption.IGNORE_CASE)),
}

internal object ProjectStyle {
    val slots = listOf(ReplyKey.FORMAT, ReplyKey.LENGTH, ReplyKey.LANGUAGE)
    private val correction = Regex("纠正一下[，,] *(.{2,12}?)(?:时|的时候)[，,]? *请?(.{2,12})")
    private val responses = mapOf(
        ReplyChoice.TABLE to Regex("(?:用|改用)表格(?:回答|回复|展示)"),
        ReplyChoice.LIST to Regex("(?:(?:用|改用)列表|分点)(?:回答|回复|展示)"),
        ReplyChoice.SHORT to Regex("(?:(?:回答|回复)(?:简短|简洁)(?:一)?点|简短回答|简洁回复)"),
        ReplyChoice.DETAILED to Regex("(?:(?:回答|回复)详细(?:一)?点|详细回答|详细回复)"),
        ReplyChoice.CHINESE to Regex("(?:用|改用)中文(?:回答|回复)"),
        ReplyChoice.ENGLISH to Regex("(?:用|改用)(?:英文|英语)(?:回答|回复)"),
    )

    fun parse(line: String): Lesson? {
        val (task, response) = correction.matchEntire(line)?.destructured ?: return null
        val scene = StyleScene.entries.singleOrNull { it.phrase.matches(task) } ?: return null
        val choice = responses.entries.singleOrNull { it.value.matches(response) }?.key ?: return null
        return Lesson(LessonKind.STYLE, scene.topic, choice.name)
    }

    fun choice(item: Lesson): ReplyChoice? {
        if (item.kind != LessonKind.STYLE || StyleScene.entries.none { it.topic == item.topic }) return null
        return responses.keys.singleOrNull { it.name == item.value }
    }
}

/** An exact, in-memory preview; not a policy, a vote for a tool, or a global setting. */
@ConsistentCopyVisibility
internal data class StyleSuggestion private constructor(
    val choice: ReplyChoice, val version: String, private val evidence: Set<LiveCorrection>,
) {
    val approvals get() = evidence.size
    val chats get() = evidence.map { it.source.sessionId }.distinct().size
    val scenes get() = StyleScene.entries.filter { scene -> evidence.any { it.item.topic == scene.topic } }

    companion object {
        fun extract(book: LessonBook, project: String, slot: ReplyKey, lookup: OrderLookup?): StyleSuggestion? {
            val version = book.version?.takeUnless { it.isBlank() } ?: return null
            if (slot !in ProjectStyle.slots) return null
            val rows = book.liveCorrections(project, LessonKind.STYLE, lookup) { ProjectStyle.choice(it)?.key == slot }
                ?: return null
            val choice = rows.map { ProjectStyle.choice(it.item) ?: return null }.distinct().singleOrNull() ?: return null
            // Three chats and three contexts counted separately are NOT enough. Require
            // three disjoint chat/context pairs; a copied catch-all chat cannot bridge them.
            val byChat = rows.groupBy { it.source.sessionId }
            val matched = mutableMapOf<String, String>()
            fun extend(chat: String, seen: MutableSet<String>): Boolean {
                for (row in byChat.getValue(chat)) {
                    val topic = row.item.topic
                    if (!seen.add(topic)) continue
                    val previous = matched[topic]
                    if (previous == null || extend(previous, seen)) {
                        matched[topic] = chat
                        return true
                    }
                }
                return false
            }
            for (chat in byChat.keys) {
                if (extend(chat, mutableSetOf()) && matched.size == 3) return StyleSuggestion(choice, version, rows.toSet())
            }
            return null
        }
    }
}

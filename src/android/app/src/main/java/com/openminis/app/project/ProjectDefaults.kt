package com.openminis.app.project

import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ModelGroup
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.provider.effectiveMaxThinkingLevel
import org.json.JSONObject

/**
 * [P-project-defaults] 项目默认模型 + 思考强度的纯逻辑。
 *
 * 两件事：
 *  1. 绑定 JSON 的读写 —— 和 `sessions.model_binding` **完全同格式**，
 *     ChatViewModel.restoreFromBinding 直接能吃，不需要第二套解析；
 *  2. 思考强度按模型上限 clamp —— 项目里选的档位可能比会话实际模型的
 *     上限高（比如项目配了 ULTRA，用户后来换了只到 HIGH 的模型），
 *     应用时必须收敛，不能把模型不支持的档位发出去。
 *
 * 纯 JVM（org.json 在 Android 和单测 classpath 上都有），不碰 Room/Context。
 */
object ProjectDefaults {

    /** 直接指向某个模型条目（entry 绑定）。 */
    fun entryBinding(entryId: String): String =
        JSONObject().put("type", "entry").put("entryId", entryId).toString()

    /** 指向一个模型分组（可带上次选中的成员）。 */
    fun groupBinding(groupId: String, lastEntryId: String? = null): String {
        val obj = JSONObject().put("type", "group").put("groupId", groupId)
        if (!lastEntryId.isNullOrBlank()) obj.put("lastEntryId", lastEntryId)
        return obj.toString()
    }

    /**
     * 解析绑定 JSON。非法/未知类型返回 null —— 项目设置里读到坏数据时
     * 界面应显示"未指定"，而不是崩掉整个项目列表。
     */
    fun parseBinding(bindingJson: String?): Binding? {
        if (bindingJson.isNullOrBlank()) return null
        return try {
            val obj = JSONObject(bindingJson)
            when (obj.optString("type")) {
                "group" -> {
                    val groupId = obj.optString("groupId").takeIf { it.isNotEmpty() } ?: return null
                    Binding.Group(groupId, obj.optString("lastEntryId").takeIf { it.isNotEmpty() })
                }
                "entry" -> {
                    val entryId = obj.optString("entryId").takeIf { it.isNotEmpty() } ?: return null
                    Binding.Entry(entryId)
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    sealed interface Binding {
        data class Group(val groupId: String, val lastEntryId: String? = null) : Binding
        data class Entry(val entryId: String) : Binding
    }

    /** Capture the actual selected member, including manual choices and group rotation. */
    fun currentBinding(groupId: String?, entryId: String?): String? = when {
        entryId == null -> null
        groupId != null -> groupBinding(groupId, entryId)
        else -> entryBinding(entryId)
    }

    /** A draft can already be on this group via the global default. Reusing it
     * must not advance a loadBalance cursor again. A pinned member still wins. */
    fun canReuseGroup(
        binding: Binding.Group,
        activeGroupId: String?,
        activeEntryId: String?,
        enabledMembers: List<ModelEntry>,
    ): Boolean = activeGroupId == binding.groupId && activeEntryId != null &&
        (binding.lastEntryId == null || binding.lastEntryId == activeEntryId) &&
        enabledMembers.any { it.id == activeEntryId }

    /** 项目里存的思考强度；未知值/空 = 不指定（null）。 */
    fun parseThinkingLevel(raw: String?): ThinkingLevel? {
        if (raw.isNullOrBlank()) return null
        return ThinkingLevel.parseOrNull(raw)
    }

    /** 把档位收敛到模型上限以内：OFF 永远合法，超了取上限。 */
    fun clamp(level: ThinkingLevel, ceiling: ThinkingLevel): ThinkingLevel =
        if (level == ThinkingLevel.OFF || level.rank <= ceiling.rank) level else ceiling

    /** 模型条目自己的思考上限（尊重条目上的 maxThinkingLevel 覆盖）。 */
    fun ceilingFor(entry: ModelEntry): ThinkingLevel = entry.effectiveMaxThinkingLevel

    /**
     * 分组的思考上限 = 成员里**最高**的那个（不是最低）。理由和
     * ModelGroupDetailScreen 一样：弱成员不该把强成员的档位一起拉低，
     * 发送时 provider 层还会按实际模型再 clamp 一次。
     */
    fun ceilingFor(group: ModelGroup, entries: List<ModelEntry>): ThinkingLevel =
        group.memberEntryIds
            .mapNotNull { id -> entries.find { it.id == id }?.effectiveMaxThinkingLevel }
            // OFF is a known ceiling. Only a group with no resolved members is unknown.
            .maxByOrNull { it.rank }
            ?: ThinkingLevel.MAX

    /**
     * 一个绑定对应模型的上限。绑定为空 / 找不到目标 → MAX（不额外限制，
     * 界面仍能把全部档位摆出来让用户选）。
     */
    fun ceilingForBinding(
        binding: Binding?,
        entries: List<ModelEntry>,
        groups: List<ModelGroup>,
    ): ThinkingLevel = when (binding) {
        is Binding.Entry -> entries.find { it.id == binding.entryId }?.effectiveMaxThinkingLevel
            ?: ThinkingLevel.MAX
        is Binding.Group -> groups.find { it.id == binding.groupId }?.let { ceilingFor(it, entries) }
            ?: ThinkingLevel.MAX
        null -> ThinkingLevel.MAX
    }

    /** 项目设置里可选的档位：OFF + 到 ceiling 为止的每一档。 */
    fun selectableLevels(ceiling: ThinkingLevel): List<ThinkingLevel> =
        ThinkingLevel.entries.filter { it == ThinkingLevel.OFF || it.rank <= ceiling.rank }
}

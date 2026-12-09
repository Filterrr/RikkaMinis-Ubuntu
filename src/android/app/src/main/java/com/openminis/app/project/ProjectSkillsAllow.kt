package com.openminis.app.project

/**
 * [P2-project-space-fix] 项目的 Skills 白名单 —— 纯逻辑，可单测。
 *
 * 语义：`skills_allow_json` 为 **null** = 不限（沿用全局/会话开关）；
 * 非 null（哪怕是空数组）= **只有**列表里的 skill 可用。
 *
 * 为什么空数组要等于"一个都不许"而不是"不限"：用户把项目里所有 skill 都
 * 取消勾选，意图是"这个项目里别用 skill"，把它解释成"不限"等于把用户的
 * 收紧操作变成放开。安全相关的默认值必须偏保守。
 */
object ProjectSkillsAllow {

    /**
     * 解析白名单。返回 null 表示"不限"；返回空集合表示"一个都不许"。
     *
     * 解析失败（坏 JSON / 类型不对）也返回 null —— 但调用方要能区分：
     * 用 [isMalformed] 单独判断，坏数据不该静默变成"不限"。
     */
    fun parse(raw: String?): Set<String>? {
        if (raw == null) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val arr = org.json.JSONArray(trimmed)
            val out = LinkedHashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                val id = arr.optString(i, "").trim()
                if (id.isNotEmpty()) out += id
            }
            out
        } catch (e: Exception) {
            null
        }
    }

    /** 坏数据（不是合法 JSON 数组）返回 true —— 调用方应显式报错而不是当"不限"。 */
    fun isMalformed(raw: String?): Boolean {
        if (raw == null) return false
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        return try {
            org.json.JSONArray(trimmed)
            false
        } catch (e: Exception) {
            true
        }
    }

    /** 这个 skill 在这个项目里能不能用。白名单为 null = 不限。 */
    fun allows(allow: Set<String>?, skillId: String): Boolean =
        allow == null || skillId in allow

    /** 序列化；空集合写成 `[]`（= 一个都不许），null 原样保留（= 不限）。 */
    fun encode(allow: Set<String>?): String? {
        if (allow == null) return null
        return org.json.JSONArray(allow.toList()).toString()
    }
}

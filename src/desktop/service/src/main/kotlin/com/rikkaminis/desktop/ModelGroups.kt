package com.rikkaminis.desktop

import com.openminis.app.data.model.ThinkingLevel
import com.openminis.core.GroupRouting
import kotlinx.serialization.json.*

/** Only configuration belongs in a group. Never store credentials or headers here. */
object ModelGroups {
    const val MAX_MEMBERS = 64
    private val fields = setOf("id", "createdAt", "name", "description", "enabled", "memberModelIds", "strategy", "fallbackStrategy",
        "defaultModelId", "agentModelId", "subAgentModelId", "memberCosts", "defaultThinkingLevel", "contextLimitTokens", "lastContextLimitTokens")
    private val strings = setOf("id", "name", "description", "defaultModelId", "agentModelId", "subAgentModelId")

    fun normalize(value: JsonObject): JsonObject {
        requireApi(value.keys.all { it in fields }, "Unsupported model group field")
        strings.filter { it in value }.forEach { key ->
            val v = value[key]
            requireApi(v is JsonPrimitive && v.isString && v.content.length <= 4096, "Invalid model group string")
        }
        requireApi(value.s("name").isNotBlank(), "Model group name is required")
        if ("enabled" in value) {
            val v = value["enabled"]
            requireApi(v is JsonPrimitive && !v.isString && v.booleanOrNull != null, "Invalid group enabled flag")
        }
        val strategy = value.s("strategy", "fallback")
        val fallback = value.s("fallbackStrategy", "default")
        requireApi(GroupRouting.Strategy.parse(strategy) != null, "Unsupported model group strategy")
        requireApi(fallback in setOf("default", "always"), "Unsupported group fallback strategy")
        val members = if ("memberModelIds" in value) {
            (value["memberModelIds"] as? JsonArray ?: throw ApiError(400, "Group members must be an array")).map {
                requireApi(it is JsonPrimitive && it.isString, "Group member must be a model reference")
                it.jsonPrimitive.content.also(::concrete)
            }
        } else value.s("defaultModelId").takeIf { it.isNotBlank() }?.also(::concrete)?.let(::listOf).orEmpty()
        requireApi(members.size <= MAX_MEMBERS && members.distinct().size == members.size, "Group members must be unique (maximum 64)")
        for (field in listOf("defaultModelId", "agentModelId", "subAgentModelId")) value.s(field).takeIf { it.isNotBlank() }?.let(::concrete)
        if ("memberCosts" in value) {
            val costs = value["memberCosts"] as? JsonObject ?: throw ApiError(400, "Invalid member costs")
            requireApi(costs.size <= MAX_MEMBERS, "Too many member costs")
            costs.forEach { (key, cost) ->
                concrete(key)
                requireApi(key in members && cost is JsonPrimitive && !cost.isString && cost.intOrNull in 0..1_000_000, "Invalid member cost")
            }
        }
        value["defaultThinkingLevel"]?.takeIf { it !is JsonNull }?.let {
            requireApi(it is JsonPrimitive && it.isString && ThinkingLevel.parseOrNull(it.content) != null, "Invalid group thinking level")
        }
        for (field in listOf("contextLimitTokens", "lastContextLimitTokens")) value[field]?.takeIf { it !is JsonNull }?.let {
            requireApi(it is JsonPrimitive && !it.isString && it.intOrNull in 1..100_000_000, "Invalid group context limit")
        }
        if ("createdAt" in value) requireApi(value["createdAt"] is JsonPrimitive && value["createdAt"]!!.jsonPrimitive.longOrNull?.let { it >= 0 } == true, "Invalid group creation time")
        return value.patch(obj("memberModelIds" to JsonArray(members.map(::str)), "strategy" to str(strategy),
            "fallbackStrategy" to str(fallback), "enabled" to bool(value.b("enabled", true))))
    }

    private fun concrete(value: String) {
        requireApi(value.isNotBlank() && value.length <= 4096 && !value.startsWith("group:") && value.none { it.isISOControl() }, "Group member must be a concrete model reference")
    }

    /** Legacy unknown fields are never returned to the renderer or exported. Invalid routing stays visibly unconfigured. */
    fun public(value: JsonObject): JsonObject {
        val clean = JsonObject(value.filterKeys { it in fields })
        return runCatching { normalize(clean) }.getOrElse {
            obj("id" to str(value.s("id")), "name" to str(value.s("name", "Unconfigured group")),
                "description" to str("Invalid legacy configuration; edit this group before use"),
                "memberModelIds" to JsonArray(emptyList()), "strategy" to str("fallback"), "fallbackStrategy" to str("default"), "enabled" to bool(false))
        }
    }
}

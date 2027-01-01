package com.openminis.core

/** Pure ordering shared by Android's health-aware router and the desktop adapter. */
object GroupRouting {
    enum class Strategy {
        FALLBACK, LOAD_BALANCE, CHEAPEST_FIRST;
        companion object {
            fun parse(value: String): Strategy? = when (value) {
                "fallback" -> FALLBACK
                "loadBalance" -> LOAD_BALANCE
                "cheapestFirst" -> CHEAPEST_FIRST
                else -> null
            }
        }
    }
    data class Member(val id: String, val costTier: Int? = null)

    /** Callers filter disabled/uncredentialed/cooling members before selection. */
    fun select(strategy: Strategy, members: List<Member>, preferredId: String? = null, stickyId: String? = null): String? {
        if (members.isEmpty()) return null
        if (preferredId != null) return members.firstOrNull { it.id == preferredId }?.id ?: members.first().id
        return when (strategy) {
            Strategy.CHEAPEST_FIRST -> members.minByOrNull { it.costTier ?: Int.MAX_VALUE }!!.id
            Strategy.LOAD_BALANCE -> members[(members.indexOfFirst { it.id == stickyId } + 1) % members.size].id
            Strategy.FALLBACK -> members.first().id
        }
    }

    /** Anchor by actual entry identity, never just the upstream model name. */
    fun fallbackOrder(
        strategy: Strategy,
        memberIds: List<String>,
        activeId: String?,
        primaryModelId: String,
        modelIdOf: (String) -> String?,
        costTierOf: (String) -> Int? = { null },
    ): List<String> {
        if (strategy == Strategy.CHEAPEST_FIRST) return memberIds.filter { it != activeId }.sortedBy { costTierOf(it) ?: Int.MAX_VALUE }
        val index = if (activeId != null && activeId in memberIds) memberIds.indexOf(activeId)
            else memberIds.indexOfFirst { modelIdOf(it) == primaryModelId }
        return (1 until memberIds.size).map { offset -> memberIds[if (index >= 0) (index + offset) % memberIds.size else offset] }
    }
}

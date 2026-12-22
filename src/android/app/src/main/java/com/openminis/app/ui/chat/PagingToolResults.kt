package com.openminis.app.ui.chat

/**
 * Carries tool results across UI page boundaries. A result-only user row has no
 * bubble, so it can be parsed before the older assistant tool-use row exists in
 * the loaded window. Keep only results that have not met their tool use yet.
 */
internal class PagingToolResults<T : Any> {
    private val pending = LinkedHashMap<String, T>()

    /** Return only results matching tool uses in this page; cache newer orphans. */
    @Synchronized
    fun resolvePage(results: Map<String, T>, toolUseIds: Set<String>): Map<String, T> {
        val resolved = LinkedHashMap<String, T>()
        for (id in toolUseIds) {
            pending[id]?.let { resolved[id] = it }
            results[id]?.let { resolved[id] = it }
        }
        pending.keys.removeAll(toolUseIds)
        for ((id, result) in results) {
            if (id !in toolUseIds) pending[id] = result
        }
        return resolved
    }

    @Synchronized
    fun clear() = pending.clear()
}

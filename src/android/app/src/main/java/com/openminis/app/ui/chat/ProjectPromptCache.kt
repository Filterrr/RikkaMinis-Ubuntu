package com.openminis.app.ui.chat

/**
 * Cache the stable run prompt without freezing its project for the whole run.
 * Null is a real key (unbound), not an uninitialized-cache sentinel. A caller
 * supplies the exact project snapshot it also passes to its prompt builder.
 */
internal class ProjectPromptCache {
    private data class Key(val projectFragment: String?, val memoryOn: Boolean, val planMode: Boolean, val epoch: Long)
    private var key: Key? = null
    private var prompt: String? = null

    fun current(fragment: String?, memoryOn: Boolean = true, planMode: Boolean = false, epoch: Long = 0, build: () -> String?): String? {
        val nextKey = Key(fragment, memoryOn, planMode, epoch)
        if (key != nextKey) {
            // Do not publish the new key if construction throws; the next
            // attempt must retry instead of returning a stale cached prompt.
            val rebuilt = build()
            prompt = rebuilt
            key = nextKey
        }
        return prompt
    }
}

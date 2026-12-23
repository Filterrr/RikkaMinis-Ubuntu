package com.openminis.app.ui.chat

/**
 * Cache the stable run prompt without freezing its project for the whole run.
 * Null is a real key (unbound), not an uninitialized-cache sentinel. A caller
 * supplies the exact project snapshot it also passes to its prompt builder.
 */
internal class ProjectPromptCache {
    private var initialized = false
    private var projectFragment: String? = null
    private var prompt: String? = null

    fun current(fragment: String?, build: () -> String?): String? {
        if (!initialized || projectFragment != fragment) {
            // Do not publish the new key if construction throws; the next
            // attempt must retry instead of returning a stale cached prompt.
            val rebuilt = build()
            prompt = rebuilt
            projectFragment = fragment
            initialized = true
        }
        return prompt
    }
}

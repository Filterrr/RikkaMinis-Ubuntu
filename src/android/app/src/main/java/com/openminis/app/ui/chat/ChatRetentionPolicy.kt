package com.openminis.app.ui.chat

/**
 * A cache limit is not permission to throw away user input or cancel a write.
 * Dirty/busy chats may temporarily take the cache above its soft LRU limit;
 * the next sweep can reclaim them after their state has been sent/cleared.
 * Kept separate from hasActiveWriters: a staged attachment must prevent cache
 * eviction, but must not pretend a model/tool is currently mutating files.
 */
internal object ChatRetentionPolicy {
    fun shouldRetain(
        hasActiveWriters: Boolean,
        composerText: String,
        hasAttachments: Boolean,
        titleGenerationInFlight: Boolean,
        persistenceInFlight: Boolean,
    ): Boolean = hasActiveWriters || composerText.isNotEmpty() || hasAttachments ||
        titleGenerationInFlight || persistenceInFlight
}

package com.openminis.app.ui.chat

import android.util.Log
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner

/**
 * Process-level cache of ChatViewModels keyed by sessionId. Mirrors iOS
 * `ViewModelCache` — a session's agent loop keeps running even if the user
 * leaves the chat screen, and the row in the sessions list shows a spinning
 * indicator while streaming is in flight.
 *
 * Without this, scoping the ChatViewModel to a NavBackStackEntry means
 * `popBackStack()` would cancel `viewModelScope` and kill the streaming job.
 */
object ChatViewModelStore {

    private const val TAG = "ChatVMStore"

    /**
     * [perf/runtime-memory-optimizations] Upper bound on cached session VMs.
     * Without a cap every session the user ever opens keeps its UI window,
     * agentHistory and other per-VM state alive for the process lifetime.
     * The least-recently-used INACTIVE store is evicted beyond this bound;
     * stores with active work (streaming / tool / compact / sub-agent) are
     * never evicted — they are re-checked on subsequent eviction attempts.
     */
    internal const val MAX_CACHED_STORES: Int = 6

    /**
     * Per-session busy checks registered by each live ChatViewModel in its
     * init and removed in onCleared. Survives ChatScreen disposal on purpose:
     * a streaming turn keeps running after the user leaves the chat, so its
     * VM must stay protected from LRU eviction.
     */
    private val activeWorkChecks = HashMap<String, () -> Boolean>()

    /** Registered by ChatViewModel.init; removed in onCleared. */
    @Synchronized
    internal fun registerActiveWorkCheck(sessionId: String, check: () -> Boolean) {
        activeWorkChecks[sessionId] = check
    }

    @Synchronized
    internal fun unregisterActiveWorkCheck(sessionId: String) {
        activeWorkChecks.remove(sessionId)
    }

    /**
     * Predicate consulted by eviction: true when the session's VM has
     * background work that must survive (streaming / tools / sub-agents).
     * Tests can replace it for determinism.
     */
    @Volatile
    internal var hasActiveWorkProvider: (String) -> Boolean = { key ->
        val snapshot = synchronized(activeWorkChecks) { activeWorkChecks.toMap() }
        val direct = snapshot[key]
        if (direct != null) direct() else {
            snapshot.entries
                .firstOrNull { resolveKey(it.key) == key }
                ?.value?.invoke() ?: false
        }
    }

    /**
     * One ViewModelStore per canonical sessionId. Each store contains at most
     * one ChatViewModel (the one created by our factory). When we want to drop
     * a session's VM, we call `clear()` on its store which triggers
     * `onCleared`.
     */
    private val stores = object : LinkedHashMap<String, ViewModelStore>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ViewModelStore>): Boolean = false
    }

    /**
     * Draft → canonical mapping. When a draft ("__new__...") session is
     * persisted, we add `draftKey -> realId` here so lookups via the old key
     * (from a ChatScreen whose `sessionId` parameter is still the draft)
     * continue to hit the same live store.
     */
    private val aliases = mutableMapOf<String, String>()

    private fun resolveKey(sessionId: String): String =
        aliases[sessionId] ?: sessionId

    @Synchronized
    fun ownerFor(sessionId: String): ViewModelStoreOwner {
        val key = resolveKey(sessionId)
        val store = stores.getOrPut(key) {
            Log.d(TAG, "allocate store for $key (total=${stores.size + 1})")
            ViewModelStore()
        }
        // Access-order refresh: getOrPut on a LinkedHashMap(accessOrder=true)
        // already touches existing entries via get(); keep explicit for clarity.
        stores[key] = store
        return object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = store
        }
    }

    /**
     * Evict least-recently-used stores beyond [MAX_CACHED_STORES]. Skips the
     * foregrounded session and any store whose VM still has active work
     * ([hasActiveWorkProvider]). Returns the number evicted.
     *
     * Runs in two passes: first stores with no live VM (no registered busy
     * check — pure cache entries), then idle VMs. Busy VMs are always kept.
     * Aliases are only dropped when they belong to the evicted store.
     */
    @Synchronized
    internal fun evictInactiveStores(maxRetained: Int = MAX_CACHED_STORES): Int {
        if (stores.size <= maxRetained) return 0
        var evicted = 0
        val protected = HashSet<String>()
        activeSessionIdInternal?.let { protected.add(resolveKey(it)) }
        // Pass 1: entries with no registered VM (empty stores) are free to go.
        // Pass 2: idle VMs (registered check returns false).
        for (pass in 0..1) {
            val iterator = stores.entries.iterator()
            while (stores.size > maxRetained && iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key in protected) continue
                val hasCheck = synchronized(activeWorkChecks) {
                    activeWorkChecks.containsKey(entry.key) ||
                        activeWorkChecks.keys.any { resolveKey(it) == entry.key }
                }
                if (pass == 0 && hasCheck) continue
                if (pass == 1 && !hasCheck) continue
                // Only ask the VM when a check exists; empty stores have no
                // busy state. hasActiveWorkProvider is a test seam that can
                // still force a deterministic verdict.
                val busy = if (hasCheck) {
                    runCatching { hasActiveWorkProvider(entry.key) }.getOrDefault(true)
                } else {
                    runCatching { hasActiveWorkProvider(entry.key) }.getOrDefault(false)
                }
                if (busy) continue
                iterator.remove()
                // Drop draft aliases pointing at the evicted store only.
                aliases.entries.removeAll { it.value == entry.key }
                runCatching { entry.value.clear() }
                evicted++
                Log.d(TAG, "evict store ${entry.key} (remaining=${stores.size})")
            }
        }
        return evicted
    }

    /**
     * Drop the cached VM for this session (cancels `viewModelScope`, triggers
     * `ChatViewModel.onCleared`). Call when the session is deleted. Also
     * clears any draft alias pointing at this canonical id.
     */
    @Synchronized
    fun release(sessionId: String) {
        val key = resolveKey(sessionId)
        aliases.entries.removeAll { it.value == key }
        stores.remove(key)?.let {
            it.clear()
            Log.d(TAG, "release store for $key (remaining=${stores.size})")
        }
    }

    /**
     * Mark `fromSessionId` (a draft key) as an alias for `toSessionId` (the
     * real, persisted id). The live store stays under the real id; future
     * `ownerFor(draftKey)` lookups resolve to the same store so a ChatScreen
     * still rendering with the draft route continues to see the running VM.
     */
    /**
     * T311: id of the chat the user has on screen right now. Set by
     * `ChatScreen`'s lifecycle hook on enter, cleared on dispose.
     * `minis-config session.*` reads this so reads/writes target the
     * "current session" the same way iOS `AIChatViewModel.activeSessionId`
     * does. `null` = no chat is foregrounded → reads return empty / writes
     * throw `No active session`. Resolves through `aliases` so a draft id
     * still maps to the persisted row.
     */
    @Volatile
    private var activeSessionIdInternal: String? = null

    val activeSessionId: String?
        get() = activeSessionIdInternal?.let { resolveKey(it) }

    @Synchronized
    fun setActiveSession(sessionId: String?) {
        activeSessionIdInternal = sessionId
        // [perf/runtime-memory-optimizations] When a chat screen becomes
        // foreground, opportunistically trim inactive cached VMs beyond the
        // LRU bound. Safe: active-work sessions are protected inside.
        if (sessionId != null) evictInactiveStores()
    }

    /**
     * [T-empty-session-residue] Every session id that still has a live VM,
     * plus the foregrounded one and any draft aliases pointing at them.
     *
     * Used by the startup empty-session sweep as an exclusion list. A cached
     * store means the agent loop may still be running (streaming survives
     * leaving the chat screen by design), so those rows must never be swept
     * even while they momentarily have zero messages.
     */
    @Synchronized
    fun activeSessionIds(): List<String> =
        (stores.keys + aliases.keys + aliases.values + listOfNotNull(activeSessionIdInternal))
            .toList()

    @Synchronized
    fun rename(fromSessionId: String, toSessionId: String) {
        if (fromSessionId == toSessionId) return
        val store = stores.remove(fromSessionId)
        if (store != null) {
            stores[toSessionId] = store
        }
        aliases[fromSessionId] = toSessionId
        Log.d(TAG, "rename store $fromSessionId -> $toSessionId (alias kept)")
    }

    /**
     * One-shot stash for the "Move to…" capsule flow. The source session
     * writes (inputText + attachments) here, navigates to the target,
     * and the target's ChatScreen drains it via [consumePendingTransfer].
     * Mirrors iOS `ViewModelCache.pendingTransfer`. Volatile + simple
     * read/write — only ever touched from the main thread.
     */
    data class PendingTransfer(
        val inputText: String,
        val attachments: List<InputAttachment>,
    )

    @Volatile
    private var pendingTransfer: PendingTransfer? = null

    fun stashPendingTransfer(transfer: PendingTransfer) {
        pendingTransfer = transfer
        Log.d(TAG, "stashPendingTransfer: text=${transfer.inputText.length}ch attachments=${transfer.attachments.size}")
    }

    /** Drain the pending-transfer slot exactly once. */
    fun consumePendingTransfer(): PendingTransfer? {
        val t = pendingTransfer
        pendingTransfer = null
        if (t != null) Log.d(TAG, "consumePendingTransfer: text=${t.inputText.length}ch attachments=${t.attachments.size}")
        return t
    }
}

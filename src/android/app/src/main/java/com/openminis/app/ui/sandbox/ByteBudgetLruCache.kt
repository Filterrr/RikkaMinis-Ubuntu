package com.openminis.app.ui.sandbox

/**
 * Tiny access-ordered LRU keyed by an identity key, bounded by a byte budget.
 *
 * PDF preview pages are multi-megabyte bitmaps: a plain list of every rendered
 * page (the old PdfPreview implementation) grows linearly with document length.
 * This cache keeps only the newest pages that fit under [maxBytes]; evicted
 * values are simply dropped so the GC can reclaim them once Compose stops
 * drawing them (no eager recycle() that could race a frame still referencing a
 * bitmap).
 */
internal class ByteBudgetLruCache<K : Any, V : Any>(
    private val maxBytes: Long,
    private val sizeOf: (V) -> Long,
) {
    init {
        require(maxBytes > 0L) { "maxBytes must be positive" }
    }

    private val entries = object : LinkedHashMap<K, V>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean {
            return totalBytes > maxBytes
        }
    }

    /** Running sum of [sizeOf] over all live entries. */
    var totalBytes: Long = 0L
        private set

    val size: Int
        get() = synchronized(entries) { entries.size }

    @Synchronized
    fun get(key: K): V? = entries[key]

    @Synchronized
    fun put(key: K, value: V) {
        val previous = entries.put(key, value)
        if (previous != null) totalBytes -= sizeOf(previous)
        totalBytes += sizeOf(value)
        // removeEldestEntry evicts while over budget, but it runs *before*
        // the new entry is visible to it in some LinkedHashMap implementations;
        // trim explicitly here so the post-condition is always totalBytes <= maxBytes.
        val it = entries.entries.iterator()
        while (totalBytes > maxBytes && it.hasNext()) {
            val eldest = it.next()
            totalBytes -= sizeOf(eldest.value)
            it.remove()
        }
    }

    @Synchronized
    fun remove(key: K): V? {
        val removed = entries.remove(key) ?: return null
        totalBytes -= sizeOf(removed)
        return removed
    }

    @Synchronized
    fun clear() {
        entries.clear()
        totalBytes = 0L
    }
}

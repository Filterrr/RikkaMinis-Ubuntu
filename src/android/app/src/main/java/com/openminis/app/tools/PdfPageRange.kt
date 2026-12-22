package com.openminis.app.tools

/** Pure JVM page-range parser shared by pdf_extract and its regression tests. */
internal object PdfPageRange {
    /** Parse '3', '1-5', '1,3,5' into sorted 1-based page numbers. */
    fun parse(spec: String?, pageCount: Int): List<Int>? {
        if (spec.isNullOrBlank()) return null
        if (pageCount <= 0) return emptyList()
        val out = LinkedHashSet<Int>()
        for (part in spec.split(',')) {
            val token = part.trim()
            if (token.isEmpty()) continue
            val dash = token.indexOf('-')
            if (dash > 0) {
                val first = token.substring(0, dash).trim().toIntOrNull() ?: continue
                val last = token.substring(dash + 1).trim().toIntOrNull() ?: continue
                // Clamp endpoints before walking: 1-2147483647 on a one-page
                // document must be O(1), not a multi-billion-step loop.
                val low = maxOf(1, minOf(first, last))
                val high = minOf(pageCount, maxOf(first, last))
                if (low <= high) for (page in low..high) out.add(page)
            } else {
                token.toIntOrNull()?.let { if (it in 1..pageCount) out.add(it) }
            }
        }
        return out.sorted()
    }
}

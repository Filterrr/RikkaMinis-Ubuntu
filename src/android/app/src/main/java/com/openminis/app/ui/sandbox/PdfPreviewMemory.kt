package com.openminis.app.ui.sandbox

/**
 * Pure sizing helpers for the paged PDF preview.
 *
 * Why this exists: PdfPreview used to render up to 50 pages eagerly into one
 * List<Bitmap> at 1600px width ARGB_8888. A portrait page is ~1600x2260 px
 * (~14 MiB), so a 50-page document pinned ~700 MiB before the LazyColumn even
 * started drawing. The viewer now renders pages on demand around the visible
 * item and keeps a byte-budgeted LRU (see ByteBudgetLruCache) whose default
 * cap is 64 MiB — the constants here are shared by the viewer and its JVM
 * tests so the budget can never silently drift back to "every page forever".
 */
object PdfPreviewMemory {
    /** Longest edge (px) of the page bitmap decoded for the on-screen preview. */
    const val PAGE_MAX_EDGE_PX = 1600

    /**
     * Upper bound on the aggregate bitmap memory kept by the preview.
     * 64 MiB holds ~4-5 full-size portrait pages, enough to cover the
     * viewport plus prefetch neighbours on a phone-sized screen.
     */
    const val PAGE_CACHE_BUDGET_BYTES = 64L * 1024L * 1024L

    /** Minimum pixel dimension so a malformed PDF page cannot yield a 0-px bitmap. */
    const val PAGE_MIN_EDGE_PX = 64

    /** Compose aspectRatio expects width / height, including for unknown portrait pages. */
    fun placeholderAspectRatio(widthPx: Int?, heightPx: Int?): Float =
        if (widthPx != null && heightPx != null && widthPx > 0 && heightPx > 0) {
            widthPx.toFloat() / heightPx
        } else {
            1f / 1.414f
        }

    /**
     * Target page size preserving the page's aspect ratio, longest edge at
     * most [maxEdge]. Pure so it can be unit-tested without android.graphics.
     */
    fun pageSize(pageWidthPx: Int, pageHeightPx: Int, maxEdge: Int = PAGE_MAX_EDGE_PX): Pair<Int, Int> {
        if (pageWidthPx <= 0 || pageHeightPx <= 0) return 1 to 1
        val longest = maxOf(pageWidthPx, pageHeightPx)
        val scale = if (longest > maxEdge) maxEdge.toFloat() / longest else 1f
        val w = (pageWidthPx * scale).toInt().coerceIn(1, maxEdge)
        val h = (pageHeightPx * scale).toInt().coerceIn(1, maxEdge)
        return w to h
    }

    /** Byte size of an ARGB_8888 bitmap of the given dimensions. */
    fun bitmapBytes(width: Int, height: Int): Long =
        width.toLong() * height.toLong() * 4L
}

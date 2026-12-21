package com.openminis.app.ui.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPreviewMemoryTest {

    @Test
    fun `portrait page keeps aspect and caps longest edge`() {
        val (w, h) = PdfPreviewMemory.pageSize(2384, 3370)
        assertEquals(PdfPreviewMemory.PAGE_MAX_EDGE_PX, h)
        assertTrue(w in 1120..1140)
    }

    @Test
    fun `small page is not upscaled`() {
        assertEquals(300 to 400, PdfPreviewMemory.pageSize(300, 400))
    }

    @Test
    fun `bitmap byte accounting is width times height times four`() {
        assertEquals(1600L * 2260L * 4L, PdfPreviewMemory.bitmapBytes(1600, 2260))
    }

    @Test
    fun `byte budget lru evicts least recently used entries`() {
        val cache = ByteBudgetLruCache<Int, String>(maxBytes = 10, sizeOf = { it.length.toLong() })
        cache.put(1, "aaaa")
        cache.put(2, "bbbb")
        // touch 1 so 2 becomes the LRU entry
        assertEquals("aaaa", cache.get(1))
        cache.put(3, "cccc")
        assertTrue(cache.size <= 2)
        assertNull(cache.get(2))
        assertEquals("aaaa", cache.get(1))
        assertTrue(cache.totalBytes <= 10)
    }
}

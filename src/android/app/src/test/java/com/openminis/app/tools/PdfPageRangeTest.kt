package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfPageRangeTest {
    @Test
    fun `range clamps before enumerating document pages`() {
        assertEquals(listOf(1), PdfPageRange.parse("1-2147483647", 1))
        assertEquals(listOf(1, 2, 3, 4), PdfPageRange.parse("1-4", 5))
        assertEquals(listOf(1, 2), PdfPageRange.parse("2-1", 2))
        assertEquals(emptyList<Int>(), PdfPageRange.parse("-1-4", 5))
    }

    @Test
    fun `ranges deduplicate and sort while ignoring invalid parts`() {
        assertEquals(listOf(1, 2, 3, 5), PdfPageRange.parse("5,3-1,invalid,99", 5))
    }

    @Test
    fun `blank means all pages and empty document has no matches`() {
        assertEquals(null, PdfPageRange.parse(" ", 3))
        assertEquals(emptyList<Int>(), PdfPageRange.parse("1-9", 0))
    }
}

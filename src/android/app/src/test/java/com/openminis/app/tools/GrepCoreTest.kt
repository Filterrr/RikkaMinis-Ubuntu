package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrepCoreTest {

    @Test
    fun `invalid regex returns null instead of throwing`() {
        assertNull(GrepCore.compile("([unclosed"))
        assertNotNull(GrepCore.compile("fun\\s+\\w+"))
    }

    @Test
    fun `scan returns line numbers and text`() {
        val p = GrepCore.compile("TODO")!!
        val (matches, capped) = GrepCore.scan("a\n// TODO fix\nb\nTODO again", p, 10)
        assertEquals(listOf("2: // TODO fix", "4: TODO again"), matches)
        assertFalse(capped)
    }

    @Test
    fun `scan stops at maxMatches and reports cap`() {
        val p = GrepCore.compile("x")!!
        val (matches, capped) = GrepCore.scan("x\nx\nx\nx", p, 2)
        assertEquals(2, matches.size)
        assertTrue(capped)
    }

    @Test
    fun `case-insensitive option`() {
        val p = GrepCore.compile("todo", caseSensitive = false)!!
        val (matches, _) = GrepCore.scan("// TODO", p, 10)
        assertEquals(1, matches.size)
        val strict = GrepCore.compile("todo", caseSensitive = true)!!
        assertTrue(GrepCore.scan("// TODO", strict, 10).first.isEmpty())
    }

    @Test
    fun `context lines use dash markers around the match`() {
        val p = GrepCore.compile("needle")!!
        val (matches, _) = GrepCore.scan("a\nb\nneedle\nd", p, 10, contextLines = 1)
        assertEquals(listOf("2- b", "3: needle", "4- d"), matches)
    }

    @Test
    fun `binary sniff detects nul bytes`() {
        assertTrue(GrepCore.looksBinary(byteArrayOf(1, 2, 0, 3)))
        assertFalse(GrepCore.looksBinary("hello".toByteArray()))
    }
}

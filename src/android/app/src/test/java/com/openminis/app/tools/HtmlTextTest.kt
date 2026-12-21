package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlTextTest {

    @Test
    fun `strips tags and scripts`() {
        val html = "<html><head><title>Hi</title><style>body{color:red}</style></head>" +
            "<body><h1>Title</h1><p>Hello <b>world</b></p><script>alert(1)</script></body></html>"
        val text = HtmlText.strip(html)
        assertTrue(text.contains("Title"))
        assertTrue(text.contains("Hello world"))
        assertFalse(text.contains("alert"))
        assertFalse(text.contains("color:red"))
        assertEquals("Hi", HtmlText.title(html))
    }

    @Test
    fun `decodes entities`() {
        assertEquals("a & b < c", HtmlText.decodeEntities("a &amp; b &lt; c"))
        assertEquals("it's", HtmlText.decodeEntities("it&#39;s"))
        assertEquals("—", HtmlText.decodeEntities("&mdash;"))
    }

    @Test
    fun `block elements become newlines and whitespace collapses`() {
        val text = HtmlText.strip("<div>one</div><div>two   three</div><br>four")
        val lines = text.lines().filter { it.isNotBlank() }
        assertEquals(listOf("one", "two three", "four"), lines)
    }
}

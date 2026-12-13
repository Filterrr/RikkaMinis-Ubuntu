package com.openminis.app.artifacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [P0-artifacts] 行级 diff 与编码保留。
 *
 * BOM/CRLF 这类东西丢一次就是整个文件被工具链当成"全行修改"，用户看到
 * 的 diff 会是满屏红绿。必须在字节层还原。
 */
class VersionDiffTest {

    private fun sha(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    @Test
    fun `line diff reports additions and deletions`() {
        val before = "a\nb\nc\n".toByteArray()
        val after = "a\nB\nc\nd\n".toByteArray()
        val result = VersionDiff.diff(before, after)
        assertFalse(result.binary)
        assertFalse(result.truncated)
        // LCS 只认 a/c 两行；b→B 是 1 删 1 增，末尾多一个 d 是 1 增。
        assertEquals(2, result.added)
        assertEquals(1, result.deleted)
        assertTrue(result.hasChanges)
    }

    @Test
    fun `identical content yields no changes`() {
        val bytes = "same\n".toByteArray()
        val result = VersionDiff.diff(bytes, bytes)
        assertFalse(result.hasChanges)
    }

    @Test
    fun `binary content only compares size and hash`() {
        val before = byteArrayOf(0, 1, 2, 3)
        val after = byteArrayOf(0, 1, 2, 4)
        val result = VersionDiff.diff(before, after, sha(before), sha(after))
        assertTrue(result.binary)
        assertTrue(result.hasChanges)
        assertEquals(4L, result.beforeSize)
        assertEquals(4L, result.afterSize)
    }

    @Test
    fun `bom and crlf survive a text round trip`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val raw = bom + "a\r\nb\r\n".toByteArray(Charsets.UTF_8)
        val shape = VersionDiff.parseText(raw)!!
        assertTrue(shape.bom)
        assertTrue(shape.crlf)
        assertTrue(shape.endsWithNewline)
        val rendered = VersionDiff.renderText(shape, listOf("a", "b"))
        assertTrue(rendered.contentEquals(raw))
    }

    @Test
    fun `no trailing newline is preserved`() {
        val raw = "a\nb".toByteArray()
        val shape = VersionDiff.parseText(raw)!!
        assertFalse(shape.endsWithNewline)
        assertEquals("a\nb", String(VersionDiff.renderText(shape, listOf("a", "b"))))
    }

    @Test
    fun `bom without crlf keeps lf newlines`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val raw = bom + "x\ny\n".toByteArray(Charsets.UTF_8)
        val shape = VersionDiff.parseText(raw)!!
        assertTrue(shape.bom)
        assertFalse(shape.crlf)
        assertTrue(VersionDiff.renderText(shape, listOf("x", "y")).contentEquals(raw))
    }

    @Test
    fun `over-line-budget degrades to whole-file replacement`() {
        val before = (1..20).joinToString("\n").toByteArray()
        val after = (1..20).joinToString("\n").toByteArray() + "\n".toByteArray() + "x".toByteArray()
        val result = VersionDiff.diff(before, after, maxLines = 5)
        assertTrue(result.truncated)
        assertEquals(21, result.added)
        assertEquals(20, result.deleted)
        assertNotNull(result.note)
    }

    @Test
    fun `parseText rejects binary and empty input is empty text`() {
        assertNull(VersionDiff.parseText(byteArrayOf(0, 1)))
        val shape = VersionDiff.parseText(ByteArray(0))!!
        assertTrue(shape.lines.isEmpty())
        assertTrue(VersionDiff.renderText(shape, emptyList()).isEmpty())
    }

    // [P2-artifact-diff] 2001 字符之后的改动不能被"先截短再比较"吞掉。
    @Test
    fun `change past the display clip is still reported`() {
        val prefix = "a".repeat(2000)
        val before = (prefix + "X").toByteArray()
        val after = (prefix + "Y").toByteArray()
        val result = VersionDiff.diff(before, after)
        assertTrue(result.hasChanges)
        assertEquals(1, result.added)
        assertEquals(1, result.deleted)
        assertFalse(result.truncated)
    }

    @Test
    fun `identical long lines stay equal and display text is clipped`() {
        val line = "b".repeat(2000) + "Z"
        val result = VersionDiff.diff(line.toByteArray(), line.toByteArray(), maxLineChars = 2000)
        assertFalse(result.hasChanges)
        assertEquals(1, result.lines.size)
        assertEquals(2001, result.lines.single().text.length)
        assertTrue(result.lines.single().text.endsWith("…"))
    }
}

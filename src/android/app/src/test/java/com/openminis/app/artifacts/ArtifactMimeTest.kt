package com.openminis.app.artifacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [P0-artifacts] MIME/展示名 + 状态枚举解析。
 *
 * 枚举解析是"旧包读新数据不炸"的保险：未知值一律降级成最不可信的那档，
 * 绝不抛异常。
 */
class ArtifactMimeTest {

    @Test
    fun `mime inference by extension`() {
        assertEquals("text/markdown", ArtifactMime.fromName("a.md"))
        assertEquals("application/json", ArtifactMime.fromName("b.JSON"))
        assertEquals("text/x-kotlin", ArtifactMime.fromName("C.kt"))
        assertEquals("application/octet-stream", ArtifactMime.fromName("noext"))
        assertEquals("application/octet-stream", ArtifactMime.fromName("x."))
    }

    @Test
    fun `textual mime classification`() {
        assertTrue(ArtifactMime.isTextual("text/markdown"))
        assertTrue(ArtifactMime.isTextual("application/json"))
        assertFalse(ArtifactMime.isTextual("application/pdf"))
        assertFalse(ArtifactMime.isTextual(null))
    }

    @Test
    fun `display name splits on slash and clips`() {
        assertEquals("c.md", ArtifactNames.displayName("a/b/c.md"))
        assertEquals("c.md", ArtifactNames.displayName("c.md"))
        val clipped = ArtifactNames.clipDisplayName("x".repeat(100), maxChars = 10)
        assertTrue(clipped.endsWith("…"))
        assertEquals(10, clipped.length)
    }

    @Test
    fun `unknown persisted enum values degrade instead of throwing`() {
        assertEquals(ArtifactState.VERIFIED, ArtifactState.fromWire("verified"))
        assertEquals(ArtifactState.UNVERIFIED, ArtifactState.fromWire("garbage"))
        assertEquals(ArtifactState.UNVERIFIED, ArtifactState.fromWire(null))
        assertEquals(ArtifactChangeKind.ADD, ArtifactChangeKind.fromWire("ADD"))
        assertEquals(ArtifactChangeKind.MODIFY, ArtifactChangeKind.fromWire("???"))
        assertEquals(ArtifactCompleteness.COMPLETE, ArtifactCompleteness.fromWire("COMPLETE"))
        assertEquals(ArtifactCompleteness.PARTIAL, ArtifactCompleteness.fromWire("oops"))
        assertEquals(ArtifactSource.TOOL_WRITE, ArtifactSource.fromWire("TOOL_WRITE"))
        assertEquals(ArtifactSource.SCAN_DIFF, ArtifactSource.fromWire("unknown"))
        assertEquals(ArtifactRootKind.PROJECT_ROOT, ArtifactRootKind.fromWire("PROJECT_ROOT"))
        assertEquals(ArtifactRootKind.SESSION_WORKSPACE, ArtifactRootKind.fromWire("x"))
    }
}

package com.openminis.app.artifacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/**
 * [P0-artifacts] 路径策略的对抗性测试。
 *
 * 每一条都对应一个真实的翻车方式：`..` 穿越、符号链接逃逸、目录当文件、
 * 绝对路径直写。全部必须被拒，而且拒得**明确**（返回 null，不是抛异常让
 * 上层自己猜）。
 */
class ArtifactPathPolicyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `normalize keeps plain relative paths`() {
        assertEquals("a/b/c.txt", ArtifactPathPolicy.normalizeRelative("a/b/c.txt"))
        assertEquals("c.txt", ArtifactPathPolicy.normalizeRelative("./c.txt"))
        assertEquals("a/c.txt", ArtifactPathPolicy.normalizeRelative("a//c.txt"))
    }

    @Test
    fun `normalize rejects traversal absolute and backslash`() {
        assertNull(ArtifactPathPolicy.normalizeRelative("../etc/passwd"))
        assertNull(ArtifactPathPolicy.normalizeRelative("a/../../b"))
        assertNull(ArtifactPathPolicy.normalizeRelative("a/.."))
        assertNull(ArtifactPathPolicy.normalizeRelative("/etc/passwd"))
        assertNull(ArtifactPathPolicy.normalizeRelative("C:/windows"))
        assertNull(ArtifactPathPolicy.normalizeRelative("a\\b"))
        assertNull(ArtifactPathPolicy.normalizeRelative("a\u0000b"))
        assertNull(ArtifactPathPolicy.normalizeRelative(""))
        assertNull(ArtifactPathPolicy.normalizeRelative("."))
    }

    @Test
    fun `normalize rejects overlong segment and path`() {
        assertNull(ArtifactPathPolicy.normalizeRelative("a/" + "x".repeat(300)))
        assertNull(ArtifactPathPolicy.normalizeRelative("x".repeat(1100)))
    }

    @Test
    fun `resolveWithin accepts new file under existing dir`() {
        val base = tmp.newFolder("session")
        File(base, "docs").mkdirs()
        val resolved = ArtifactPathPolicy.resolveWithin(base, "docs/report.md")
        assertNotNull(resolved)
        assertFalse(resolved!!.exists())
        assertEquals(base.canonicalPath + "/docs/report.md", resolved.path)
    }

    @Test
    fun `resolveWithin rejects symlink escape`() {
        val base = tmp.newFolder("session")
        val outside = tmp.newFolder("outside")
        File(outside, "secret.txt").writeText("nope")
        Files.createSymbolicLink(File(base, "link").toPath(), outside.toPath())

        assertNull(ArtifactPathPolicy.resolveWithin(base, "link/secret.txt"))
        // 链接自身也拒绝，即使只是想读链接目标的元数据。
        assertNull(ArtifactPathPolicy.resolveWithin(base, "link"))
    }

    @Test
    fun `resolveWithin rejects directory as file target`() {
        val base = tmp.newFolder("session")
        File(base, "dir").mkdirs()
        assertNull(ArtifactPathPolicy.resolveWithin(base, "dir"))
    }

    @Test
    fun `resolveWithin rejects traversal even if it lands back inside`() {
        val base = tmp.newFolder("session")
        File(base, "a").mkdirs()
        assertNull(ArtifactPathPolicy.resolveWithin(base, "a/../a/x.txt"))
    }

    @Test
    fun `project root kind requires the project id segment`() {
        // [P2-project-space-fix] 全局项目根的相对路径是 `<projectId>/<rest>`，
        // 单段（只有 id、没有文件名）不算合法产物路径。
        assertTrue(ArtifactPathPolicy.matchesRootKind(ArtifactRootKind.PROJECT_ROOT, "p1/a.txt"))
        assertTrue(ArtifactPathPolicy.matchesRootKind(ArtifactRootKind.PROJECT_ROOT, "p1/sub/a.txt"))
        assertFalse(ArtifactPathPolicy.matchesRootKind(ArtifactRootKind.PROJECT_ROOT, "p1"))
        assertTrue(ArtifactPathPolicy.matchesRootKind(ArtifactRootKind.SESSION_WORKSPACE, "other/a.txt"))
    }

    @Test
    fun `textual detection handles nul and invalid utf8`() {
        assertTrue(ArtifactPathPolicy.looksTextual("hello 世界".toByteArray()))
        assertFalse(ArtifactPathPolicy.looksTextual(byteArrayOf(0, 1, 2)))
        // 0xFF 不是合法 UTF-8 起始字节。
        assertFalse(ArtifactPathPolicy.looksTextual(byteArrayOf(0xFF.toByte(), 0xFE.toByte())))
    }

    // [P2-artifact-utf8] 8KB 采样边界切在三字节字符中间，不是二进制文件。
    @Test
    fun `truncated sample at a multibyte boundary is still text`() {
        val chinese = "中".repeat(3000).toByteArray()
        assertEquals(9000, chinese.size)
        assertTrue(ArtifactPathPolicy.looksTextual(chinese))
        assertTrue(ArtifactPathPolicy.looksTextual(chinese, 9000))
        // 8192 = 3 * 2730 + 2：正好切在第三个字节之前。
        assertTrue(ArtifactPathPolicy.looksTextual(chinese, 8192))
    }

    @Test
    fun `a genuinely invalid tail is not excused as truncation`() {
        val bad = "中".repeat(10).toByteArray() + byteArrayOf(0xE4.toByte())
        assertFalse("full-file invalid tail must stay binary", ArtifactPathPolicy.looksTextual(bad, bad.size))
        // 完整文件里出现非法续字节，也不能被"采样截断"放行。
        val broken = "中".toByteArray() + byteArrayOf(0xFF.toByte()) + "中".toByteArray()
        assertFalse(ArtifactPathPolicy.looksTextual(broken, broken.size))
        assertFalse(ArtifactPathPolicy.looksTextual(byteArrayOf(0xE4.toByte(), 0x41)))
    }
}

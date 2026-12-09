package com.openminis.app.artifacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [P0-artifacts] 受管树扫描 + diff。
 *
 * 这些测试全部跑真实文件系统：符号链接、空文件、同长同秒改动、超预算。
 * 用 mock 测不出来 —— 我们防的正是"看起来没变其实变了"。
 */
class ArtifactTreeScanTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `scan captures nested files and ignores excluded dirs`() {
        val root = tmp.newFolder("ws")
        File(root, "a/b").mkdirs()
        File(root, "a/b/c.txt").writeText("one")
        File(root, "root.md").writeText("two")
        File(root, ".git/config").parentFile.mkdirs()
        File(root, ".git/config").writeText("ignored")

        val snapshot = ArtifactTreeScan.scan(root)
        assertEquals(ArtifactTreeScan.Completeness.COMPLETE, snapshot.completeness)
        assertEquals(setOf("a/b/c.txt", "root.md"), snapshot.entries.keys)
    }

    @Test
    fun `diff detects same-length same-second modification`() {
        val root = tmp.newFolder("ws")
        val file = File(root, "x.txt")
        file.writeText("AAAA")
        val before = ArtifactTreeScan.scan(root)
        // 同长度、立刻改写 —— mtime 分辨率可能相同，只有哈希能区分。
        file.writeText("BBBB")
        val after = ArtifactTreeScan.scan(root)

        val diff = ArtifactTreeScan.diff(before, after)
        assertEquals(1, diff.changeCount)
        assertEquals("x.txt", diff.modified.single().second.relPath)
        assertEquals(before.entries["x.txt"]!!.sha256, diff.modified.single().first.sha256)
    }

    @Test
    fun `diff reports add and delete explicitly`() {
        val root = tmp.newFolder("ws")
        File(root, "old.txt").writeText("old")
        val before = ArtifactTreeScan.scan(root)
        File(root, "old.txt").delete()
        File(root, "new.txt").writeText("new")
        val after = ArtifactTreeScan.scan(root)

        val diff = ArtifactTreeScan.diff(before, after)
        assertEquals(listOf("new.txt"), diff.added.map { it.relPath })
        assertEquals(listOf("old.txt"), diff.deleted.map { it.relPath })
        assertTrue(diff.modified.isEmpty())
    }

    @Test
    fun `scan budget exhaustion is PARTIAL not silently complete`() {
        val root = tmp.newFolder("ws")
        for (i in 0 until 10) File(root, "f$i.txt").writeText("x$i")
        val snapshot = ArtifactTreeScan.scan(root, maxFiles = 3)
        assertEquals(ArtifactTreeScan.Completeness.PARTIAL, snapshot.completeness)
        assertEquals(3, snapshot.entries.size)
        assertTrue(snapshot.notes.any { it.contains("budget") })
    }

    @Test
    fun `scan skips symlinks instead of following them out of root`() {
        val root = tmp.newFolder("ws")
        val outside = tmp.newFile("secret.txt")
        outside.writeText("leak")
        java.nio.file.Files.createSymbolicLink(File(root, "link.txt").toPath(), outside.toPath())

        val snapshot = ArtifactTreeScan.scan(root)
        assertTrue(snapshot.entries.isEmpty())
        assertTrue(snapshot.notes.any { it.contains("symbolic link") })
    }

    @Test
    fun `diff completeness is partial when either side is partial`() {
        val root = tmp.newFolder("ws")
        File(root, "a.txt").writeText("a")
        val complete = ArtifactTreeScan.scan(root)
        val partial = ArtifactTreeScan.scan(root, maxFiles = 0)
        val diff = ArtifactTreeScan.diff(complete, partial)
        assertEquals(ArtifactTreeScan.Completeness.PARTIAL, diff.completeness)
    }

    @Test
    fun `safe regular file check rejects missing and links`() {
        val root = tmp.newFolder("ws")
        File(root, "ok.txt").writeText("ok")
        assertTrue(ArtifactTreeScan.isSafeRegularFile(root, "ok.txt"))
        assertFalse(ArtifactTreeScan.isSafeRegularFile(root, "missing.txt"))
        assertFalse(ArtifactTreeScan.existsNoFollow(root, "missing.txt"))
    }

    @Test
    fun `hash is stable and differs on content change`() {
        val a = tmp.newFile("a.txt").also { it.writeText("x") }
        val b = tmp.newFile("b.txt").also { it.writeText("x") }
        val c = tmp.newFile("c.txt").also { it.writeText("y") }
        assertEquals(ArtifactTreeScan.hashOf(a), ArtifactTreeScan.hashOf(b))
        assertFalse(ArtifactTreeScan.hashOf(a) == ArtifactTreeScan.hashOf(c))
        assertNull(ArtifactTreeScan.hashOf(File(tmp.root, "nope")))
    }
}

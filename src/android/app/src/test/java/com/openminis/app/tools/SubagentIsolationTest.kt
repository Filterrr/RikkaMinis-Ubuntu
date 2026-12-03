package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [feat/subagent-write-isolation] The copy must be a COPY.
 *
 * The load-bearing property is that writing to the copy cannot touch the
 * original — a hardlink farm (`cp -al`) would pass a naive "file exists" test
 * while failing the only thing the feature is for.
 */
class SubagentIsolationTest {

    private fun tmp(name: String): File = Files.createTempDirectory(name).toFile()

    private fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    @Test
    fun `mode parsing is conservative`() {
        assertEquals(SubagentIsolation.MODE_COPY, SubagentIsolation.normalize("copy"))
        assertEquals(SubagentIsolation.MODE_COPY, SubagentIsolation.normalize(" COPY "))
        assertEquals(SubagentIsolation.MODE_NONE, SubagentIsolation.normalize("hardlink"))
        assertEquals(SubagentIsolation.MODE_NONE, SubagentIsolation.normalize(null))
    }

    @Test
    fun `dirFor is stable and path safe`() {
        val a = SubagentIsolation.dirFor("run-abc-123")
        assertEquals(a, SubagentIsolation.dirFor("run-abc-123"))
        assertTrue(a.startsWith(SubagentSkill.ARTIFACTS_DIR))
        assertFalse(a.contains("["))
        assertFalse(a.contains("."))
    }

    @Test
    fun `copyTree copies content and directories`() {
        val src = tmp("iso-src")
        write(File(src, "README.md"), "hello")
        write(File(src, "pkg/main.kt"), "fun main() {}")

        val dst = tmp("iso-dst")
        val result = SubagentIsolation.copyTree(src, dst)

        assertTrue(result.active)
        assertEquals(2, result.files)
        assertEquals("hello", File(dst, "README.md").readText())
        assertEquals("fun main() {}", File(dst, "pkg/main.kt").readText())
    }

    @Test
    fun `writing to the copy leaves the original untouched`() {
        val src = tmp("iso-orig")
        val original = File(src, "config.json")
        write(original, "original")

        val dst = tmp("iso-copy")
        assertTrue(SubagentIsolation.copyTree(src, dst).active)
        File(dst, "config.json").writeText("changed by the child")

        assertEquals("original", original.readText())
        assertEquals("changed by the child", File(dst, "config.json").readText())
    }

    @Test
    fun `the isolation tree and prior run outputs are skipped`() {
        val src = tmp("iso-skip")
        write(File(src, "keep.txt"), "k")
        write(File(src, "subagents/old/report.md"), "old")
        write(File(src, ".subagent-iso/x"), "x")
        write(File(src, ".git/HEAD"), "ref")

        val dst = tmp("iso-skip-dst")
        assertTrue(SubagentIsolation.copyTree(src, dst).active)
        assertTrue(File(dst, "keep.txt").exists())
        assertFalse(File(dst, "subagents").exists())
        assertFalse(File(dst, ".subagent-iso").exists())
        assertFalse(File(dst, ".git").exists())
    }

    @Test
    fun `a file budget overrun fails closed and deletes the partial copy`() {
        val src = tmp("iso-big")
        repeat(5) { write(File(src, "f$it.txt"), "x") }
        val dst = tmp("iso-big-dst")
        val result = SubagentIsolation.copyTree(src, dst, maxFiles = 2)
        assertFalse(result.active)
        assertTrue(result.failure.contains("more than 2 files"))
        assertFalse("partial copy must not be left behind", dst.exists())
    }

    @Test
    fun `a byte budget overrun also fails closed`() {
        val src = tmp("iso-bytes")
        write(File(src, "big.bin"), "x".repeat(1_000))
        val dst = tmp("iso-bytes-dst")
        val result = SubagentIsolation.copyTree(src, dst, maxBytes = 500L)
        assertFalse(result.active)
        assertTrue(result.failure.contains("MB"))
    }

    @Test
    fun `diff reports new and modified files as copy-relative paths`() {
        val src = tmp("iso-diff")
        write(File(src, "a.txt"), "same")
        write(File(src, "b.txt"), "old content")
        val dst = tmp("iso-diff-dst")
        assertTrue(SubagentIsolation.copyTree(src, dst).active)

        File(dst, "a.txt").writeText("same")            // unchanged
        File(dst, "b.txt").writeText("new content!!")   // length changed
        File(dst, "c.txt").writeText("new")             // new file

        val diff = SubagentIsolation.diffSummary(src, dst)
        assertTrue(diff.contains("+ c.txt"))
        assertTrue(diff.contains("~ b.txt"))
        assertFalse(diff.contains("a.txt"))
    }

    @Test
    fun `diff of an identical copy is empty`() {
        val src = tmp("iso-same")
        write(File(src, "x.txt"), "x")
        val dst = tmp("iso-same-dst")
        SubagentIsolation.copyTree(src, dst)
        assertEquals("", SubagentIsolation.diffSummary(src, dst))
    }

    @Test
    fun `brief states the write rule and the report contract`() {
        val block = SubagentIsolation.briefBlock("/var/minis/workspace/subagents/iso/abc", "/var/minis/workspace")
        assertTrue(block.contains("WRITE ONLY under"))
        assertTrue(block.contains("/var/minis/workspace/subagents/iso/abc"))
        assertTrue(block.contains("changed:"))
        assertEquals("", SubagentIsolation.briefBlock("", "/var/minis/workspace"))
    }
}
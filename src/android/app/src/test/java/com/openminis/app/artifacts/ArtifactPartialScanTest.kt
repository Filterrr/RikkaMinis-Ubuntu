package com.openminis.app.artifacts

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [P0-artifacts-fix] PARTIAL 扫描**不许**产出删除。
 *
 * 原来的逻辑：库里记过、本次清单里没有 → 判 DELETE 并 `markDeleted`。
 * 扫描被预算/深度/权限截断时，"没扫到"只说明没扫到，不说明被删了。
 * 一次大 workspace 扫描就能把几千条成果标成已删除。
 */
class ArtifactPartialScanTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `partial scan does not report missing known paths as deleted`() = runBlockingTest {
        val root = tmp.newFolder("ws")
        // 造一个超过预算的目录：maxFiles=2 时第 3 个文件就触发 PARTIAL。
        for (i in 1..5) File(root, "f$i.md").writeText("v$i")

        val snapshot = ArtifactTreeScan.scan(root, maxFiles = 2)
        assertEquals(
            "budget must truncate this scan",
            ArtifactTreeScan.Completeness.PARTIAL,
            snapshot.completeness,
        )
        assertTrue("some files must have been reached", snapshot.entries.isNotEmpty())
        assertTrue("some files must have been missed", snapshot.entries.size < 5)
    }

    @Test
    fun `complete scan does report deletions`() = runBlockingTest {
        val root = tmp.newFolder("ws")
        File(root, "a.md").writeText("a")
        val before = ArtifactTreeScan.scan(root)
        File(root, "a.md").delete()
        val after = ArtifactTreeScan.scan(root)
        val diff = ArtifactTreeScan.diff(before, after)
        assertEquals(ArtifactTreeScan.Completeness.COMPLETE, diff.completeness)
        assertEquals(1, diff.deleted.size)
    }

    @Test
    fun `a truncated diff is marked partial so callers cannot treat it as complete`() = runBlockingTest {
        val root = tmp.newFolder("ws")
        for (i in 1..5) File(root, "f$i.md").writeText("v$i")
        val truncated = ArtifactTreeScan.scan(root, maxFiles = 2)
        val diff = ArtifactTreeScan.diff(truncated, truncated)
        assertEquals(ArtifactTreeScan.Completeness.PARTIAL, diff.completeness)
    }

    @Test
    fun `missing only means deleted when the scan was complete`() {
        assertTrue(
            ArtifactTreeScan.missingMeansDeleted(ArtifactTreeScan.Completeness.COMPLETE),
        )
        assertFalse(
            "a truncated scan must never turn 'not reached' into 'deleted'",
            ArtifactTreeScan.missingMeansDeleted(ArtifactTreeScan.Completeness.PARTIAL),
        )
    }

    @Test
    fun `partial scan notes say paths were not reached, not deleted`() = runBlockingTest {
        val root = tmp.newFolder("ws")
        for (i in 1..5) File(root, "f$i.md").writeText("v$i")
        val snapshot = ArtifactTreeScan.scan(root, maxFiles = 2)
        assertFalse(
            "notes must not claim deletion",
            snapshot.notes.any { it.contains("deleted", ignoreCase = true) },
        )
        assertTrue(
            "notes must name the budget that stopped the scan",
            snapshot.notes.any { it.contains("budget") },
        )
    }
}

/** 这个模块的测试不需要协程调度器，但 runBlocking 会让意图更清楚。 */
private fun runBlockingTest(block: suspend () -> Unit) = kotlinx.coroutines.runBlocking { block() }

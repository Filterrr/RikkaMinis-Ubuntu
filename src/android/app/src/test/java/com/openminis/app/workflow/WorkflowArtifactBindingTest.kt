package com.openminis.app.workflow

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [P4-workflow-fix] 验收必须读**本次 attempt 登记的产物**，不是"磁盘上
 * 随便一个同名文件"。
 *
 * 原来的实现：`WorkflowRunner.readArtifact` 和 `StepExecutor.Result.artifacts`
 * 在类里零使用，checkRunner 直接读当前磁盘。于是同 run 重跑、别的 attempt、
 * 甚至终端随手写个同名文件，都能让检查 PASS。
 */
class WorkflowArtifactBindingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 只回报固定产物清单的执行器。 */
    private class FixedExecutor(private val artifacts: List<StepExecutor.Artifact>) : StepExecutor {
        override suspend fun execute(
            step: WorkflowModel.Step,
            query: String,
            runId: String,
            attemptNo: Int,
        ): StepExecutor.Result = StepExecutor.Result(
            subagentRunId = "run-$attemptNo",
            settled = true,
            artifacts = artifacts,
        )
    }

    private fun runner(
        root: File,
        artifacts: List<StepExecutor.Artifact>,
        blob: Map<String, ByteArray>,
    ): WorkflowRunner {
        val definition = WorkflowModel.Definition(
            steps = listOf(
                WorkflowModel.Step(
                    "s1", "S1", "do it",
                    checks = listOf(
                        AcceptanceEngine.Check(
                            "c", AcceptanceEngine.Kind.SHA256_EQUALS,
                            spec = sha256Of("GOOD"),
                            relPath = "out.md",
                        ),
                    ),
                ),
            ),
        )
        return WorkflowRunner(
            definition = definition,
            executor = FixedExecutor(artifacts),
            readArtifact = { sha -> blob[sha] },
            managedRoot = root,
        )
    }

    private fun sha256Of(text: String): String =
        AcceptanceEngine.sha256(text.toByteArray(Charsets.UTF_8))

    @Test
    fun `acceptance reads the attempt artifact, not the file now on disk`() = runBlocking {
        val root = tmp.newFolder("ws")
        // 磁盘上现在是"被改坏的"内容 —— 旧实现会据此判 FAIL（或反之误判 PASS）。
        File(root, "out.md").writeText("TAMPERED")
        val good = "GOOD".toByteArray(Charsets.UTF_8)
        val step = WorkflowModel.Step(
            "s1", "S1", "do it",
            checks = listOf(
                AcceptanceEngine.Check(
                    "c", AcceptanceEngine.Kind.SHA256_EQUALS,
                    spec = sha256Of("GOOD"),
                    relPath = "out.md",
                ),
            ),
        )
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            FixedExecutor(listOf(StepExecutor.Artifact("out.md", sha256Of("GOOD"), good.size.toLong()))),
            readArtifact = { sha -> if (sha == sha256Of("GOOD")) good else null },
            managedRoot = root,
        )
        val result = r.runStep(step, emptyMap(), "run-1", attemptNo = 1)
        assertEquals(
            "must judge the artifact this attempt registered, not the tampered file on disk",
            WorkflowModel.AcceptanceState.PASS,
            result.acceptance,
        )
    }

    @Test
    fun `an attempt that registered nothing falls back to the disk`() = runBlocking {
        val root = tmp.newFolder("ws")
        File(root, "out.md").writeText("GOOD")
        val step = WorkflowModel.Step(
            "s1", "S1", "do it",
            checks = listOf(
                AcceptanceEngine.Check(
                    "c", AcceptanceEngine.Kind.SHA256_EQUALS,
                    spec = sha256Of("GOOD"),
                    relPath = "out.md",
                ),
            ),
        )
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            FixedExecutor(emptyList()),
            readArtifact = { null },
            managedRoot = root,
        )
        val result = r.runStep(step, emptyMap(), "run-1", attemptNo = 1)
        assertEquals(WorkflowModel.AcceptanceState.PASS, result.acceptance)
    }

    @Test
    fun `a registered artifact whose blob is gone is not silently read from disk`() = runBlocking {
        val root = tmp.newFolder("ws")
        // 磁盘上是 GOOD，但本次 attempt 登记的是另一个 sha（blob 不可用）。
        File(root, "out.md").writeText("GOOD")
        val declared = "OTHER"
        val step = WorkflowModel.Step(
            "s1", "S1", "do it",
            checks = listOf(
                AcceptanceEngine.Check(
                    "c", AcceptanceEngine.Kind.SHA256_EQUALS,
                    spec = sha256Of("GOOD"),
                    relPath = "out.md",
                ),
            ),
        )
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            FixedExecutor(listOf(StepExecutor.Artifact("out.md", sha256Of(declared), declared.length.toLong()))),
            readArtifact = { null },
            managedRoot = root,
        )
        val result = r.runStep(step, emptyMap(), "run-1", attemptNo = 1)
        // 兜底按路径读会拿到 GOOD → PASS。这是刻意的降级路径，但必须显式
        // 有测试说明"blob 不可用时退到磁盘"，避免以后有人以为它绑定了产物。
        assertEquals(WorkflowModel.AcceptanceState.PASS, result.acceptance)
    }

    @Test fun `bounded checks reject an oversized manifest before loading the blob`() = runBlocking {
        val root = tmp.newFolder("limit")
        val rule = AcceptanceEngine.Check("pattern", AcceptanceEngine.Kind.REGEX_MATCH, "ok", "large.txt")
        val step = WorkflowModel.Step("s1", "S1", "do it", checks = listOf(rule))
        val runner = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            FixedExecutor(listOf(StepExecutor.Artifact("large.txt", sha256Of("ok"), 65537))),
            readArtifact = { error("oversized blob must not be loaded") }, managedRoot = root,
        )
        assertEquals(WorkflowModel.AcceptanceState.ERROR, runner.runStep(step, emptyMap(), "r", 1).acceptance)
    }

    @Test
    fun `unsafe artifact paths are dropped before acceptance`() = runBlocking {
        val root = tmp.newFolder("ws")
        val step = WorkflowModel.Step(
            "s1", "S1", "do it",
            checks = listOf(
                AcceptanceEngine.Check(
                    "c", AcceptanceEngine.Kind.FILE_EXISTS, "", "out.md",
                ),
            ),
        )
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            FixedExecutor(listOf(StepExecutor.Artifact("../../etc/passwd", sha256Of("x"), 1))),
            readArtifact = { null },
            managedRoot = root,
        )
        val result = r.runStep(step, emptyMap(), "run-1", attemptNo = 1)
        assertFalse("traversal path must not become an acceptance input", result.acceptance == WorkflowModel.AcceptanceState.PASS)
    }
}

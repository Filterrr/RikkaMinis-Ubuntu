package com.openminis.app.workflow

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [P3-workflow] 运行协调器：执行与验收的缝合点。
 *
 * 这个类的存在意义就是让下面这几种组合都有明确去向：
 *  - 执行跑完、验收 FAIL → acceptance=FAIL（不许被执行的"成功"盖掉）；
 *  - 执行跑完、检查读不到文件 → ERROR（不是 FAIL）；
 *  - 执行没跑完 → execution=FAILED，验收根本不启动；
 *  - 没配检查的步骤 → acceptance=NOT_RUN（不是 PASS）。
 */
class WorkflowRunnerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeExecutor(
        private val settled: Boolean = true,
        private val error: String? = null,
        private val throwOnRun: Boolean = false,
    ) : StepExecutor {
        var lastQuery: String? = null
        var calls = 0
        override suspend fun execute(
            step: WorkflowModel.Step,
            query: String,
            runId: String,
        ): StepExecutor.Result {
            calls += 1
            lastQuery = query
            if (throwOnRun) throw IllegalStateException("executor blew up")
            return StepExecutor.Result(
                subagentRunId = "run-$calls",
                settled = settled,
                error = error,
            )
        }
    }

    private fun runner(
        executor: StepExecutor,
        root: File,
        checks: List<AcceptanceEngine.Check> = emptyList(),
    ): WorkflowRunner {
        val definition = WorkflowModel.Definition(
            steps = listOf(WorkflowModel.Step("s1", "S1", "do it", checks = checks)),
        )
        return WorkflowRunner(
            definition = definition,
            executor = executor,
            readArtifact = { null },
            managedRoot = root,
        ) { _ ->
            // 用真实引擎 + 真实文件系统，让 FAIL/ERROR 的区分是真的。
            AcceptanceEngine.run(
                checks,
                root,
                AcceptanceEngine.Reader { rel ->
                    com.openminis.app.artifacts.ArtifactPathPolicy
                        .resolveWithin(root, rel)?.takeIf { it.isFile }?.readBytes()
                },
            )
        }
    }

    @Test
    fun `execution success plus passing checks is PASS`() = runBlocking {
        val root = tmp.newFolder("ws")
        File(root, "out.md").writeText("ok")
        val step = WorkflowModel.Step(
            "s1", "S1", "do {{x}}",
            checks = listOf(AcceptanceEngine.Check("c", AcceptanceEngine.Kind.FILE_EXISTS, "", "out.md")),
        )
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step), listOf("x")),
            FakeExecutor(),
            { null },
            root,
        ) { checks ->
            AcceptanceEngine.run(
                checks, root,
                AcceptanceEngine.Reader { rel ->
                    com.openminis.app.artifacts.ArtifactPathPolicy.resolveWithin(root, rel)?.takeIf { it.isFile }?.readBytes()
                },
            )
        }
        val result = r.runStep(step, mapOf("x" to "7"), "run-1")
        assertEquals(WorkflowModel.RunState.SUCCEEDED, result.execution)
        assertEquals(WorkflowModel.AcceptanceState.PASS, result.acceptance)
        assertTrue(result.report!!.passed)
    }

    @Test
    fun `execution success with failing checks stays FAIL`() = runBlocking {
        val root = tmp.newFolder("ws")
        val step = WorkflowModel.Step(
            "s1", "S1", "do it",
            checks = listOf(AcceptanceEngine.Check("c", AcceptanceEngine.Kind.FILE_EXISTS, "", "missing.md")),
        )
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            FakeExecutor(),
            { null },
            root,
        ) { checks ->
            AcceptanceEngine.run(
                checks, root,
                AcceptanceEngine.Reader { rel ->
                    com.openminis.app.artifacts.ArtifactPathPolicy.resolveWithin(root, rel)?.takeIf { it.isFile }?.readBytes()
                },
            )
        }
        val result = r.runStep(step, emptyMap(), "run-1")
        assertEquals("execution DID settle", WorkflowModel.RunState.SUCCEEDED, result.execution)
        assertEquals("but acceptance failed", WorkflowModel.AcceptanceState.FAIL, result.acceptance)
    }

    @Test
    fun `unknown check kind becomes ERROR not FAIL`() = runBlocking {
        val root = tmp.newFolder("ws")
        val step = WorkflowModel.Step(
            "s1", "S1", "do it",
            checks = listOf(AcceptanceEngine.Check("c", AcceptanceEngine.Kind.UNKNOWN, "", null)),
        )
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            FakeExecutor(),
            { null },
            root,
        ) { checks ->
            AcceptanceEngine.run(checks, root, AcceptanceEngine.Reader { null })
        }
        val result = r.runStep(step, emptyMap(), "run-1")
        assertEquals(WorkflowModel.AcceptanceState.ERROR, result.acceptance)
    }

    @Test
    fun `unsettled execution never starts acceptance`() = runBlocking {
        val root = tmp.newFolder("ws")
        val step = WorkflowModel.Step(
            "s1", "S1", "do it",
            checks = listOf(AcceptanceEngine.Check("c", AcceptanceEngine.Kind.FILE_EXISTS, "", "out.md")),
        )
        var checked = false
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            FakeExecutor(settled = false, error = "budget exhausted"),
            { null },
            root,
        ) { checks ->
            checked = true
            AcceptanceEngine.run(checks, root, AcceptanceEngine.Reader { null })
        }
        val result = r.runStep(step, emptyMap(), "run-1")
        assertEquals(WorkflowModel.RunState.FAILED, result.execution)
        assertEquals(WorkflowModel.AcceptanceState.NOT_RUN, result.acceptance)
        assertFalse("acceptance must not run on an unsettled step", checked)
        assertEquals("budget exhausted", result.error)
    }

    @Test
    fun `step without checks is NOT_RUN not PASS`() = runBlocking {
        val root = tmp.newFolder("ws")
        val step = WorkflowModel.Step("s1", "S1", "do it")
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            FakeExecutor(),
            { null },
            root,
        ) { AcceptanceEngine.run(it, root, AcceptanceEngine.Reader { null }) }
        val result = r.runStep(step, emptyMap(), "run-1")
        assertEquals(WorkflowModel.RunState.SUCCEEDED, result.execution)
        assertEquals(WorkflowModel.AcceptanceState.NOT_RUN, result.acceptance)
        assertNull(result.report)
    }

    @Test
    fun `executor throwing is a failed step with the exception message`() = runBlocking {
        val root = tmp.newFolder("ws")
        val step = WorkflowModel.Step("s1", "S1", "do it")
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            FakeExecutor(throwOnRun = true),
            { null },
            root,
        ) { AcceptanceEngine.run(it, root, AcceptanceEngine.Reader { null }) }
        val result = r.runStep(step, emptyMap(), "run-1")
        assertEquals(WorkflowModel.RunState.FAILED, result.execution)
        assertEquals("executor blew up", result.error)
    }

    @Test
    fun `query is rendered with params`() = runBlocking {
        val root = tmp.newFolder("ws")
        val executor = FakeExecutor()
        val step = WorkflowModel.Step("s1", "S1", "研究 {{topic}} 深度 {{depth}}")
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step), listOf("topic", "depth")),
            executor,
            { null },
            root,
        ) { AcceptanceEngine.run(it, root, AcceptanceEngine.Reader { null }) }
        r.runStep(step, mapOf("topic" to "rust", "depth" to "3"), "run-1")
        assertEquals("研究 rust 深度 3", executor.lastQuery)
    }

    @Test
    fun `manual step run returns WAITING_USER without calling the executor`() = runBlocking {
        val root = tmp.newFolder("ws")
        val executor = FakeExecutor()
        val step = WorkflowModel.Step("m", "M", "wait", manual = true)
        val r = WorkflowRunner(
            WorkflowModel.Definition(listOf(step)),
            executor,
            { null },
            root,
        ) { AcceptanceEngine.run(it, root, AcceptanceEngine.Reader { null }) }
        val result = r.runStep(step, emptyMap(), "run-1")
        assertEquals(WorkflowModel.RunState.WAITING_USER, result.execution)
        assertEquals(0, executor.calls)
    }

    @Test
    fun `advance delegates and blocks after an acceptance failure`() = runBlocking {
        val root = tmp.newFolder("ws")
        val definition = WorkflowModel.Definition(
            listOf(WorkflowModel.Step("s1", "S1", "a"), WorkflowModel.Step("s2", "S2", "b")),
        )
        val r = WorkflowRunner(definition, FakeExecutor(), { null }, root) {
            AcceptanceEngine.run(it, root, AcceptanceEngine.Reader { null })
        }
        val blocked = r.next(
            listOf(
                WorkflowModel.StepOutcome(
                    "s1",
                    WorkflowModel.RunState.SUCCEEDED,
                    WorkflowModel.AcceptanceState.FAIL,
                ),
            ),
            emptySet(),
        )
        assertTrue(blocked is WorkflowModel.Advance.Blocked)
    }
}
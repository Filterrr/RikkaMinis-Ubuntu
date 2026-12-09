package com.openminis.app.workflow

import com.openminis.app.tools.SubagentRunRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [P4-workflow-fix] 执行器必须**等 run 落定**，不能派发完就采样。
 *
 * 这是 P4 交付时最致命的一条：`ChatScreen` 的派发 lambda 同步 `return true`
 * 就完事，执行器紧接着读 registry —— 那时 run 还在 QUEUED/RUNNING，甚至还没
 * 注册。于是每一步都判 `missingRun()` / `did not finish`，验收器一次都跑不到。
 *
 * 这些测试用真 StateFlow 复现那个时序，而不是 grep 源码字符串。
 */
class SubagentStepExecutorTest {

    private fun run(
        blockId: String,
        status: SubagentRunRegistry.RunStatus,
        artifacts: List<String> = emptyList(),
        error: String? = null,
    ) = SubagentRunRegistry.Run(
        id = "sub-$blockId",
        blockId = blockId,
        skillId = "general",
        skillName = "General",
        query = "q",
        title = "t",
        maxTurns = 10,
        status = status,
        artifacts = artifacts,
        error = error,
    )

    private fun executor(
        runs: StateFlow<List<SubagentRunRegistry.Run>>,
        spawnResult: Boolean = true,
    ) = SubagentStepExecutor(
        spawn = { _, _ -> spawnResult },
        runs = runs,
    )

    private val step = WorkflowModel.Step("s1", "S1", "do it")

    @Test
    fun `waits for the run to settle instead of sampling once`() = runBlocking {
        val flow = MutableStateFlow<List<SubagentRunRegistry.Run>>(emptyList())
        val ex = executor(flow)
        val blockId = SubagentStepExecutor.blockIdFor("r1", "s1", 1)

        val pending = async { ex.execute(step, "q", "r1", 1) }
        // 派发后立刻 yield：此时 run 还没出现。旧实现会在这里直接 missingRun。
        yield()
        assertFalse("must still be waiting while the run is absent", pending.isCompleted)

        flow.value = listOf(run(blockId, SubagentRunRegistry.RunStatus.QUEUED))
        yield()
        assertFalse("QUEUED is not settled", pending.isCompleted)

        flow.value = listOf(run(blockId, SubagentRunRegistry.RunStatus.RUNNING))
        yield()
        assertFalse("RUNNING is not settled", pending.isCompleted)

        flow.value = listOf(run(blockId, SubagentRunRegistry.RunStatus.SUCCESS))
        val result = pending.await()
        assertTrue("SUCCESS must settle", result.settled)
        assertEquals("sub-$blockId", result.subagentRunId)
    }

    @Test
    fun `failure statuses are unsettled and keep the reason`() = runBlocking {
        for (status in listOf(
            SubagentRunRegistry.RunStatus.FAILED,
            SubagentRunRegistry.RunStatus.CANCELLED,
            SubagentRunRegistry.RunStatus.TIMED_OUT,
        )) {
            val blockId = SubagentStepExecutor.blockIdFor("r1", "s1", 1)
            val flow = MutableStateFlow(listOf(run(blockId, status, error = "boom")))
            val result = executor(flow).execute(step, "q", "r1", 1)
            assertFalse("$status must not settle", result.settled)
            assertTrue("reason must mention $status", result.error!!.contains(status.name))
        }
    }

    @Test
    fun `a rejected spawn never claims success`() = runBlocking {
        val flow = MutableStateFlow<List<SubagentRunRegistry.Run>>(emptyList())
        val result = executor(flow, spawnResult = false).execute(step, "q", "r1", 1)
        assertFalse(result.settled)
        assertTrue(result.error!!.contains("rejected"))
    }

    @Test
    fun `retry does not adopt the previous attempt's run`() = runBlocking {
        // 第一次尝试成功并留在 registry 里；第二次尝试必须等自己的 blockId。
        val first = SubagentStepExecutor.blockIdFor("r1", "s1", 1)
        val second = SubagentStepExecutor.blockIdFor("r1", "s1", 2)
        assertTrue("attempt ids must differ", first != second)

        val flow = MutableStateFlow(listOf(run(first, SubagentRunRegistry.RunStatus.SUCCESS)))
        val ex = executor(flow)
        val pending = async { ex.execute(step, "q", "r1", 2) }
        yield()
        assertFalse(
            "must not adopt the old SUCCESS run as this attempt's result",
            pending.isCompleted,
        )

        flow.value = flow.value + run(second, SubagentRunRegistry.RunStatus.SUCCESS)
        val result = pending.await()
        assertTrue(result.settled)
        assertEquals("sub-$second", result.subagentRunId)
    }

    @Test
    fun `artifacts declared by the run are surfaced for acceptance`() = runBlocking {
        val blockId = SubagentStepExecutor.blockIdFor("r1", "s1", 1)
        val flow = MutableStateFlow(
            listOf(
                run(
                    blockId,
                    SubagentRunRegistry.RunStatus.SUCCESS,
                    artifacts = listOf("notes.md", "report.md"),
                ),
            ),
        )
        val result = executor(flow).execute(step, "q", "r1", 1)
        assertEquals(
            listOf("notes.md", "report.md"),
            result.artifacts.map { it.relPath },
        )
    }
}

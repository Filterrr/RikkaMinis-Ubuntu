package com.openminis.app.workflow

import com.openminis.app.workflow.AcceptanceEngine.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [P3-workflow] 模板校验、参数替换、运行推进、恢复与权限指纹。
 *
 * 最核心的三条，每条都有专门用例：
 *  1. 执行 SUCCEEDED 但验收 FAIL → **不许推进**；
 *  2. 验收 ERROR（没测成）也不许推进，且理由不能说成 FAIL；
 *  3. 非必需步骤失败 → 记录，但流水线继续。
 */
class WorkflowRunStateTest {

    private fun step(
        id: String,
        manual: Boolean = false,
        required: Boolean = true,
        query: String = "do $id",
    ) = WorkflowModel.Step(
        id = id,
        title = id,
        queryTemplate = query,
        manual = manual,
        required = required,
    )

    private fun def(vararg steps: WorkflowModel.Step, params: List<String> = emptyList()) =
        WorkflowModel.Definition(steps.toList(), params)

    private fun outcome(
        id: String,
        execution: WorkflowModel.RunState = WorkflowModel.RunState.SUCCEEDED,
        acceptance: WorkflowModel.AcceptanceState = WorkflowModel.AcceptanceState.PASS,
    ) = WorkflowModel.StepOutcome(id, execution, acceptance)

    // ---- 校验 ------------------------------------------------------------

    @Test
    fun `empty template is invalid`() {
        assertTrue(def().validate().isNotEmpty())
    }

    @Test
    fun `duplicate step ids are rejected`() {
        val problems = def(step("a"), step("a")).validate()
        assertTrue(problems.any { it.contains("duplicate") })
    }

    @Test
    fun `manual step cannot declare checks`() {
        val s = WorkflowModel.Step(
            id = "m", title = "m", queryTemplate = "q", manual = true,
            checks = listOf(AcceptanceEngine.Check("c", Kind.FILE_EXISTS, "", "a.txt")),
        )
        assertTrue(def(s).validate().any { it.contains("manual") })
    }

    @Test
    fun `a declared param must actually be used`() {
        val problems = def(step("a", query = "no placeholders"), params = listOf("topic")).validate()
        assertTrue(problems.any { it.contains("never used") })
        assertTrue(def(step("a", query = "research {{topic}}"), params = listOf("topic")).validate().isEmpty())
    }

    // ---- 参数 ------------------------------------------------------------

    @Test
    fun `render replaces only supplied params and leaves others literal`() {
        val rendered = WorkflowModel.render("a {{x}} b {{y}}", mapOf("x" to "1"))
        assertEquals("a 1 b {{y}}", rendered)
    }

    @Test
    fun `missing params are reported instead of running with blanks`() {
        val d = def(step("a", query = "{{topic}}"), params = listOf("topic", "depth"))
        assertEquals(listOf("topic", "depth"), WorkflowModel.missingParams(d, emptyMap()))
        assertEquals(listOf("depth"), WorkflowModel.missingParams(d, mapOf("topic" to "ai")))
        assertTrue(WorkflowModel.missingParams(d, mapOf("topic" to "ai", "depth" to "3")).isEmpty())
    }

    // ---- 推进 ------------------------------------------------------------

    @Test
    fun `first unfinished step is next`() {
        val d = def(step("a"), step("b"))
        val advance = WorkflowModel.advance(d, emptyList())
        assertTrue(advance is WorkflowModel.Advance.Next)
        assertEquals("a", (advance as WorkflowModel.Advance.Next).step.id)
    }

    @Test
    fun `pending and ready database rows are executable before their first result`() {
        for (state in listOf(WorkflowModel.RunState.PENDING, WorkflowModel.RunState.READY)) {
            val decision = WorkflowModel.advance(def(step("a"), step("b")), listOf(
                outcome("a", state, WorkflowModel.AcceptanceState.NOT_RUN),
                outcome("b", WorkflowModel.RunState.PENDING, WorkflowModel.AcceptanceState.NOT_RUN),
            ))
            assertEquals("a", (decision as WorkflowModel.Advance.Next).step.id)
        }
    }

    @Test
    fun `completed first step exposes the next pending row`() {
        val decision = WorkflowModel.advance(def(step("a"), step("b")), listOf(
            outcome("a"), outcome("b", WorkflowModel.RunState.PENDING, WorkflowModel.AcceptanceState.NOT_RUN),
        ))
        assertEquals("b", (decision as WorkflowModel.Advance.Next).step.id)
    }

    @Test
    fun `optional pending step runs instead of being skipped`() {
        val decision = WorkflowModel.advance(def(step("a", required = false), step("b")), listOf(
            outcome("a", WorkflowModel.RunState.PENDING, WorkflowModel.AcceptanceState.NOT_RUN),
        ))
        assertEquals("a", (decision as WorkflowModel.Advance.Next).step.id)
    }

    @Test
    fun `optional running step cannot be skipped or restarted`() {
        for (state in listOf(WorkflowModel.RunState.RUNNING, WorkflowModel.RunState.WAITING_USER)) {
            val decision = WorkflowModel.advance(def(step("a", required = false), step("b")), listOf(
                outcome("a", state, WorkflowModel.AcceptanceState.NOT_RUN),
            ))
            assertTrue(decision is WorkflowModel.Advance.Blocked)
        }
    }

    @Test
    fun `initial execution state with an existing failure is not a fresh step`() {
        for (state in listOf(WorkflowModel.RunState.PENDING, WorkflowModel.RunState.READY)) {
            val decision = WorkflowModel.advance(def(step("a")), listOf(
                outcome("a", state, WorkflowModel.AcceptanceState.FAIL),
            ))
            assertTrue(decision is WorkflowModel.Advance.Blocked)
        }
    }

    @Test
    fun `all steps passing yields Done`() {
        val d = def(step("a"), step("b"))
        val advance = WorkflowModel.advance(d, listOf(outcome("a"), outcome("b")))
        assertEquals(WorkflowModel.Advance.Done, advance)
    }

    @Test
    fun `execution success with acceptance failure MUST NOT advance`() {
        val d = def(step("a"), step("b"))
        val advance = WorkflowModel.advance(
            d,
            listOf(outcome("a", WorkflowModel.RunState.SUCCEEDED, WorkflowModel.AcceptanceState.FAIL)),
        )
        assertTrue("this is the core invariant", advance is WorkflowModel.Advance.Blocked)
        val blocked = advance as WorkflowModel.Advance.Blocked
        assertEquals("a", blocked.failedStepId)
        assertTrue(blocked.reason.contains("acceptance"))
    }

    @Test
    fun `acceptance error blocks and says it is not a failure`() {
        val d = def(step("a"))
        val advance = WorkflowModel.advance(
            d,
            listOf(outcome("a", WorkflowModel.RunState.SUCCEEDED, WorkflowModel.AcceptanceState.ERROR)),
        )
        assertTrue(advance is WorkflowModel.Advance.Blocked)
        val reason = (advance as WorkflowModel.Advance.Blocked).reason
        assertTrue("reason must distinguish ERROR from FAIL", reason.contains("ERROR ≠ FAIL"))
    }

    @Test
    fun `failed execution blocks even without checks`() {
        val d = def(step("a"))
        val advance = WorkflowModel.advance(
            d,
            listOf(outcome("a", WorkflowModel.RunState.FAILED, WorkflowModel.AcceptanceState.NOT_RUN)),
        )
        assertTrue(advance is WorkflowModel.Advance.Blocked)
    }

    @Test
    fun `optional step failure is recorded but the run continues`() {
        val d = def(step("a"), step("b"))
        val advance = WorkflowModel.advance(
            d,
            listOf(
                outcome("a", WorkflowModel.RunState.SUCCEEDED, WorkflowModel.AcceptanceState.FAIL),
                outcome("b"),
            ),
        )
        // a 是必需 → 挡；把它设为非必需才继续。
        assertTrue(advance is WorkflowModel.Advance.Blocked)

        val optional = def(
            WorkflowModel.Step("a", "a", "do a", required = false),
            step("b"),
        )
        val advanced = WorkflowModel.advance(
            optional,
            listOf(
                outcome("a", WorkflowModel.RunState.SUCCEEDED, WorkflowModel.AcceptanceState.FAIL),
                outcome("b"),
            ),
        )
        assertEquals(WorkflowModel.Advance.Done, advanced)
    }

    @Test
    fun `not-run acceptance does not block a successful execution`() {
        // 没配检查的步骤：执行成功即视为完成（不是"验收通过"，只是没检查可跑）。
        val d = def(step("a"))
        val advance = WorkflowModel.advance(
            d,
            listOf(outcome("a", WorkflowModel.RunState.SUCCEEDED, WorkflowModel.AcceptanceState.NOT_RUN)),
        )
        assertEquals(WorkflowModel.Advance.Done, advance)
    }

    @Test
    fun `checking is treated as not finished`() {
        val d = def(step("a"))
        val advance = WorkflowModel.advance(
            d,
            listOf(outcome("a", WorkflowModel.RunState.SUCCEEDED, WorkflowModel.AcceptanceState.CHECKING)),
        )
        assertTrue(advance is WorkflowModel.Advance.Blocked)
    }

    // ---- 人工节点 ---------------------------------------------------------

    @Test
    fun `manual step waits for the user until approved`() {
        val d = def(step("a"), step("m", manual = true), step("b"))
        val waiting = WorkflowModel.advance(d, listOf(outcome("a")), emptySet())
        assertTrue(waiting is WorkflowModel.Advance.WaitUser)
        assertEquals("m", (waiting as WorkflowModel.Advance.WaitUser).step.id)

        val after = WorkflowModel.advance(d, listOf(outcome("a")), setOf("m"))
        assertTrue(after is WorkflowModel.Advance.Next)
        assertEquals("b", (after as WorkflowModel.Advance.Next).step.id)
    }

    @Test
    fun `manual step does not become next while an earlier step is still open`() {
        val d = def(step("a"), step("m", manual = true))
        val advance = WorkflowModel.advance(d, emptyList())
        assertTrue(advance is WorkflowModel.Advance.Next)
        assertEquals("a", (advance as WorkflowModel.Advance.Next).step.id)
    }

    // ---- 恢复 ------------------------------------------------------------

    @Test
    fun `process death with side effects becomes INTERRUPTED not READY`() {
        assertEquals(
            WorkflowModel.RunState.INTERRUPTED,
            WorkflowModel.recoverAfterProcessDeath(WorkflowModel.RunState.RUNNING, hadSideEffects = true),
        )
        assertEquals(
            WorkflowModel.RunState.READY,
            WorkflowModel.recoverAfterProcessDeath(WorkflowModel.RunState.RUNNING, hadSideEffects = false),
        )
        // 终态不因重启改变。
        assertEquals(
            WorkflowModel.RunState.SUCCEEDED,
            WorkflowModel.recoverAfterProcessDeath(WorkflowModel.RunState.SUCCEEDED, hadSideEffects = true),
        )
    }

    // ---- 权限指纹 ---------------------------------------------------------

    @Test
    fun `changed permission fingerprint forbids auto run`() {
        assertTrue(WorkflowModel.canAutoRun("fp-a", "fp-a"))
        assertFalse(WorkflowModel.canAutoRun("fp-a", "fp-b"))
        // 缺指纹也不能自动跑 —— 说不清当时权限形状就不该替用户做决定。
        assertFalse(WorkflowModel.canAutoRun(null, "fp-a"))
        assertFalse(WorkflowModel.canAutoRun("", ""))
        assertFalse(WorkflowModel.canAutoRun("fp-a", null))
    }

    // ---- 枚举降级 ---------------------------------------------------------

    @Test
    fun `unknown persisted enum values degrade instead of crashing`() {
        assertEquals(WorkflowModel.RunState.PENDING, WorkflowModel.RunState.fromWire("garbage"))
        assertEquals(WorkflowModel.RunState.SUCCEEDED, WorkflowModel.RunState.fromWire("succeeded"))
        assertEquals(WorkflowModel.AcceptanceState.NOT_RUN, WorkflowModel.AcceptanceState.fromWire(null))
        assertEquals(WorkflowModel.AcceptanceState.PASS, WorkflowModel.AcceptanceState.fromWire("PASS"))
    }

    @Test
    fun `definition hash is stable and changes with content`() {
        val a = def(step("a", query = "q1"))
        val b = def(step("a", query = "q1"))
        val c = def(step("a", query = "q2"))
        assertEquals(WorkflowModel.definitionSha256(a), WorkflowModel.definitionSha256(b))
        assertFalse(WorkflowModel.definitionSha256(a) == WorkflowModel.definitionSha256(c))
    }
}
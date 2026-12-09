package com.openminis.app.workflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [P3-workflow] 删除模板的判定与顺序。
 *
 * 两条不变式：
 * 1. **有在途 run 必须拒绝** —— 在途 run 固定引用某个版本行，删掉版本之后
 *    它的定义解不出来，会变成一条永远打不开的死记录。
 * 2. **子表先、父表后** —— 反过来中途失败会留下指向已删行的孤儿。
 *
 * 这两条都在纯逻辑层，不依赖 Room/Android 类型，所以能在裸 JVM 上跑。
 */
class WorkflowTemplateDeleteTest {

    @Test
    fun `a template with runs still in progress is refused`() {
        val d = WorkflowTemplateDeletion.decide(
            templateExists = true,
            activeRuns = 2,
            totalRuns = 5,
        )
        assertTrue(d is WorkflowTemplateDeletion.Decision.Refuse)
        val reason = (d as WorkflowTemplateDeletion.Decision.Refuse).reason
        assertTrue("理由必须说明有几条没结束：$reason", reason.contains("2"))
        assertTrue("理由必须告诉用户怎么办", reason.contains("取消"))
    }

    @Test
    fun `finished runs are cleaned up together with the template`() {
        val d = WorkflowTemplateDeletion.decide(
            templateExists = true,
            activeRuns = 0,
            totalRuns = 3,
        )
        assertTrue(d is WorkflowTemplateDeletion.Decision.Proceed)
        assertEquals(3, (d as WorkflowTemplateDeletion.Decision.Proceed).finishedRuns)
    }

    @Test
    fun `a template with no runs at all is deletable`() {
        val d = WorkflowTemplateDeletion.decide(
            templateExists = true,
            activeRuns = 0,
            totalRuns = 0,
        )
        assertEquals(0, (d as WorkflowTemplateDeletion.Decision.Proceed).finishedRuns)
    }

    @Test
    fun `a missing template is refused`() {
        val d = WorkflowTemplateDeletion.decide(
            templateExists = false,
            activeRuns = 0,
            totalRuns = 0,
        )
        assertTrue(d is WorkflowTemplateDeletion.Decision.Refuse)
    }

    @Test
    fun `delete order puts children before parents`() {
        val steps = WorkflowTemplateDeletion.DELETE_STEPS
        // 模板表必须最后：它是所有子表的外键目标。
        assertEquals("workflow_templates", steps.last())
        // 结果依赖 run，尝试也依赖 run —— 两者都要在 run 之前清掉。
        assertTrue(steps.indexOf("acceptance_results") < steps.indexOf("workflow_runs"))
        assertTrue(steps.indexOf("workflow_step_attempts") < steps.indexOf("workflow_runs"))
        // 检查按版本号存，版本又挂在模板上 —— 也要在版本之前。
        assertTrue(steps.indexOf("acceptance_checks") < steps.indexOf("workflow_template_versions"))
        assertTrue(steps.indexOf("workflow_template_versions") < steps.indexOf("workflow_templates"))
        // 六张表一张不落。
        assertEquals(6, steps.size)
        assertEquals(steps.distinct().size, steps.size)
    }

    @Test
    fun `active states are exactly the ones that still reference a version`() {
        for (s in listOf("PENDING", "READY", "RUNNING", "WAITING_USER")) {
            assertTrue("$s 依赖版本行存活", WorkflowTemplateDeletion.isActiveState(s))
        }
        for (s in listOf("SUCCEEDED", "FAILED", "CANCELLED", "INTERRUPTED", null, "")) {
            assertFalse("$s 是终态，不该挡住删除", WorkflowTemplateDeletion.isActiveState(s))
        }
        // 大小写/空白容错：DB 里存的是 TEXT，旧版本可能写过小写。
        assertTrue(WorkflowTemplateDeletion.isActiveState(" running "))
    }
}

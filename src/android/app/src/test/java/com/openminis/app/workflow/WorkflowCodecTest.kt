package com.openminis.app.workflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [P3-workflow] 模板编解码往返。
 *
 * 重点是**round-trip 不能丢东西**：任务模板里有换行和 tab，验收 spec 里有
 * 空格。丢了其中任何一个，用户存好的模板重开就成了另一份东西。
 */
class WorkflowCodecTest {

    private fun sample() = WorkflowModel.Definition(
        steps = listOf(
            WorkflowModel.Step(
                id = "research",
                title = "Research",
                queryTemplate = "研究 {{topic}}\n第二行\t带制表符",
                agent = "researcher",
                capabilities = "shell,file_read",
                checks = listOf(
                    AcceptanceEngine.Check(
                        "notes_exist", AcceptanceEngine.Kind.FILE_EXISTS, "", "notes.md",
                    ),
                    AcceptanceEngine.Check(
                        "notes_json", AcceptanceEngine.Kind.JSON_ASSERT,
                        "path=status type=string equals=ok", "notes.json", required = false,
                    ),
                ),
            ),
            WorkflowModel.Step(
                id = "approve",
                title = "Approve",
                queryTemplate = "wait",
                manual = true,
                required = false,
            ),
            WorkflowModel.Step(
                id = "report",
                title = "Report",
                queryTemplate = "写报告：{{topic}}",
                checks = listOf(
                    AcceptanceEngine.Check(
                        "csv", AcceptanceEngine.Kind.CSV_SHAPE, "header=a,b rows=1", "data.csv",
                    ),
                ),
            ),
        ),
        params = listOf("topic"),
    )

    @Test
    fun `round trip preserves every field`() {
        val original = sample()
        val text = WorkflowCodec.encode(original)
        val decoded = WorkflowCodec.decode(text)
        assertNotNull(decoded)
        assertEquals(original.params, decoded!!.params)
        assertEquals(original.steps.size, decoded.steps.size)

        val research = decoded.steps.first()
        // 换行与制表符必须原样回来 —— 这是 query 用长度前缀而不是转义的原因。
        assertEquals("研究 {{topic}}\n第二行\t带制表符", research.queryTemplate)
        assertEquals("researcher", research.agent)
        assertEquals("shell,file_read", research.capabilities)
        assertEquals(2, research.checks.size)
        assertEquals("notes.json", research.checks[1].relPath)
        assertEquals("path=status type=string equals=ok", research.checks[1].spec)
        assertTrue(!research.checks[1].required)

        val approve = decoded.steps[1]
        assertTrue("manual flag", approve.manual)
        assertTrue("required flag", !approve.required)

        val report = decoded.steps[2]
        assertEquals("写报告：{{topic}}", report.queryTemplate)
        assertEquals(AcceptanceEngine.Kind.CSV_SHAPE, report.checks.single().kind)
    }

    @Test
    fun `definition hash survives a round trip`() {
        val original = sample()
        val decoded = WorkflowCodec.decode(WorkflowCodec.encode(original))!!
        assertEquals(
            WorkflowModel.definitionSha256(original),
            WorkflowModel.definitionSha256(decoded),
        )
    }

    @Test
    fun `unknown magic or directive is rejected not guessed`() {
        assertNull(WorkflowCodec.decode("v2\nend\n"))
        assertNull(WorkflowCodec.decode("workflow-def-v1\nbogus\tthing\nend\n"))
        assertNull(WorkflowCodec.decode(""))
    }

    @Test
    fun `truncated definition is rejected`() {
        val text = WorkflowCodec.encode(sample())
        // 砍掉结尾的 end\n：缺终止标记 = 结构不完整。
        assertNull(WorkflowCodec.decode(text.removeSuffix("end\n")))
    }

    @Test
    fun `multiline query length prefix is exact`() {
        val d = WorkflowModel.Definition(
            steps = listOf(
                WorkflowModel.Step(
                    id = "s", title = "s",
                    queryTemplate = "line1\nline2\nline3",
                ),
            ),
        )
        val decoded = WorkflowCodec.decode(WorkflowCodec.encode(d))!!
        assertEquals("line1\nline2\nline3", decoded.steps.single().queryTemplate)
    }
}
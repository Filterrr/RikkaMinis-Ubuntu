package com.openminis.app.conversation

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁死主 agent 工作记忆的提取契约。
 *
 * 这套东西的全部价值在于「压缩后不丢关键事实」。所以测试重点不是格式好看，
 * 而是：用户约束必须留下、错误必须留下、路径必须留下、摘要里不能出现编造内容。
 */
class WorkingMemoryTest {

    private fun user(text: String) = LLMMessage(LLMMessage.Role.USER, text)

    private fun assistant(text: String, parts: List<AgentContentPart> = emptyList()) =
        LLMMessage(LLMMessage.Role.ASSISTANT, text, contentParts = parts, dbMessageId = "assistant-source")

    private fun toolResult(name: String, content: String, isError: Boolean) =
        AgentContentPart.ToolResult(id = "t-$name", name = name, content = content, isError = isError)

    @Test
    fun `user constraints survive compaction`() {
        val notes = WorkingMemory.extract(
            listOf(
                user("帮我重构这个解析器"),
                user("不要修改 public API，必须保持向后兼容"),
                assistant("好的，我开始读代码。"),
            ),
        )
        val rendered = WorkingMemory.render(notes)
        assertTrue("用户约束必须被保留: $rendered", rendered.contains("不要修改 public API"))
    }

    @Test
    fun `tool errors are captured as dead ends`() {
        val notes = WorkingMemory.extract(
            listOf(
                user("跑一下测试"),
                assistant(
                    "",
                    listOf(toolResult("shell_execute", "error: command not found: gradle", true)),
                ),
                assistant("gradle 不在 PATH 里，改用本地 kotlinc 编译。"),
            ),
        )
        val rendered = WorkingMemory.render(notes)
        assertTrue("失败命令必须被记住: $rendered", rendered.contains("command not found"))
        assertTrue("失败工具名要带上: $rendered", rendered.contains("shell_execute"))
    }

    @Test
    fun `file paths mentioned anywhere become anchors`() {
        val notes = WorkingMemory.extract(
            listOf(
                user("改 /var/minis/workspace/app/main.py 里的入口"),
                assistant("读完了，顺便看了 src/android/app/src/main/java/Foo.kt"),
            ),
        )
        val rendered = WorkingMemory.render(notes)
        assertTrue("绝对路径必须作为锚点保留: $rendered", rendered.contains("/var/minis/workspace/app/main.py"))
        assertTrue("相对路径也要保留: $rendered", rendered.contains("src/android/app/src/main/java/Foo.kt"))
    }

    @Test
    fun `open questions are distinguished from settled facts`() {
        val notes = WorkingMemory.extract(
            listOf(
                user("这个 banner 怎么改？"),
                assistant("已确认配色方案是墨蓝灰。"),
                assistant("TODO: 还需要确认图标的圆角半径。"),
            ),
        )
        assertTrue("待办必须进 openItems", notes.openItems.any { it.contains("圆角半径") })
        assertFalse("已完成的句子不该进 openItems", notes.openItems.any { it.contains("已确认配色") })
    }

    @Test
    fun `render is deterministic for identical input`() {
        val history = listOf(
            user("固定输入，用于验证确定性"),
            assistant("中间过程。"),
        )
        assertEquals(
            WorkingMemory.render(WorkingMemory.extract(history)),
            WorkingMemory.render(WorkingMemory.extract(history)),
        )
    }

    @Test
    fun `extract never invents content absent from history`() {
        val history = "不要修改现有 public API，必须保持兼容。"
        val notes = WorkingMemory.extract(listOf(user(history)))
        val rendered = WorkingMemory.render(notes)
        // Every retained quotation must be present in its original source.
        val allText = history
        val items = rendered.lines().filter { it.trim().startsWith("- ") }
        assertTrue("至少要把用户那句约束留下来", items.isNotEmpty())
        for (line in items) {
            val body = line.trim().removePrefix("- ").trim()
            assertTrue("摘要里出现了历史中没有的内容: $body", allText.contains(body))
        }
    }

    @Test
    fun `empty history renders to blank not a header`() {
        assertEquals("", WorkingMemory.render(WorkingMemory.extract(emptyList())))
    }

    @Test
    fun `render stays under its character budget`() {
        val longHistory = (1..200).map { i ->
            user("约束 $i：必须保留这个很长的中文要求，用来撑爆预算上限，看它是不是会无限增长。")
        }
        val rendered = WorkingMemory.render(WorkingMemory.extract(longHistory))
        assertTrue("工作记忆必须自身有界，实际 ${rendered.length}", rendered.length <= 3000)
    }

    @Test
    fun `tool_use inputs contribute paths too`() {
        val notes = WorkingMemory.extract(
            listOf(
                assistant(
                    "",
                    listOf(
                        AgentContentPart.ToolUse(
                            id = "t1",
                            name = "file_write",
                            input = JSONObject().put("path", "/var/minis/workspace/notes/todo.md"),
                        ),
                    ),
                ),
            ),
        )
        assertTrue(
            "写入目标路径也是锚点",
            WorkingMemory.render(notes).contains("/var/minis/workspace/notes/todo.md"),
        )
    }
}

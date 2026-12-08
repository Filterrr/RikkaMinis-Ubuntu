package com.openminis.app.data.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-session-search-fts] 索引决策：建索引还是删旧索引。 */
class MessageSearchPlanTest {

    private val extract = { json: String ->
        // 与生产实现同形：从 parts 数组里取 text value。
        Regex("\"value\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
            .findAll(json).map { it.groupValues[1] }.joinToString("\n")
    }

    @Test
    fun `text message is indexed`() {
        val action = MessageSearchPlan.planFor(
            """[{"type":"text","value":"上下文压缩"}]""",
            extract,
        )
        assertTrue(action is MessageSearchPlan.Action.Upsert)
        action as MessageSearchPlan.Action.Upsert
        assertEquals("上 下 文 压 缩", action.body)
        assertEquals("上下文压缩", action.plain)
    }

    @Test
    fun `blank message drops the index`() {
        // 关键回归：编辑成空后旧索引必须删掉，否则还能搜到已删内容。
        assertEquals(
            MessageSearchPlan.Action.Drop,
            MessageSearchPlan.planFor("""[]""", extract),
        )
    }

    @Test
    fun `tool-only message drops the index`() {
        assertEquals(
            MessageSearchPlan.Action.Drop,
            MessageSearchPlan.planFor("""[{"type":"toolUse","value":{"name":"x"}}]""", extract),
        )
    }

    @Test
    fun `malformed json does not throw`() {
        // 解析失败降级为 Drop，而不是把整个排空批次炸掉。
        assertEquals(
            MessageSearchPlan.Action.Drop,
            MessageSearchPlan.planFor("""{"not":"an array"""", extract),
        )
    }

    @Test
    fun `plain is capped before storage`() {
        val long = "字".repeat(10_000)
        val action = MessageSearchPlan.planFor(
            """[{"type":"text","value":"$long"}]""",
            { long },
            maxPlainStore = 100,
        )
        action as MessageSearchPlan.Action.Upsert
        assertEquals(100, action.plain.length)
        // 但索引正文用完整文本（在自己的上限内），不跟着 plain 一起截。
        assertTrue(action.body.length > 100)
    }

    @Test
    fun `whitespace only text drops the index`() {
        // 生产路径里 org.json 会把 \n\t 解码成真空白，这里直接给解码后的值。
        assertEquals(
            MessageSearchPlan.Action.Drop,
            MessageSearchPlan.planFor("""[{"type":"text"}]""", { "   \n\t " }),
        )
    }
}

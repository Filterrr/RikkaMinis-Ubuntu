package com.openminis.app.data

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/desensitize-mode] 脱敏引擎的纯 JVM 测试。
 *
 * 覆盖：各类敏感内容识别 → 占位符 → 还原的闭环；同一原值复用占位符；
 * 流式还原器把跨 delta 拆开的占位符拼回来；contentParts / system prompt
 * 也走同一套会话映射。
 */
class SensitiveDataRedactorTest {

    @Test
    fun `email is replaced by a placeholder and restored verbatim`() {
        val session = SensitiveDataRedactor.Session()
        val out = session.redact("联系我：alice@example.com 谢谢")
        assertFalse("must not leak the email", out.contains("alice@example.com"))
        assertTrue("placeholder expected, got: $out", out.contains("[REDACTED_1]"))
        assertEquals("联系我：alice@example.com 谢谢", session.restore(out))
    }

    @Test
    fun `same original maps to the same placeholder within one session`() {
        val session = SensitiveDataRedactor.Session()
        val out = session.redact("a@b.com and again a@b.com")
        val placeholders = Regex("\\[REDACTED_\\d+]").findAll(out).map { it.value }.toList()
        assertEquals(2, placeholders.size)
        assertEquals(placeholders[0], placeholders[1])
        assertEquals(1, session.count)
    }

    @Test
    fun `phone number is masked and restored`() {
        val session = SensitiveDataRedactor.Session()
        val out = session.redact("手机号 13812345678")
        assertFalse(out.contains("13812345678"))
        assertEquals("手机号 13812345678", session.restore(out))
    }

    @Test
    fun `api key and jwt are masked`() {
        val session = SensitiveDataRedactor.Session()
        val out = session.redact("key=sk-proj-abcdefghijklmnopqrstuvwx token=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcdef")
        assertFalse("openai key leaked", out.contains("sk-proj-abcdefghijklmnopqrstuvwx"))
        assertFalse("jwt leaked", out.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertEquals(2, session.count)
    }

    @Test
    fun `invalid bank card does not trigger a false positive`() {
        val session = SensitiveDataRedactor.Session()
        val text = "order 1234567890123"
        val out = session.redact(text)
        assertEquals(text, out)
        assertFalse(session.changed)
    }

    @Test
    fun `text without sensitive content is returned unchanged and session stays clean`() {
        val session = SensitiveDataRedactor.Session()
        val text = "普通的一段话，没有任何敏感信息。"
        assertEquals(text, session.redact(text))
        assertFalse(session.changed)
    }

    @Test
    fun `restore leaves non-placeholder text untouched`() {
        val session = SensitiveDataRedactor.Session()
        session.redact("alice@example.com")
        assertEquals("no placeholders here", session.restore("no placeholders here"))
        assertEquals("", session.restore(""))
    }

    @Test
    fun `streaming restorer stitches a placeholder split across deltas`() {
        val session = SensitiveDataRedactor.Session()
        session.redact("alice@example.com")
        val restorer = SensitiveDataRedactor.StreamingRestorer(session)
        val out1 = restorer.push("邮箱是 [REDA")
        val out2 = restorer.push("CTED_1] 谢谢")
        val tail = restorer.flush()
        assertEquals("邮箱是 alice@example.com 谢谢", out1 + out2 + tail)
    }

    @Test
    fun `streaming restorer passes through ordinary text immediately`() {
        val session = SensitiveDataRedactor.Session()
        session.redact("alice@example.com")
        val restorer = SensitiveDataRedactor.StreamingRestorer(session)
        assertEquals("hello ", restorer.push("hello "))
        assertEquals("world", restorer.push("world"))
        assertEquals("", restorer.flush())
    }

    @Test
    fun `streaming restorer flushes an unterminated placeholder tail`() {
        val session = SensitiveDataRedactor.Session()
        session.redact("alice@example.com")
        val restorer = SensitiveDataRedactor.StreamingRestorer(session)
        assertEquals("x ", restorer.push("x [REDACTED_"))
        assertEquals("[REDACTED_", restorer.flush())
    }

    @Test
    fun `protect redacts messages, contentParts and the system prompt`() {
        val msg = LLMMessage(
            role = LLMMessage.Role.USER,
            content = "我的邮箱 alice@example.com",
            contentParts = listOf(
                AgentContentPart.Text("来自 bob@example.org 的问候"),
                AgentContentPart.ToolResult(
                    id = "t1",
                    name = "shell_execute",
                    content = "PHONE=13812345678",
                ),
            ),
        )
        val protected = SensitiveDataRedactor.protect(listOf(msg), "system for carol@example.net")
        val text = protected.messages.single()
        assertFalse(text.content.contains("alice@example.com"))
        assertFalse((text.contentParts[0] as AgentContentPart.Text).text.contains("bob@example.org"))
        assertFalse((text.contentParts[1] as AgentContentPart.ToolResult).content.contains("13812345678"))
        assertFalse(protected.systemPrompt.orEmpty().contains("carol@example.net"))
        assertTrue(protected.systemPrompt.orEmpty().contains(SensitiveDataRedactor.SYSTEM_NOTE))
        // 还原闭环
        assertEquals("我的邮箱 alice@example.com", protected.session.restore(text.content))
    }

    @Test
    fun `protect adds no system note when nothing matched`() {
        val msg = LLMMessage(role = LLMMessage.Role.USER, content = "hello")
        val protected = SensitiveDataRedactor.protect(listOf(msg), "sys")
        assertEquals("sys", protected.systemPrompt)
        assertFalse(protected.session.changed)
    }

    @Test
    fun `tool use input json is redacted and restorable`() {
        val msg = LLMMessage(
            role = LLMMessage.Role.ASSISTANT,
            content = "",
            contentParts = listOf(
                AgentContentPart.ToolUse(
                    id = "u1",
                    name = "send_mail",
                    input = JSONObject().put("to", "alice@example.com"),
                ),
            ),
        )
        val protected = SensitiveDataRedactor.protect(listOf(msg), null)
        val part = protected.messages.single().contentParts.single() as AgentContentPart.ToolUse
        assertFalse(part.input.toString().contains("alice@example.com"))
        val restored = protected.session.restoreJson(part.input)
        assertEquals("alice@example.com", restored.getString("to"))
    }
}

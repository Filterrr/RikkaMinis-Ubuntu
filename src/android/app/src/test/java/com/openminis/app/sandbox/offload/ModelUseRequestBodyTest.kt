package com.openminis.app.sandbox.offload

import com.openminis.app.data.SensitiveDataRedactor
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ModelUseRequestBodyTest {
    private val address = "sample" + "@" + "example.org"
    private val phone = 138L * 100_000_000 + 12_345_678
    private val literal = SensitiveDataRedactor.PLACEHOLDER_PREFIX + "1]"

    @Test fun `both body modes protect custom values without touching originals or double processing`() {
        for (replace in listOf(false, true)) {
            val session = SensitiveDataRedactor.Session()
            val token = session.redact(address)
            val messages = listOf(LLMMessage(LLMMessage.Role.USER, token))
            val nested = JSONObject().put("prompt", address).put("literal", literal)
            val body = buildPassthroughBody(
                replace, mapOf("model" to "custom", "options" to nested), "fixed", messages, null, 128, session,
            )!!
            assertFalse(body.toString().contains(address))
            assertEquals(address, nested.getString("prompt"))
            assertEquals(token, body.getJSONObject("options").getString("prompt"))
            assertEquals(literal, session.restoreJson(body).getJSONObject("options").getString("literal"))
            assertEquals(if (replace) "custom" else "fixed", body.getString("model"))
            if (replace) assertFalse(body.has("messages"))
            else assertEquals(token, body.getJSONArray("messages").getJSONObject(0).getString("content"))
        }
    }

    @Test fun `overridden messages use the same session and disabled mode is a pass through`() {
        val data = JSONArray().put(JSONObject().put("content", address))
        for (session in listOf(null, SensitiveDataRedactor.Session())) {
            val body = buildPassthroughBody(false, mapOf("messages" to data), "m", emptyList(), null, 1, session)!!
            assertEquals(session == null, body.toString().contains(address))
            val original = session?.restoreJson(body) ?: body
            assertEquals(address, original.getJSONArray("messages").getJSONObject(0).getString("content"))
        }
        assertNull(buildPassthroughBody(true, emptyMap(), "m", emptyList(), null, 1, null))
    }

    @Test fun `tool argument number and equal string remain distinct through serialized history`() {
        val array = JSONArray().put(phone).put(phone.toString()).put(JSONObject.NULL).put(true).put(123)
        val original = JSONObject().put("items", array).put("nested", JSONObject().put("value", phone))
        val msg = LLMMessage(LLMMessage.Role.ASSISTANT, "", contentParts = listOf(
            AgentContentPart.ToolUse("id", "demo", original),
        ))
        val request = SensitiveDataRedactor.protect(listOf(msg), null)
        val input = (request.messages.single().contentParts.single() as AgentContentPart.ToolUse).input
        val wire = JSONObject(input.toString())
        val tokens = wire.getJSONArray("items")
        assertTrue(tokens.get(0) is String)
        assertNotEquals(tokens.get(0), tokens.get(1))
        assertFalse(wire.toString().contains(phone.toString()))
        assertEquals(phone, array.get(0))
        val restored = request.session.restoreJson(wire)
        val result = restored.getJSONArray("items")
        assertEquals(phone, result.get(0))
        assertEquals(phone.toString(), result.get(1))
        assertTrue(result.isNull(2))
        assertEquals(true, result.get(3))
        assertEquals(123, result.get(4))
        assertEquals(phone, restored.getJSONObject("nested").get("value"))
    }

    @Test fun `json text preserves number type and does not drop trailing prose`() {
        val session = SensitiveDataRedactor.Session()
        val wire = SensitiveDataRedactor.redactJsonText(session, JSONArray().put(phone).toString())
        assertTrue(JSONArray(wire).get(0) is String)
        assertEquals(phone, JSONArray(session.transformJsonText(wire, restoring = true)).get(0))
        val prose = "{} text: $address"
        assertEquals(prose, session.restore(SensitiveDataRedactor.redactJsonText(session, prose)))
    }

    @Test fun `literal markers before or after a generated marker survive all stream splits`() {
        val session = SensitiveDataRedactor.Session()
        val text = "$literal $address $literal"
        val masked = session.redact(text)
        assertEquals(text, session.restore(masked))
        val generated = session.redact(address)
        assertNotEquals(literal, generated)
        val secondField = "$generated, $address"
        val encoded = session.redact(secondField)
        for (i in 0..encoded.length) {
            val stream = SensitiveDataRedactor.StreamingRestorer(session)
            assertEquals(secondField, stream.push(encoded.take(i)) + stream.push(encoded.drop(i)) + stream.flush())
        }
    }
}

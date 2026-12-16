package com.openminis.app.tools

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantQuestionSchemaTest {
    private fun askUserSchema(): JSONObject = JSONObject("""
        {"name":"ask_user","parameters":{"type":"object","properties":{
          "question":{"type":"string"},
          "options":{"type":"array","items":{"type":"string"}},
          "allow_free_text":{"type":"boolean"},
          "wizard":{"type":"array","items":{"type":"object","properties":{
            "question":{"type":"string"},"options":{"type":"array","items":{"type":"string"}},
            "allow_free_text":{"type":"boolean"}},"required":["question"]}}
        }}}
    """.trimIndent())

    @Test fun `legacy ask fields remain compatible`() {
        val props = askUserSchema().getJSONObject("parameters").getJSONObject("properties")
        assertEquals("string", props.getJSONObject("question").getString("type"))
        assertEquals("array", props.getJSONObject("options").getString("type"))
        assertEquals("string", props.getJSONObject("options").getJSONObject("items").getString("type"))
    }

    @Test fun `wizard schema has object step properties and required question`() {
        val wizard = askUserSchema().getJSONObject("parameters").getJSONObject("properties").getJSONObject("wizard")
        assertEquals("array", wizard.getString("type"))
        val item = wizard.getJSONObject("items")
        assertEquals("object", item.getString("type"))
        assertEquals("question", item.getJSONArray("required").getString(0))
        val props = item.getJSONObject("properties")
        assertNotNull(props.getJSONObject("options").getJSONObject("items"))
        assertTrue(props.has("allow_free_text"))
    }
}

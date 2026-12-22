package com.openminis.app.provider.spoof

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Per-request state must survive IPC without falling back to worker caches. */
class ClientSpoofSettingsTest {
    @Test
    fun `all profiles and custom settings round trip through request json`() {
        val ids = ClientSpoofCatalog.ALL.map { it.id } + listOf("off", "custom", "unknown")
        for (id in ids) {
            val source = ClientSpoofSettings(id, "custom-cli/9.0")
            val request = JSONObject().put(ClientSpoofSettings.REQUEST_KEY, source.toJson())
            val reloaded = JSONObject(request.toString())
            assertEquals(source, ClientSpoofSettings.fromJson(
                reloaded.optJSONObject(ClientSpoofSettings.REQUEST_KEY),
            ))
        }
    }

    @Test
    fun `explicit off and empty custom ua are serialized not omitted`() {
        val json = ClientSpoofSettings().toJson()
        assertEquals("off", json.getString("profile_id"))
        assertTrue(json.has("custom_user_agent"))
        assertEquals("", json.getString("custom_user_agent"))
        assertEquals(ClientSpoofSettings(), ClientSpoofSettings.fromJson(json))
    }

    @Test
    fun `absent null and malformed snapshots fail closed`() {
        for (json in listOf(null, JSONObject(), JSONObject()
            .put("profile_id", JSONObject.NULL).put("custom_user_agent", JSONObject.NULL),
            JSONObject().put("profile_id", 123).put("custom_user_agent", true))) {
            val settings = ClientSpoofSettings.fromJson(json)
            assertEquals(ClientSpoofSettings(), settings)
            assertTrue(settings.resolveHeaders(null, ClientSpoofFamily.OPENAI).isEmpty())
        }
        for (id in listOf("", "  ", "off", "does-not-exist")) {
            assertTrue(ClientSpoofSettings(id).resolveHeaders(null, ClientSpoofFamily.OPENAI).isEmpty())
        }
    }

    @Test
    fun `snapshot does not retain mutable json references`() {
        val json = ClientSpoofSettings("custom", "cli/1").toJson()
        val settings = ClientSpoofSettings.fromJson(json)
        json.put("profile_id", "off").put("custom_user_agent", "cli/2")
        assertEquals(ClientSpoofSettings("custom", "cli/1"), settings)
        val returned = settings.toJson()
        returned.put("custom_user_agent", "cli/3")
        assertEquals("cli/1", settings.customUserAgent)
    }

    @Test
    fun `parallel run snapshots remain independent across setting changes`() {
        val codex = ClientSpoofSettings("codex")
        val off = codex.copy(profileId = "off")
        val custom = codex.copy(profileId = "custom", customUserAgent = " custom-cli/7 ")
        repeat(100) {
            assertEquals("codex_cli_rs", codex.resolveHeaders(null, ClientSpoofFamily.OPENAI).toMap()["originator"])
            assertTrue(off.resolveHeaders(null, ClientSpoofFamily.OPENAI).isEmpty())
            assertEquals(listOf("User-Agent" to "custom-cli/7"),
                custom.resolveHeaders(null, ClientSpoofFamily.OPENAI))
        }
        assertEquals("codex", codex.profileId)
    }

    @Test
    fun `snapshot resolution preserves family filter and provider override`() {
        val settings = ClientSpoofSettings("codex")
        assertTrue(settings.resolveHeaders(null, ClientSpoofFamily.ANTHROPIC).isEmpty())
        assertTrue(settings.resolveHeaders("my-client/1", ClientSpoofFamily.OPENAI).isEmpty())
        assertFalse(settings.resolveHeaders(" ", ClientSpoofFamily.OPENAI).isEmpty())
        assertTrue(ClientSpoofSettings("custom", "  ")
            .resolveHeaders(null, ClientSpoofFamily.OPENAI).isEmpty())
    }

    @Test
    fun `codex version is pinned to verified stable release and identity only`() {
        assertEquals("0.179.0", ClientSpoofCatalog.CODEX_VERSION)
        assertTrue(ClientSpoofCatalog.CODEX.userAgent.startsWith(
            "codex_cli_rs/${ClientSpoofCatalog.CODEX_VERSION} "))
        assertEquals(listOf("originator" to "codex_cli_rs"), ClientSpoofCatalog.CODEX.extraHeaders)
        assertFalse(ClientSpoofCatalog.CODEX.allHeaders.any {
            it.first.equals("OpenAI-Beta", ignoreCase = true) ||
                it.first.equals("version", ignoreCase = true)
        })
    }
}

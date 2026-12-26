package com.openminis.app.data

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/desensitize-mode] 脱敏模式的接线守卫。
 *
 * 纯逻辑由 [SensitiveDataRedactorTest] 覆盖；这里保证"开关真的连到了
 * 发往模型的出入口"，否则有个脱敏器也只是摆设：
 *  1. 设置页有开关，并且真的写 Store；
 *  2. MinisApp 启动时 call 过 init，否则冷启动后开关读不到值；
 *  3. 网关 send / stream 两条路径都在发请求前脱敏、收到回答后还原；
 *  4. minis-model-use 处理器同样覆盖。
 */
class DesensitizeModeWiringTest {

    private val settings = ProductionSources.read("ui/settings/SettingsScreen.kt")
    private val app = ProductionSources.read("MinisApp.kt")
    private val gateway = ProductionSources.read("sandbox/offload/ProviderExecutionGateway.kt")
    private val handler = ProductionSources.read("sandbox/offload/ModelUseOffloadHandler.kt")
    private val store = ProductionSources.read("data/DesensitizeModeStore.kt")

    @Test
    fun `the switch defaults to off and persists`() {
        assertTrue(store.contains("const val DEFAULT_ENABLED = false"))
        assertTrue(store.contains("putBoolean(KEY_ENABLED, value)"))
        assertTrue(store.contains("getBoolean(KEY_ENABLED, DEFAULT_ENABLED)"))
    }

    @Test
    fun `init runs at startup`() {
        assertTrue("DesensitizeModeStore.init must run early", app.contains("DesensitizeModeStore.init(this)"))
    }

    @Test
    fun `settings page exposes the toggle and writes the store`() {
        assertTrue(settings.contains("DesensitizeModeSetting()"))
        val body = settings.substringAfter("private fun DesensitizeModeSetting()")
            .substringBefore("\n}\n")
        assertTrue(body.contains("SettingsSwitchRow("))
        assertTrue(body.contains("DesensitizeModeStore.setEnabled(next)"))
        assertTrue(body.contains("DesensitizeModeStore.enabled.collectAsState()"))
    }

    @Test
    fun `gateway send redacts the request and restores the reply`() {
        val sendBody = gateway.substringAfter("suspend fun send(")
            .substringBefore("fun stream(")
        assertTrue(
            "send must consult the switch",
            sendBody.contains("DesensitizeModeStore.isEnabled"),
        )
        assertTrue(
            "send must protect messages before dispatch",
            sendBody.contains("SensitiveDataRedactor.protect(messages, systemPrompt)"),
        )
        assertTrue(
            "send must restore the reply text",
            sendBody.contains("session.restore(result.response.text)"),
        )
    }

    @Test
    fun `gateway stream redacts and restores chunk by chunk`() {
        val streamBody = gateway.substringAfter("fun stream(")
            .substringBefore("fun generateImage(")
        assertTrue("stream must consult the switch", streamBody.contains("DesensitizeModeStore.isEnabled"))
        assertTrue(
            "stream must restore split placeholders via StreamingRestorer",
            streamBody.contains("StreamingRestorer("),
        )
        assertTrue("stream must flush the restorer at the end", streamBody.contains(".flush()"))
    }

    @Test
    fun `model-use handler redacts messages and restores its output`() {
        assertTrue(handler.contains("DesensitizeModeStore.isEnabled"))
        assertTrue(handler.contains("SensitiveDataRedactor.Session()"))
        assertTrue(
            "handler must restore the non-streaming reply",
            handler.contains("desensitizeSession?.restore("),
        )
    }

    @Test
    fun `strings exist in default and zh resources`() {
        listOf("values", "values-zh").forEach { res ->
            val xml = ProductionSources.read("../../../../res/$res/strings.xml")
            listOf(
                "settings_desensitize_title",
                "settings_desensitize_subtitle",
                "settings_desensitize_footer",
            ).forEach { key ->
                assertTrue("$res is missing $key", xml.contains("name=\"$key\""))
            }
        }
    }

    @Test
    fun `the store is not consulted by unrelated paths`() {
        // 只有显式列出的入口会读开关；别的地方不该偷偷用它。
        assertFalse(
            "ChatViewModel must not bypass the gateway",
            ProductionSources.read("ui/chat/ChatViewModel.kt").contains("DesensitizeModeStore"),
        )
    }
}

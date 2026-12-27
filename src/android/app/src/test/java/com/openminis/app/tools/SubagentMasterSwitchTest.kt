package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-master-switch] Guards for the whole-subsystem on/off switch.
 *
 * The switch is only real if THREE layers agree:
 *  1. the schema hides the tools (otherwise the model sees a capability it
 *     will try to use and get refused);
 *  2. the dispatcher refuses a stale/forced call (a message composed before
 *     the flip must not spawn);
 *  3. the setting row actually writes the pref (otherwise it is decoration).
 *
 * These are source guards because the UI/VM layers do not compile in the
 * pure-JVM test pass — the same limitation the batch-2 roster test hit.
 */
class SubagentMasterSwitchTest {

    private val agentTools = ProductionSources.read("tools/AgentTools.kt")
    private val chatVm = ProductionSources.read("ui/chat/ChatViewModel.kt")
    private val settings = ProductionSources.read("ui/settings/SettingsScreen.kt")
    private val prefs = ProductionSources.read("data/SubagentFeaturePrefs.kt")
    private val app = ProductionSources.read("MinisApp.kt")

    @Test
    fun `schema hides every subagent tool behind the switch`() {
        val block = agentTools.substringAfter("if (subagentEnabled) {")
            .substringBefore("add(AgentProfiles.definition())")
        assertTrue(
            "spawn_agent must be inside the enabled branch",
            block.contains("SubagentSkill.definition("),
        )
        listOf(
            "joinDefinition()", "waitAnyDefinition()", "cancelDefinition()",
            "statusDefinition()", "steerDefinition()",
        ).forEach {
            assertTrue("$it must be inside the enabled branch", block.contains(it))
        }
        assertTrue(
            "list_agents must be inside the enabled branch",
            agentTools.contains("if (subagentEnabled) {") &&
                agentTools.indexOf("AgentProfiles.definition()") >
                agentTools.indexOf("if (subagentEnabled) {"),
        )
    }

    @Test
    fun `the switch defaults to on and persists`() {
        assertTrue(prefs.contains("const val DEFAULT = true"))
        assertTrue(prefs.contains("putBoolean(KEY_ENABLED, value)"))
        assertTrue(prefs.contains("getBoolean(KEY_ENABLED, DEFAULT)"))
        assertTrue(
            "prime must run at startup",
            app.contains("SubagentFeaturePrefs.prime(this)"),
        )
    }

    @Test
    fun `the view model passes the live value into the schema`() {
        // Both the getter and each outgoing turn must build a fresh schema.
        val getter = chatVm.substringAfter("private val agentTools: List<AgentToolDefinition>", "").trimStart()
        assertTrue(
            "agentTools must not cache the schema",
            getter.startsWith("get() = buildAgentTools(_memoryEnabled.value, _planMode.value)"),
        )
        val builder = chatVm.substringAfter("private fun buildAgentTools(", "")
            .substringBefore("\n    private fun ")
        assertTrue(
            "the shared builder must pass the live switch into makeAgentTools",
            builder.substringAfter("AgentTools.makeAgentTools(", "")
                .contains("subagentEnabled = com.openminis.app.data.SubagentFeaturePrefs.isEnabled()"),
        )
        val request = chatVm.substringAfter("val tools = buildAgentTools(memoryOn, planMode)", "")
            .substringBefore(").collect {")
        assertTrue(
            "the outgoing request must use the freshly built tools",
            request.substringAfter("streamChatTurnOffloaded(", "").contains("tools = tools,"),
        )
    }

    @Test
    fun `dispatch refuses a stale call instead of spawning`() {
        assertTrue(
            "spawn must check the switch at dispatch",
            chatVm.contains("SubagentSkill.NAME -> if (!com.openminis.app.data.SubagentFeaturePrefs.isEnabled())"),
        )
        assertTrue(
            "orchestration must check the switch at dispatch",
            chatVm.contains("-> if (!com.openminis.app.data.SubagentFeaturePrefs.isEnabled())"),
        )
        assertTrue(
            "the refusal must point at the setting",
            chatVm.contains("Sub-agent delegation is turned off in Settings"),
        )
        // The user-initiated resume is a spawn too.
        assertTrue(
            "resume must honour the switch",
            chatVm.substringAfter("fun resumeSubagentRun(")
                .substringBefore("val run =")
                .contains("SubagentFeaturePrefs.isEnabled()"),
        )
    }

    @Test
    fun `the settings row writes the pref and is wired into the page`() {
        assertTrue(settings.contains("SubagentEnabledSetting()"))
        val body = settings.substringAfter("private fun SubagentEnabledSetting()")
            .substringBefore("\n}\n")
        assertTrue(body.contains("SettingsSwitchRow("))
        assertTrue(body.contains("SubagentFeaturePrefs.setEnabled(context, next)"))
        assertTrue(body.contains("SubagentFeaturePrefs.isEnabled()"))
        // A switch, not a chevron row: the state must be visible.
        assertTrue(body.contains("checked = enabled"))
    }

    @Test
    fun `strings exist in default and zh resources`() {
        listOf("values", "values-zh").forEach { res ->
            val xml = ProductionSources.read("../../../../res/$res/strings.xml")
            listOf(
                "settings_subagent_enabled",
                "settings_subagent_enabled_subtitle",
                "settings_subagent_disabled_subtitle",
            ).forEach { key ->
                assertTrue("$res is missing $key", xml.contains("name=\"$key\""))
            }
        }
    }

    @Test
    fun `off does not kill runs already in flight`() {
        // The switch is checked only when building the schema / dispatching a
        // NEW call. Nothing in the runner's execute loop consults it, so a
        // live run finishes and journals normally.
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertFalse(
            "the runner loop must not abort live runs on the switch",
            runner.contains("SubagentFeaturePrefs.isEnabled()"),
        )
    }
}

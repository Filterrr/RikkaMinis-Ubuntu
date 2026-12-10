package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-no-spawn-confirm] 派发确认默认关闭的守卫。
 *
 * 守的是一条**很容易被"安全考虑"改回去**的契约：
 *
 * 原来的实现是每次 spawn 都无条件过一道人工闸门——park 5 分钟、不点就
 * DENY、批量派发连问 N 次。问题在于主 agent 派发子 agent 是用户在消息里
 * 自己要的协作（"你去查一下"），不是模型自主升级权限；把每次协作都卡成
 * 一次弹窗，换来的只是肌肉记忆式的"允许"，而不是真正的把关。
 *
 * 所以确认改成默认关闭的可选项。谁想逐次把关，自己在设置里打开。这里钉住
 * 四个层次，任何一层被改回去都会红：
 *  1. 存储层默认 false，且开机预热；
 *  2. Deps 默认不要求确认（没有适配器的测试/宿主不会退化成"问没人答"）；
 *  3. Runner 的闸门真的被 requiresSpawnApproval() 包住，而不是只加一个没人
 *     用的函数；
 *  4. 设置行真的写 pref，文案在中英文资源里都有。
 */
class SubagentSpawnConfirmationTest {

    private val prefs = ProductionSources.read("data/SubagentSpawnConfirmationPrefs.kt")
    private val runner = ProductionSources.read("tools/SubagentRunner.kt")
    private val chatVm = ProductionSources.read("ui/chat/ChatViewModel.kt")
    private val settings = ProductionSources.read("ui/settings/SettingsScreen.kt")
    private val app = ProductionSources.read("MinisApp.kt")

    @Test
    fun `the default is off`() {
        assertTrue(
            "默认必须是 false —— 派发是用户自己要的协作，不该默认卡弹窗",
            prefs.contains("const val DEFAULT = false"),
        )
        assertFalse(
            "别把默认值改回 true",
            prefs.contains("const val DEFAULT = true"),
        )
    }

    @Test
    fun `the pref is primed at startup`() {
        assertTrue(
            "SubagentSpawnConfirmationPrefs.prime 必须在启动时跑，否则第一次派发读到的是默认值而不是用户设置",
            app.contains("SubagentSpawnConfirmationPrefs.prime(this)"),
        )
    }

    @Test
    fun `the deps default does not ask`() {
        val block = runner.substringAfter("fun requiresSpawnApproval()")
            .substringBefore("\n\n")
        assertTrue(
            "Deps 默认不要求确认",
            block.contains("= false"),
        )
    }

    /**
     * 闸门必须真的被开关包住。只加一个 requiresSpawnApproval() 函数却仍然
     * 无条件 awaitSpawnApproval，等于什么都没改，而且看起来像改过了。
     */
    @Test
    fun `the runner gate is guarded by the switch`() {
        val gate = Regex(
            """if\s*\(\s*deps\.requiresSpawnApproval\(\)\s*&&""",
        )
        assertTrue(
            "spawn 前的人工闸门必须包在 requiresSpawnApproval() 里",
            gate.containsMatchIn(runner),
        )
        // 闸门里仍然要问一次（打开开关时是逐次确认），这是旧的正确行为。
        assertTrue(
            "开关打开时仍应走 awaitSpawnApproval",
            runner.contains("deps.awaitSpawnApproval("),
        )
    }

    @Test
    fun `the view model reads the live pref`() {
        val override = Regex(
            """override fun requiresSpawnApproval\(\): Boolean =\s*\n?\s*com\.openminis\.app\.data\.SubagentSpawnConfirmationPrefs\.isEnabled\(\)""",
        )
        assertTrue(
            "ViewModel 适配器必须把设置传进 Deps，否则 Runner 永远读默认值",
            override.containsMatchIn(chatVm),
        )
    }

    @Test
    fun `the settings row writes the pref and is wired into the page`() {
        assertTrue(
            "设置页必须渲染这一行",
            settings.contains("SubagentSpawnConfirmationSetting()"),
        )
        val body = settings.substringAfter("private fun SubagentSpawnConfirmationSetting()")
        assertTrue(body.contains("SettingsSwitchRow("))
        assertTrue(body.contains("SubagentSpawnConfirmationPrefs.setEnabled(context, next)"))
        assertTrue(body.contains("SubagentSpawnConfirmationPrefs.isEnabled()"))
        assertTrue(body.contains("checked = enabled"))
    }

    @Test
    fun `strings exist in default and zh resources`() {
        listOf("values", "values-zh").forEach { res ->
            val xml = ProductionSources.read("../../../../res/$res/strings.xml")
            listOf(
                "settings_subagent_confirm_spawn",
                "settings_subagent_confirm_spawn_on_subtitle",
                "settings_subagent_confirm_spawn_off_subtitle",
            ).forEach { key ->
                assertTrue("$res 缺 $key", xml.contains("name=\"$key\""))
            }
        }
    }

    /**
     * 信任区块的文案不能再说"每次派发都会先询问"——确认默认关闭之后那就是
     * 假话。授权表还在，但只在确认打开时生效。
     */
    @Test
    fun `the trust section no longer promises a prompt every time`() {
        val en = ProductionSources.read("../../../../res/values/strings.xml")
        val zh = ProductionSources.read("../../../../res/values-zh/strings.xml")
        assertFalse(
            "英文信任区块仍声称每次派发都会询问",
            en.contains("every sub-agent spawn asks first"),
        )
        assertFalse(
            "中文信任区块仍声称每次派发都会询问",
            zh.contains("每次启动子 agent 都会先询问"),
        )
    }
}

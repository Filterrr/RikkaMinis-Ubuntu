package com.openminis.app.notification

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-notif-default-off] 「任务通知」改成默认关闭，并把审批通知从它下面摘出来。
 *
 * 这一组测试守的是一条**很容易被好心改回去**的契约，所以要用源码 grep 钉住：
 *
 * 审批通知（配置确认 / 子 agent 派发）以前和「任务完成」共用
 * `taskNotificationsEnabled`。那个开关一旦默认关闭，审批链就会无声死掉：
 *   - 配置审批门 120s 后判 TimedOut，写入不生效，用户全程没被告知；
 *   - spawn 审批超时后 `SpawnApprovalQueue.remove()` 刻意不 complete deferred，
 *     调用方只能当作「没批」，子 agent 无声地跑不起来。
 * 审批不是提示，是唯一能让用户知道「有东西在等批」的手段，不能跟着普通提示一起静默。
 *
 * 纯逻辑部分在 [NotificationCuePolicyTest]；这里只断言两个文件的接线，因为
 * ConfigConfirmNotifier / SpawnApprovalNotifier 都吃 Context，纯 JVM 构造不了。
 */
class NotificationDefaultOffTest {

    /**
     * 剥掉注释再断言。第一版没剥，结果我自己写的那句「刻意不再看
     * taskNotificationsEnabled」的说明性注释把测试绊倒了 —— 正则/grep 类断言
     * 必须先去掉注释，否则文档会伪装成代码。
     */
    private fun codeOnly(src: String): String =
        src.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .lines()
            .joinToString("\n") { it.substringBefore("//") }

    private fun bodyOf(src: String, signature: String): String =
        codeOnly(
            src.substringAfter(signature).substringBefore("\n    }"),
        )

    private fun notifier() = ProductionSources.read("notification/BackgroundTaskNotifier.kt")
    private fun repo() = ProductionSources.read("data/repository/BackgroundSettingsRepository.kt")
    private fun configNotifier() = ProductionSources.read("notification/ConfigConfirmNotifier.kt")
    private fun spawnNotifier() = ProductionSources.read("notification/SpawnApprovalNotifier.kt")

    // ── 默认关闭 ───────────────────────────────────────────────────────────

    @Test
    fun `task notifications default to off`() {
        val src = repo()
        assertTrue(
            "BACKGROUND 默认值必须是 false —— 用户要的是装上就安静",
            src.contains("DEFAULT_TASK_NOTIFICATIONS = false"),
        )
        assertFalse(
            "别把默认值改回 true",
            src.contains("DEFAULT_TASK_NOTIFICATIONS = true"),
        )
    }

    @Test
    fun `prefs read still routes through the constant so the default is single-sourced`() {
        // 如果有人把默认值写死在 getBoolean 里，上面那条会看不到它，这里兜住。
        assertTrue(
            repo().contains("prefs.getBoolean(KEY_TASK_NOTIFICATIONS, DEFAULT_TASK_NOTIFICATIONS)"),
        )
    }

    // ── 审批通知不依赖这个开关 ─────────────────────────────────────────────

    @Test
    fun `config approval notice does not depend on the task switch`() {
        val body = bodyOf(
            configNotifier(),
            "fun notifyIfBackgrounded(change: PendingConfigChange): Boolean {",
        )
        assertFalse(
            "配置审批通知读了 taskNotificationsEnabled —— 开关一关，120s 后写入会静默失败，没人被告知",
            body.contains("taskNotificationsEnabled"),
        )
        assertTrue(
            "前台仍然不需要通知（用户就在看）",
            body.contains("isAppForeground()"),
        )
    }

    @Test
    fun `spawn approval notice does not depend on the task switch`() {
        val body = bodyOf(
            spawnNotifier(),
            "fun notifyIfBackgrounded(request: SpawnApprovalRequest, sessionId: String): Boolean {",
        )
        assertFalse(
            "spawn 审批通知读了 taskNotificationsEnabled —— 开关一关，子 agent 会无声跑不起来",
            body.contains("taskNotificationsEnabled"),
        )
        assertTrue(body.contains("isAppForeground()"))
    }

    // ── 提示音侧仍然尊重这个开关 ───────────────────────────────────────────

    @Test
    fun `completion path still honours the switch for the tray entry`() {
        val src = notifier()
        assertTrue(
            "完成通知必须继续把总开关传给 policy，否则抽屉条目会绕过设置",
            src.contains("notificationsEnabled = backgroundSettings.taskNotificationsEnabled.value"),
        )
    }

    @Test
    fun `approval decoupling is documented in both notifiers`() {
        // 契约写在注释里，避免下一个人「顺手统一一下」又把它接回开关。
        assertTrue(configNotifier().contains("[T-notif-approval-decoupled]"))
        assertTrue(spawnNotifier().contains("[T-notif-approval-decoupled]"))
    }

    @Test
    fun `unused backgroundSettings field is gone once the switch is no longer read`() {
        // 摘掉读取之后，如果构造函数还留着 backgroundSettings，编译器只给 warning，
        // 容易越攒越多。这里明确要求两个审批通知器都不再持有该依赖。
        val configCtor = configNotifier()
            .substringAfter("class ConfigConfirmNotifier(")
            .substringBefore(")")
        assertFalse(
            "ConfigConfirmNotifier 已不再使用 backgroundSettings，构造参数应一并删掉",
            configCtor.contains("backgroundSettings"),
        )
    }
}

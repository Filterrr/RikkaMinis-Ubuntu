package com.openminis.app.data

import android.content.Context
import android.content.SharedPreferences

/**
 * [feat/subagent-no-spawn-confirm] 主 agent 派发子 agent 前要不要人工确认。
 *
 * 原来的行为是**每次都问**：spawn 会 PARK 在弹窗上最多 5 分钟，用户不点就
 * 按 DENY 处理。对"我自己让它去干"这种正常协作来说，这就是纯摩擦——用户
 * 刚在一条消息里说"你去查一下"，转头还要再点一次允许，而且连点三次就被
 * 当成拒绝，模型只能回一句"用户不同意"。默认改成**不确认**，需要把关的人
 * 自己在设置里打开。
 *
 * 语义：
 *  - OFF（默认）：直接放行，`spawn_agent` 不再弹窗、不发通知、不占用
 *    5 分钟等待。always-allow 授权表在这条路径上完全不参与判定；
 *  - ON：恢复旧行为——每个 spawn 问一次，可在对话框里选"始终允许"，
 *    授权按工具集指纹绑定，权限变了会重新问。
 *
 * 和 [SubagentFeaturePrefs] 的区别：那个是整个子 agent 子系统的总开关，
 * 关掉连工具都从 schema 里删掉；这个只管"派发前要不要问一句"。
 *
 * 实现形状照抄 [SubagentFeaturePrefs]：prime 抓一次 context 预热缓存，
 * 之后 tools/VM 层用无 context 的 [isEnabled] 读取；切换在下一次派发时
 * 生效，不用重启。
 */
object SubagentSpawnConfirmationPrefs {
    const val PREFS = "minis_subagent_spawn_confirmation_prefs"
    const val KEY_ENABLED = "enabled"

    /** 默认不确认——派发是用户自己要的协作，不该每次都卡一道弹窗。 */
    const val DEFAULT = false

    @Volatile
    private var cachedEnabled: Boolean = DEFAULT

    @Volatile
    private var primed = false

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 抓 context 预热缓存。在 MinisApp.onCreate 调一次。 */
    fun prime(context: Context) {
        cachedEnabled = prefs(context).getBoolean(KEY_ENABLED, DEFAULT)
        primed = true
    }

    /** 无 context 读取，给 tools / ViewModel 层用。 */
    fun isEnabled(): Boolean = cachedEnabled

    /** 落盘并预热缓存。下一次派发生效。 */
    fun setEnabled(context: Context, value: Boolean) {
        cachedEnabled = value
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /** 测试用：本进程是否跑过 [prime]。 */
    fun isPrimed(): Boolean = primed
}

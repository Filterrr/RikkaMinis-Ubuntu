package com.openminis.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [feat/desensitize-mode] 「脱敏模式」总开关的持久化。
 *
 * 默认 OFF —— 这是用户主动开启的能力（"可在设置中开启"）。开启后
 * [ProviderExecutionGateway] 在请求送达 :modelservice 之前套用
 * [SensitiveDataRedactor]，回答回来时再还原占位符。
 *
 * 和 [EnvVarPrivacyStore] 一样用 SharedPreferences + StateFlow：
 *  - [init] 在 MinisApp.onCreate 调一次；
 *  - [isEnabled] 是无 Context 热路径读（网关每个请求都会读）；
 *  - [setEnabled] 先热缓存后落盘，UI 开关立即生效。
 */
object DesensitizeModeStore {
    private const val PREFS = "desensitize_mode"
    private const val KEY_ENABLED = "enabled"
    const val DEFAULT_ENABLED = false

    private var prefs: SharedPreferences? = null

    private val _enabled = MutableStateFlow(DEFAULT_ENABLED)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** 热路径读：网关发请求前调用。 */
    val isEnabled: Boolean get() = _enabled.value

    /** 由 MinisApp.onCreate 调用；幂等。 */
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _enabled.value = p.getBoolean(KEY_ENABLED, DEFAULT_ENABLED)
    }

    /** UI 开关；立即持久化。 */
    fun setEnabled(value: Boolean) {
        prefs?.edit()?.putBoolean(KEY_ENABLED, value)?.apply()
        _enabled.value = value
    }
}

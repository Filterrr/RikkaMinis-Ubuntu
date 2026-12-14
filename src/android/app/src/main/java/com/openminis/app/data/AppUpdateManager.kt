package com.openminis.app.data

import android.content.Context
import android.content.SharedPreferences
import com.openminis.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex

/** 只在主界面活着时查版本。手动和自动共用一把锁，别同时轰 GitHub。 */
object AppUpdateManager {
    private const val PREFS = "app_update_settings"
    private const val KEY_AUTO_CHECK = "auto_check_enabled"
    private const val KEY_LAST_CHECK = "last_check_at_ms"
    private const val KEY_LAST_VERSION = "last_check_version_code"
    private val checkLock = Mutex()
    private var prefs: SharedPreferences? = null

    data class State(
        val autoCheckEnabled: Boolean = AutoUpdatePolicy.DEFAULT_ENABLED,
        val isChecking: Boolean = false,
        val lastCheckAtMs: Long = 0L,
        val result: UpdateChecker.CheckResult? = null,
        val updatePrompt: UpdateChecker.CheckResult.UpdateAvailable? = null,
    )

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val store = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = store
        mutableState.update {
            it.copy(
                autoCheckEnabled = store.getBoolean(KEY_AUTO_CHECK, AutoUpdatePolicy.DEFAULT_ENABLED),
                lastCheckAtMs = store.getLong(KEY_LAST_CHECK, 0L),
            )
        }
    }

    fun setAutoCheckEnabled(context: Context, enabled: Boolean) {
        init(context)
        prefs!!.edit().putBoolean(KEY_AUTO_CHECK, enabled).apply()
        mutableState.update { it.copy(autoCheckEnabled = enabled, updatePrompt = null) }
    }

    fun dismissPrompt() {
        mutableState.update { it.copy(updatePrompt = null) }
    }

    /** 自动失败静默，手动结果留在关于页；两种检查都不会下载或安装 APK。 */
    suspend fun check(context: Context, automatic: Boolean = false) {
        init(context)
        if (!checkLock.tryLock()) return
        try {
            val store = prefs!!
            val now = System.currentTimeMillis()
            if (automatic && !AutoUpdatePolicy.shouldCheck(
                    enabled = store.getBoolean(KEY_AUTO_CHECK, AutoUpdatePolicy.DEFAULT_ENABLED),
                    lastCheckAtMs = store.getLong(KEY_LAST_CHECK, 0L),
                    lastCheckVersionCode = store.getLong(KEY_LAST_VERSION, -1L),
                    currentVersionCode = BuildConfig.VERSION_CODE.toLong(),
                    nowMs = now,
                )
            ) return

            // 失败也计入当天限频；网络坏了要重试就点手动检查，别反复弹。
            store.edit()
                .putLong(KEY_LAST_CHECK, now)
                .putLong(KEY_LAST_VERSION, BuildConfig.VERSION_CODE.toLong())
                .apply()
            mutableState.update { it.copy(isChecking = true, lastCheckAtMs = now, result = null) }
            val result = UpdateChecker.check()
            mutableState.update { current ->
                current.copy(
                    result = result,
                    updatePrompt = (result as? UpdateChecker.CheckResult.UpdateAvailable)
                        ?.takeIf { automatic && current.autoCheckEnabled },
                )
            }
        } finally {
            mutableState.update { it.copy(isChecking = false) }
            checkLock.unlock()
        }
    }
}

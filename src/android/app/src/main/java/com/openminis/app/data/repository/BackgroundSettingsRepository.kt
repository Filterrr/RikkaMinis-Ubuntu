package com.openminis.app.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.openminis.app.notification.NotificationCuePolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * T180-bg-notif: persistence for background-related toggles. Currently
 * only "Task Notifications" lives here; iOS exposes the same toggle in
 * `EnhancedBackgroundSettingsView` bound to
 * `BackgroundKeepAliveManager.backgroundNotificationsEnabled`.
 *
 * Default value is `true` to match iOS, where the toggle ships ON so
 * Live Activity and task-completion notifications work out-of-the-box
 * on first install. The user can opt out from Settings.
 */
class BackgroundSettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _taskNotificationsEnabled =
        MutableStateFlow(prefs.getBoolean(KEY_TASK_NOTIFICATIONS, DEFAULT_TASK_NOTIFICATIONS))

    /**
     * Live state of the toggle. Compose surfaces collect this so flipping
     * the switch in Settings is reflected immediately at every consumer
     * (notifier, FG service status text, etc).
     */
    val taskNotificationsEnabled: StateFlow<Boolean> =
        _taskNotificationsEnabled.asStateFlow()

    fun setTaskNotificationsEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_TASK_NOTIFICATIONS, value).apply()
        _taskNotificationsEnabled.value = value
    }

    // ── [T-notif-cue-silence] 任务完成提示方式 ──────────────────────────────

    private val _cueMode = MutableStateFlow(
        NotificationCuePolicy.parseStored(prefs.getString(KEY_CUE_MODE, null)),
    )

    /**
     * Live 提示方式（出声 / 只振动 / 静默）。之所以要这个开关：修复前「任务完成」
     * 的提示音走的是通知渠道的系统铃声 + app 自己 SoundPool 满幅播放的叠加，两者都
     * 没有用户可以真正关掉的入口 —— 系统渠道静音还会被 app 每次冷启动重建渠道覆盖
     * 回去。现在提示音只有一条路径，档位存在这里，语义见 [NotificationCuePolicy]。
     */
    val cueMode: StateFlow<NotificationCuePolicy.CueMode> = _cueMode.asStateFlow()

    fun setCueMode(value: NotificationCuePolicy.CueMode) {
        prefs.edit().putString(KEY_CUE_MODE, value.name).apply()
        _cueMode.value = value
    }

    /**
     * T-bg-overlay phase 2: "show floating tool-status overlay while the
     * app is backgrounded" toggle. Defaults to OFF — the overlay needs
     * SYSTEM_ALERT_WINDOW which is a separate system permission flow, so
     * we won't surface anything until the user opts in.
     */
    private val _backgroundOverlayEnabled =
        MutableStateFlow(prefs.getBoolean(KEY_BG_OVERLAY_ENABLED, false))
    val backgroundOverlayEnabled: StateFlow<Boolean> =
        _backgroundOverlayEnabled.asStateFlow()

    fun setBackgroundOverlayEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_BG_OVERLAY_ENABLED, value).apply()
        _backgroundOverlayEnabled.value = value
    }

    /**
     * Last persisted overlay position (window x/y in pixels) from the
     * previous drag. -1 means "no remembered position — let the overlay
     * controller pick a default near the bottom-left, 10 dp from each
     * edge" ([T-bg-overlay-polish]).
     */
    fun getOverlayX(): Int = prefs.getInt(KEY_BG_OVERLAY_X, -1)
    fun getOverlayY(): Int = prefs.getInt(KEY_BG_OVERLAY_Y, -1)

    /**
     * T-overlay-bead: which screen edge the collapsed bubble parks on.
     * Persisted so the bead comes back on the same side after a process
     * restart instead of always defaulting to the left.
     */
    fun getOverlayEdge(): String = prefs.getString(KEY_BG_OVERLAY_EDGE, EDGE_LEFT) ?: EDGE_LEFT
    fun setOverlayEdge(edge: String) {
        prefs.edit().putString(KEY_BG_OVERLAY_EDGE, edge).apply()
    }
    fun setOverlayPosition(x: Int, y: Int) {
        prefs.edit().putInt(KEY_BG_OVERLAY_X, x).putInt(KEY_BG_OVERLAY_Y, y).apply()
    }

    companion object {
        private const val PREFS_NAME = "background_settings"
        private const val KEY_TASK_NOTIFICATIONS = "taskNotificationsEnabled"
        private const val DEFAULT_TASK_NOTIFICATIONS = true
        private const val KEY_BG_OVERLAY_ENABLED = "backgroundOverlayEnabled"
        // [T-notif-cue-silence] 存的是 NotificationCuePolicy.CueMode 的 name 字符串。
        // 读取端一律走 parseStored（带兜底），别裸 valueOf —— 加档位不能让旧数据崩。
        private const val KEY_CUE_MODE = "notifCueMode"
        private const val KEY_BG_OVERLAY_X = "backgroundOverlayX"
        private const val KEY_BG_OVERLAY_Y = "backgroundOverlayY"
        private const val KEY_BG_OVERLAY_EDGE = "backgroundOverlayEdge"
        const val EDGE_LEFT = "left"
        const val EDGE_RIGHT = "right"
    }
}

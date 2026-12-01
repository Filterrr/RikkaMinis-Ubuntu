package com.openminis.app.data.repository

import android.content.Context
import android.content.SharedPreferences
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
    private val _scheduledCountdownLead =
        MutableStateFlow(readScheduledCountdownLead(prefs))
    val scheduledCountdownLead: StateFlow<Int> = _scheduledCountdownLead.asStateFlow()

    fun setScheduledCountdownLead(index: Int) {
        val safe = index.takeIf { it in SCHEDULED_COUNTDOWN_CASES.indices } ?: DEFAULT_SCHEDULED_COUNTDOWN_LEAD
        prefs.edit().putInt(KEY_SCHEDULED_COUNTDOWN_LEAD, safe).apply()
        _scheduledCountdownLead.value = safe
    }

    /**
     * `minis-config set background.notifications|dynamicIsland|...` writes
     * this prefs file directly (ConfigBuiltins PrefsBoolField), not through
     * the setters above. Without this listener the flows kept the value read
     * at construction, so a tester's `minis-config set background.dynamicIsland
     * false` left the ongoing notification promoted to the lock-screen chip
     * until the app restarted. Held in a field: SharedPreferences keeps only
     * a weak reference to its listeners.
     */
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
        when (key) {
            KEY_TASK_NOTIFICATIONS ->
                _taskNotificationsEnabled.value = p.getBoolean(key, DEFAULT_TASK_NOTIFICATIONS)
            KEY_BG_OVERLAY_ENABLED -> _backgroundOverlayEnabled.value = p.getBoolean(key, false)
            KEY_DYNAMIC_ISLAND_ENABLED -> _dynamicIslandEnabled.value = p.getBoolean(key, false)
            KEY_SCHEDULED_COUNTDOWN_LEAD -> _scheduledCountdownLead.value = readScheduledCountdownLead(p)
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    /**
     * Last persisted overlay position (window x/y in pixels) from the
     * previous drag, or null when none was ever stored - the overlay
     * controller then picks a default near the bottom-left, 10 dp from each
     * edge ([T-bg-overlay-polish]).
     *
     * [T-overlay-position-restore] "Never stored" is the keys being absent,
     * not a value: a capsule dragged partly off the left or top edge has a
     * negative coordinate, and the old `-1` default made such a position
     * look like no position at all.
     */
    fun getOverlayPosition(landscape: Boolean = false): Pair<Int, Int>? {
        val (kx, ky) = overlayKeys(landscape)
        if (!prefs.contains(kx) || !prefs.contains(ky)) return null
        return prefs.getInt(kx, 0) to prefs.getInt(ky, 0)
    }

    fun setOverlayPosition(x: Int, y: Int, landscape: Boolean = false) {
        val (kx, ky) = overlayKeys(landscape)
        prefs.edit().putInt(kx, x).putInt(ky, y).apply()
    }

    /**
     * [T-overlay-orientation-position] Portrait keeps the original keys, so
     * the one position earlier builds stored is read as the portrait one
     * without a migration, and an older build reading this file still finds
     * a position. Landscape gets its own pair.
     */
    private fun overlayKeys(landscape: Boolean): Pair<String, String> =
        if (landscape) KEY_BG_OVERLAY_LAND_X to KEY_BG_OVERLAY_LAND_Y else KEY_BG_OVERLAY_X to KEY_BG_OVERLAY_Y

    companion object {
        internal const val PREFS_NAME = "background_settings"
        internal const val KEY_TASK_NOTIFICATIONS = "taskNotificationsEnabled"
        internal const val DEFAULT_TASK_NOTIFICATIONS = true
        private const val KEY_BG_OVERLAY_ENABLED = "backgroundOverlayEnabled"
        private const val KEY_BG_OVERLAY_X = "backgroundOverlayX"
        private const val KEY_BG_OVERLAY_Y = "backgroundOverlayY"
    }
}

package com.openminis.app.data

import android.content.Context
import android.content.SharedPreferences

/**
 * [feat/subagent-master-switch] The user-facing master switch for the whole
 * sub-agent subsystem.
 *
 * Why a switch at all: delegation is a TOOL the model chooses to use, and a
 * user who does not want their chat spawning background runs — or who is on
 * a metered plan, a slow device, or simply does not trust the feature yet —
 * had no way to say so. Lowering the concurrency cap to 1 still allowed
 * serial delegation; hiding the roster editor still left the tool in the
 * schema. This is the one setting that removes the capability entirely.
 *
 * Semantics:
 *  - OFF removes `spawn_agent`, the orchestration tools and `list_agents`
 *    from the model's schema AND refuses a forced/stale call at dispatch,
 *    with a message pointing at this setting;
 *  - OFF does NOT kill runs already in flight — they finish, journal and
 *    report normally. Killing live work because a setting flipped would lose
 *    evidence the user already paid for;
 *  - default ON, so existing installs keep today's behaviour.
 *
 * Mirrors [SubagentConcurrencyPrefs]: [prime] captures the app context once
 * at startup and warms a cache; the context-free [isEnabled] is then safe to
 * call from the tools layer and the chat ViewModel. A toggle takes effect on
 * the NEXT tool-schema read (the getter is recomputed per request), so no
 * restart is needed.
 */
object SubagentFeaturePrefs {
    const val PREFS = "minis_subagent_feature_prefs"
    const val KEY_ENABLED = "enabled"
    const val DEFAULT = true

    @Volatile
    private var cachedEnabled: Boolean = DEFAULT

    @Volatile
    private var primed = false

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Capture the app context and warm the cache. Call from MinisApp.onCreate. */
    fun prime(context: Context) {
        cachedEnabled = prefs(context).getBoolean(KEY_ENABLED, DEFAULT)
        primed = true
    }

    /** Context-free read for the chat/tools layers. */
    fun isEnabled(): Boolean = cachedEnabled

    /** Persist the switch and warm the cache. Applies on the next request. */
    fun setEnabled(context: Context, value: Boolean) {
        cachedEnabled = value
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /** Exposed for tests: whether [prime] has run in this process. */
    fun isPrimed(): Boolean = primed
}

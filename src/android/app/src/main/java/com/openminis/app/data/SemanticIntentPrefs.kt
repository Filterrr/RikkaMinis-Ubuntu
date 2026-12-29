package com.openminis.app.data

import android.content.Context

/** Explicit device-local opt-in for a separate, bounded request to the active chat provider. */
internal object SemanticIntentPrefs {
    private const val PREFS = "minis_intent_prefs"
    private const val ENABLED = "semantic_hint.enabled"

    fun enabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(ENABLED, enabled).apply()
    }
}

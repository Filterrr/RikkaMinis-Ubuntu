package com.openminis.app.provider.spoof

import org.json.JSONObject

/**
 * [fix-client-spoof-offload] Immutable, per-run identity settings.
 *
 * SharedPreferences and Kotlin objects are process-local caches. A worker can
 * outlive a settings change AND serve two runs concurrently, so re-priming or
 * overwriting its singleton is not a fix. Carry this value with each request
 * and retain it on that request's provider instead.
 */
data class ClientSpoofSettings(
    val profileId: String = ClientSpoofCatalog.ID_OFF,
    val customUserAgent: String = "",
) {
    fun resolveHeaders(
        perProviderUa: String?,
        family: ClientSpoofFamily,
    ): List<Pair<String, String>> {
        // Explicit per-provider identity still beats the global profile.
        if (!perProviderUa.isNullOrBlank()) return emptyList()
        if (profileId == ClientSpoofCatalog.ID_CUSTOM) {
            val ua = customUserAgent.trim()
            return if (ua.isEmpty()) emptyList() else listOf("User-Agent" to ua)
        }
        val profile = ClientSpoofCatalog.find(profileId) ?: return emptyList()
        if (!ClientSpoofCatalog.isApplicable(profile, family)) return emptyList()
        return profile.allHeaders
    }

    /** Always serialize off/empty too: absence must not revive a stale profile. */
    fun toJson(): JSONObject = JSONObject()
        .put("profile_id", profileId)
        .put("custom_user_agent", customUserAgent)

    companion object {
        const val REQUEST_KEY = "client_spoof"

        /** Missing/malformed snapshots fail closed, never read worker prefs. */
        fun fromJson(json: JSONObject?): ClientSpoofSettings = ClientSpoofSettings(
            profileId = json?.opt("profile_id") as? String ?: ClientSpoofCatalog.ID_OFF,
            customUserAgent = json?.opt("custom_user_agent") as? String ?: "",
        )
    }
}

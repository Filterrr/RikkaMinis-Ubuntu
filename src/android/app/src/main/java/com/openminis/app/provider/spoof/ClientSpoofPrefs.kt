package com.openminis.app.provider.spoof

import android.content.Context
import android.content.SharedPreferences

/**
 * [T-client-spoof] 伪装档位的持久化。
 *
 * 设置页写入主进程缓存；[prime] 在启动时预热。[snapshot] 返回一份不可变值，
 * ModelExecutionDispatcher 每次把它随请求传给 worker，不能指望跨进程的
 * SharedPreferences 自动同步，也不能覆盖 worker 单例污染另一个并行请求。
 *
 * 为什么不挂在 ProviderInstance 上：伪装是"这个设备上的 App 想冒充谁"，
 * 跟具体是哪个 provider 无关。挂在实例上意味着用户配了五个中转站就要选
 * 五遍，而且改一个忘了改另外四个 —— 那种"看起来生效了其实只生效一半"
 * 的状态最难排查。
 *
 * 跟 per-provider 的 `customUserAgent` 什么关系：**per-provider 优先**。
 * 用户在某个 provider 详情里手填了 UA，那个 provider 就用他填的，全局伪装
 * 对它不生效。这条规则写在 [ClientSpoofSettings.resolveHeaders] 里。
 */
object ClientSpoofPrefs {
    private const val PREFS = "minis_client_spoof_prefs"

    /** 选中的档位 id（ClientSpoofCatalog 里的 id，或 ID_OFF / ID_CUSTOM）。 */
    private const val KEY_PROFILE_ID = "clientSpoofProfileId"

    /** ID_CUSTOM 时用的自定义 UA。 */
    private const val KEY_CUSTOM_UA = "clientSpoofCustomUserAgent"

    // One volatile value prevents profile/custom-UA pairs from tearing.
    @Volatile
    private var cachedSettings = ClientSpoofSettings()

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 预热本进程缓存，不承担跨进程同步。MinisApp.onCreate 调一次。 */
    @Synchronized
    fun prime(context: Context) {
        val p = prefs(context)
        cachedSettings = ClientSpoofSettings(
            profileId = p.getString(KEY_PROFILE_ID, ClientSpoofCatalog.ID_OFF)
                ?: ClientSpoofCatalog.ID_OFF,
            customUserAgent = p.getString(KEY_CUSTOM_UA, "") ?: "",
        )
    }

    fun snapshot(): ClientSpoofSettings = cachedSettings

    /** 当前选中的档位 id。未 prime 时返回 off（等于没开）。 */
    fun profileId(): String = snapshot().profileId

    /** 当前选中的档位，off/custom/未知 id 都返回 null。 */
    fun profile(): ClientSpoofProfile? = ClientSpoofCatalog.find(profileId())

    /** ID_CUSTOM 时用户填的 UA。 */
    fun customUserAgent(): String = snapshot().customUserAgent

    @Synchronized
    fun setProfileId(context: Context, id: String) {
        cachedSettings = cachedSettings.copy(profileId = id)
        prefs(context).edit().putString(KEY_PROFILE_ID, id).apply()
    }

    @Synchronized
    fun setCustomUserAgent(context: Context, ua: String) {
        cachedSettings = cachedSettings.copy(customUserAgent = ua)
        prefs(context).edit().putString(KEY_CUSTOM_UA, ua).apply()
    }

    /**
     * 给某个请求算出最终该用的 header 列表。
     *
     * 优先级（高到低）：
     * 1. `perProviderUa` —— provider 详情里手填的 UA，用户显式指定，最高优先。
     * 2. 全局伪装档位（如果这个档位对 [family] 有意义）。
     * 3. 空列表 —— 让调用方走原来的默认 UA 逻辑。
     *
     * @param perProviderUa ProviderInstance.customUserAgent
     * @param family 这个请求打的是哪家协议
     * @return 要注入的 header；空表示"伪装没生效，按原样走"
     */
    fun resolveHeaders(
        perProviderUa: String?,
        family: ClientSpoofFamily,
    ): List<Pair<String, String>> = snapshot().resolveHeaders(perProviderUa, family)
}

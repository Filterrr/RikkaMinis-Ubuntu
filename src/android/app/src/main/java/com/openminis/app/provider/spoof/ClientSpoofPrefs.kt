package com.openminis.app.provider.spoof

import android.content.Context
import android.content.SharedPreferences

/**
 * [T-client-spoof] 伪装档位的持久化。
 *
 * 跟 FastModePrefs 一个套路：provider 层拿不到 Context，但设置页有。所以
 * [prime] 在 MinisApp.onCreate 里抓一次 applicationContext 并把值烤进
 * volatile 缓存，之后请求构建路径就能无 Context 地读 [current]。
 *
 * 为什么不挂在 ProviderInstance 上：伪装是"这个设备上的 App 想冒充谁"，
 * 跟具体是哪个 provider 无关。挂在实例上意味着用户配了五个中转站就要选
 * 五遍，而且改一个忘了改另外四个 —— 那种"看起来生效了其实只生效一半"
 * 的状态最难排查。
 *
 * 跟 per-provider 的 `customUserAgent` 什么关系：**per-provider 优先**。
 * 用户在某个 provider 详情里手填了 UA，那个 provider 就用他填的，全局伪装
 * 对它不生效。这条规则写在 [resolveFor] 里，是唯一真值来源。
 */
object ClientSpoofPrefs {
    private const val PREFS = "minis_client_spoof_prefs"

    /** 选中的档位 id（ClientSpoofCatalog 里的 id，或 ID_OFF / ID_CUSTOM）。 */
    private const val KEY_PROFILE_ID = "clientSpoofProfileId"

    /** ID_CUSTOM 时用的自定义 UA。 */
    private const val KEY_CUSTOM_UA = "clientSpoofCustomUserAgent"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedProfileId: String = ClientSpoofCatalog.ID_OFF

    @Volatile
    private var cachedCustomUa: String = ""

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 抓 Context 并预热缓存。MinisApp.onCreate 调一次。 */
    fun prime(context: Context) {
        appContext = context.applicationContext
        val p = prefs(context)
        cachedProfileId = p.getString(KEY_PROFILE_ID, ClientSpoofCatalog.ID_OFF)
            ?: ClientSpoofCatalog.ID_OFF
        cachedCustomUa = p.getString(KEY_CUSTOM_UA, "") ?: ""
    }

    /** 当前选中的档位 id。未 prime 时返回 off（等于没开）。 */
    fun profileId(): String = cachedProfileId

    /** 当前选中的档位，off/custom/未知 id 都返回 null。 */
    fun profile(): ClientSpoofProfile? = ClientSpoofCatalog.find(cachedProfileId)

    /** ID_CUSTOM 时用户填的 UA。 */
    fun customUserAgent(): String = cachedCustomUa

    fun setProfileId(context: Context, id: String) {
        cachedProfileId = id
        appContext?.let { _ ->
            prefs(context).edit().putString(KEY_PROFILE_ID, id).apply()
        } ?: prefs(context).edit().putString(KEY_PROFILE_ID, id).apply()
    }

    fun setCustomUserAgent(context: Context, ua: String) {
        cachedCustomUa = ua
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
    ): List<Pair<String, String>> {
        // per-provider 显式 UA 压过一切。
        if (!perProviderUa.isNullOrBlank()) return emptyList()

        val id = cachedProfileId
        if (id == ClientSpoofCatalog.ID_OFF || id.isBlank()) return emptyList()

        if (id == ClientSpoofCatalog.ID_CUSTOM) {
            val ua = cachedCustomUa.trim()
            return if (ua.isEmpty()) emptyList() else listOf("User-Agent" to ua)
        }

        val profile = ClientSpoofCatalog.find(id) ?: return emptyList()
        // 档位跟协议不匹配就别硬套 —— 拿 Claude Code 的 UA 打 OpenAI 端点
        // 只会让中转站更怀疑。
        if (!ClientSpoofCatalog.isApplicable(profile, family)) return emptyList()
        return profile.allHeaders
    }
}

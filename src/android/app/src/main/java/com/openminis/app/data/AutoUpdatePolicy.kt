package com.openminis.app.data

/** 前台检查限频。别把这个做成后台常驻服务，查个版本不值得折腾电池。 */
object AutoUpdatePolicy {
    const val DEFAULT_ENABLED = true
    const val CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

    fun shouldCheck(
        enabled: Boolean,
        lastCheckAtMs: Long,
        lastCheckVersionCode: Long,
        currentVersionCode: Long,
        nowMs: Long,
    ): Boolean {
        if (!enabled) return false
        if (lastCheckAtMs <= 0L || lastCheckVersionCode != currentVersionCode) return true
        // 时钟被用户拨回去时别永远卡住；下一次落盘后恢复一天一次。
        if (nowMs < lastCheckAtMs) return true
        return nowMs - lastCheckAtMs >= CHECK_INTERVAL_MS
    }
}

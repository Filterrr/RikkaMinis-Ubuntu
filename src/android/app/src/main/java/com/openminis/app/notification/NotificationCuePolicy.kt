package com.openminis.app.notification

/**
 * [T-notif-cue-silence] 纯逻辑层：一次「任务完成」到底该出声、该振动、该进通知抽屉，
 * 以及自家提示音该用多大增益。
 *
 * 为什么要有这一层 —— 修复前「关掉通知铃声却还有声音」是三条独立路径叠加的结果：
 *
 *   1. **渠道自带系统铃声**：`minis_task_completed_v2` 用 IMPORTANCE_DEFAULT 建、且从未
 *      `setSound(null, null)`，于是每次 notify() 都喊一遍系统默认通知音，音量完全由
 *      「通知流」音量决定，和 app 没关系 → 「特别大」，而且调不了。
 *   2. **前台路径满幅播放**：`SoundPool.play(..., 1.0f)`，线性 1.0 = 满幅。
 *   3. **渠道每次进程启动被重建**：`ensureChannel()` 无条件 `createNotificationChannel()`。
 *      用户在系统设置里把该渠道静音/选「无」之后，**下一次冷启动就被 app 的默认值覆盖回来**
 *      → 「关了之后还有，只能整机静音」。这是最要命的一条。
 *
 * 现在的契约：**渠道不再自带任何声音/振动**（`setSound(null,null)` + `enableVibration(false)`，
 * 且只在渠道缺失时创建，永不覆盖用户的系统级覆盖）。所有提示音统一走 app 自己的 SoundPool，
 * 增益由 [soundGain] 控制；出不出声/振不振只看 [decide]。系统渠道开关从此真正生效。
 *
 * 本文件刻意不 import 任何 `android.*` —— 它必须能在纯 JVM 上单测。
 */
object NotificationCuePolicy {

    /**
     * 用户在「设置 → 后台与通知」里选的提示方式。持久化的是 name 字符串，
     * 读取一律走 [parseStored]（带兜底），绝不裸 `valueOf` —— 以后加档位不能让旧数据崩。
     */
    enum class CueMode { SOUND_AND_VIBRATE, VIBRATE_ONLY, MUTE }

    /** [decide] 的结论。三个字段互相独立，调用方各取所需。 */
    data class Decision(
        val playSound: Boolean,
        val vibrate: Boolean,
        val postTrayNotification: Boolean,
    )

    /**
     * 自家提示音的音量增益。修复前是 `1.0f`（满幅）；0.35 线性约 -9dB。
     * 想整体调音量改这一个常数即可 —— 渠道铃声做不到这件事，这也是换成自播的原因。
     */
    const val SOUND_GAIN = 0.35f

    /** 镜像 `android.media.AudioManager` 的 ringer mode 常量，好让本文件不依赖 Android。 */
    const val RINGER_SILENT = 0
    const val RINGER_VIBRATE = 1
    const val RINGER_NORMAL = 2

    /** 缺省档位：装在老版本上升级上来的用户保持「出声」的既有行为，不静默改人家的习惯。 */
    val DEFAULT_MODE = CueMode.SOUND_AND_VIBRATE

    /**
     * 提示音增益。只有「该出声」的档位才给非零值，其余一律 0 —— 0 增益传给
     * `SoundPool.play` 等于不播，所以调用方不必再判断一次。
     */
    fun soundGain(mode: CueMode): Float =
        if (mode == CueMode.SOUND_AND_VIBRATE) SOUND_GAIN else 0f

    /** 兼容旧字符串：认不出来（null / 空 / 未来版本写的新值降级）就回落到默认档。 */
    fun parseStored(raw: String?): CueMode =
        CueMode.entries.firstOrNull { it.name == raw } ?: DEFAULT_MODE

    /**
     * 核心判定。
     *
     * @param mode 用户档位。
     * @param foreground app 是否可见。可见时用户正盯着对话，不需要抽屉条目；不可见时
     *        才发通知（且还要过 [notificationsEnabled]）。
     * @param notificationsEnabled 「任务通知」总开关（只管抽屉条目，不管提示音 ——
     *        和修复前一致，因为提示音是独立的第二套开关）。
     * @param ringerMode 来自 AudioManager。**静音档下振动一并停掉**：修复前
     *        [com.openminis.app.notification.BackgroundTaskNotifier.vibrateCompletion]
     *        绕过系统静音直接驱动 Vibrator，这正是「只能静音使用」里那个「静音了还振」。
     */
    fun decide(
        mode: CueMode,
        foreground: Boolean,
        notificationsEnabled: Boolean,
        ringerMode: Int,
    ): Decision {
        val tray = !foreground && notificationsEnabled

        // 用户明确选了「静默」：一声不出、一下不振，但抽屉条目照发（那是另一个开关的事）。
        if (mode == CueMode.MUTE) return Decision(false, false, tray)

        // 整机静音/勿扰：连振动一起停。用户把机器按静音就是要它闭嘴。
        if (ringerMode == RINGER_SILENT) return Decision(false, false, tray)

        return Decision(
            playSound = mode == CueMode.SOUND_AND_VIBRATE && ringerMode == RINGER_NORMAL,
            vibrate = true,
            postTrayNotification = tray,
        )
    }
}

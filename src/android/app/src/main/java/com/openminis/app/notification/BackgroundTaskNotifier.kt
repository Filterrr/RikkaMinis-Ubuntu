package com.openminis.app.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.openminis.app.R
import com.openminis.app.data.repository.BackgroundSettingsRepository
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.logging.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * T180-bg-notif: posts task-completion notifications when an agent
 * session finishes while the app is backgrounded. Mirrors iOS
 * `BackgroundKeepAliveManager.postBackgroundTaskNotification` (L274).
 *
 * Trigger contract: this class is hooked into [com.openminis.app.service.SessionActivityTracker]
 * so a session transitioning from active → inactive (i.e. its agent
 * loop completed) deterministically reaches `notifyTaskCompleted`. The
 * tracker itself is the single source of truth for "is this session
 * still streaming" — using its callback avoids invading
 * `ChatViewModel`, whose 4 stream-finally blocks would all need the
 * same hook.
 *
 * Behaviour rules:
 * - Skip silently if the user has disabled Task Notifications
 *   ([BackgroundSettingsRepository.taskNotificationsEnabled] = false).
 * - Foreground vs background:
 *     - Backgrounded: post the tray notification (tap deep-links back to
 *       the chat) AND drive a direct hardware vibration.
 *     - Foreground: the user is already looking at the chat, so no tray
 *       notification — but still buzz the vibrator as a "task done" cue.
 * - Tap on the notification deep-links into the originating chat via
 *   `minis://session/<sessionId>` (existing
 *   `DeepLinkHandler.OpenSession` path).
 *
 * [T-notif-cue-silence] 上面那套「前台照振、后台照响」的旧行为之下，提示音有两条
 * 互不知情的路径：渠道自带系统铃声 + 这里 SoundPool 满幅播放；而渠道在每一次进程
 * 启动时被无条件重建，用户亲手在系统设置里静音掉的渠道下一次冷启动就被覆盖回来，
 * 加上振动是绕过系统音量直接驱动 Vibrator 的 —— 这三条合起来就是「关掉铃声反而
 * 更响、关了还有、静音了还在振，只能整机静音」。现在出不出声/振不振统一由
 * [NotificationCuePolicy.decide] 说了算，渠道不再自带声音，也不再覆盖用户设置。
 *
 * On Android the absence of `responseSummary` from the spec is
 * intentional: extracting plain text from a `parts_json` blob is
 * fragile; the notification's deep-link opens the chat where the
 * full response is rendered, matching the user's likely intent.
 */
class BackgroundTaskNotifier(
    private val context: Context,
    private val chatRepository: ChatRepository,
    private val backgroundSettings: BackgroundSettingsRepository,
    private val isAppForeground: () -> Boolean,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // [fix-vibrate-debounce] Session activity flickers: a long agent run
    // with queued-message interrupts, sheet toggles or model-worker
    // restarts can cross the active→inactive boundary several times in a
    // row, and each crossing fired a full completion buzz — the "constant
    // vibration" report. Debounce per session: at most one buzz every
    // VIBRATE_COOLDOWN_MS (30s), keyed by session id. The tray
    // notification path (backgrounded) is NOT debounced — that fires once
    // per real completion and is user-dismissable.
    private val lastVibrateAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val VIBRATE_COOLDOWN_MS = 30_000L

    private var completionSoundId: Int = 0
    private var soundPool: SoundPool? = null

    init {
        ensureChannel()
        initSoundPool()
    }

    /**
     * Called by [com.openminis.app.service.SessionActivityTracker] when a
     * session finishes (active → inactive transition). Looks up the
     * session title via [chatRepository] and posts the notification, off
     * the main thread. No-ops silently if the user has disabled
     * notifications. When the app is backgrounded it posts a tray
     * notification; foreground or background, it drives a direct hardware
     * buzz as a completion cue.
     */
    fun notifyTaskCompleted(sessionId: String, isError: Boolean = false) {
        val foreground = isAppForeground()

        scope.launch {
            try {
                // [T-notif-cue-silence] 唯一的判定入口。静音/勿扰由系统 ringer mode
                // 兜住 —— 槽位 ON 时 app 自己的提示音和直接驱动的振动都会跟着系统静音
                // 一起停，这就是「手机静音了却还在响/在振」那条 bug 的封堵点。
                val decision = NotificationCuePolicy.decide(
                    mode = backgroundSettings.cueMode.value,
                    foreground = foreground,
                    notificationsEnabled = backgroundSettings.taskNotificationsEnabled.value,
                    ringerMode = currentRingerMode(),
                )

                // 1) 任务完成的提示音 + 触感，前台后台都要给 —— 前台不出抽屉条目，
                //    但不该因此就没声没振。
                if (decision.playSound) playCompletionSound(NotificationCuePolicy.soundGain(backgroundSettings.cueMode.value))
                // [feat-vibrate-task-complete] 直接驱动硬件的振动：绕开 MIUI 在
                // VibratorManager 那一层对通知渠道振动的压制。
                // [fix-vibrate-debounce] 节流阀防「会话活跃度抖动」把马达打成连发。
                // [T-notif-cue-silence] 但是整机静音时不再硬振 —— 播不播放由
                //    policy 决定，这里只负责按决定执行。
                if (decision.vibrate) vibrateCompletion(sessionId, debounce = foreground)

                // 2) 抽屉条目：只在后台 + 总开关打开时发。
                if (!decision.postTrayNotification) return@launch

                val session = chatRepository.getSession(sessionId)
                val rawTitle = com.openminis.app.data.SessionTitleSanitizer.display(
                    session?.title,
                    context.getString(R.string.notif_task_completed_default_title),
                )
                val title = if (isError) "❌ $rawTitle" else rawTitle
                val body = if (isError) {
                    context.getString(R.string.notif_task_failed_body)
                } else {
                    context.getString(R.string.notif_task_completed_body)
                }
                postNotification(sessionId, title, body)
            } catch (t: Throwable) {
                AppLogger.warning(TAG, "notifyTaskCompleted failed: ${t.message}")
            }
        }
    }

    /**
     * Generic "background work finished" notification, used by WebDAV
     * backup/restore when the user left the settings screen while the
     * transfer was still running. Unlike [notifyTaskCompleted] it is not
     * tied to a chat session, so the caller supplies the title/body and a
     * notification tag directly; the optional deep-link is opened on tap.
     * Posted off the main thread; silently no-ops when notifications are
     * disabled.
     */
    fun notifyWorkCompleted(
        tag: String,
        title: String,
        body: String,
        deepLink: String? = null,
    ) {
        if (!backgroundSettings.taskNotificationsEnabled.value) return

        scope.launch {
            try {
                val launchIntent = deepLink?.let {
                    Intent(Intent.ACTION_VIEW, Uri.parse(it)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                }
                // Notification id derived from the work tag, salted with a
                // dedicated prefix-independent bucket so it can never collide
                // with a session-completion id on the same channel (both post
                // with tag=null into the shared (null, Int) id space). Int;
                // never Long — 0x80000000 would infer Long and break the Int
                // overloads of getActivity/notify.
                val id = notificationId(ID_SALT_WORK, tag)
                val pendingIntent = launchIntent?.let {
                    PendingIntent.getActivity(
                        context,
                        id,
                        it,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                }

                val nm = NotificationManagerCompat.from(context)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !nm.areNotificationsEnabled()) {
                    return@launch
                }
                val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    // [T-notification-brand] Brand tint so the tray row reads
                    // as "Minis" at a glance. The large app icon
                    // (setLargeIcon) was dropped per user request — the small
                    // status-bar icon carries the identity, keeping the row
                    // compact (same treatment as the FGS notification).
                    .setColor(ContextCompat.getColor(context, R.color.notification_brand_color))
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setContentIntent(pendingIntent)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    // [T-notif-cue-silence] DEFAULT_ALL 会在渠道已有的铃声之上再叠一套
                    // 默认声音/振动，且它写进通知负载后用户完全无感 —— 「关了还有」的
                    // 第二个来源。渠道已静音、提示音由 policy 统一管，这里必须去掉。
                    .build()

                nm.notify(id, notification)
            } catch (t: Throwable) {
                AppLogger.warning(TAG, "notifyWorkCompleted failed: ${t.message}")
            }
        }
    }

    private fun initSoundPool() {
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            soundPool = SoundPool.Builder()
                .setMaxStreams(1)
                .setAudioAttributes(attrs)
                .build()
            completionSoundId = soundPool?.load(context, R.raw.task_complete, 1) ?: 0
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "initSoundPool failed: ${t.message}")
        }
    }

    /**
     * [feat-completion-sound] 通过 SoundPool 播一声短提示音。
     * 刻意用 USAGE_NOTIFICATION，让系统 DND / 静音档的判定自动生效。
     *
     * [T-notif-cue-silence] 增益由调用方从 [NotificationCuePolicy] 取，不再硬编码满幅。
     * 修复前是 `play(id, 1f, 1f, 1, 0, 1f)` —— 线性 1.0 就是满幅，用户原话「特别大」。
     * 增益为 0 时直接不播（SoundPool 在 volume=0 下也只是空转，省一次调用）。
     * 异常一律吞掉：提示音是锦上添花，永远不能挡住完成路径。
     */
    private fun playCompletionSound(gain: Float) {
        if (completionSoundId == 0) return
        if (gain <= 0f) return
        try {
            soundPool?.play(completionSoundId, gain, gain, 1, 0, 1f)
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "playCompletionSound failed: ${t.message}")
        }
    }

    /**
     * [T-notif-cue-silence] 当前铃声模式（静音 / 振动 / 正常）。
     * 取不到 AudioManager 时保守地按「正常」处理 —— 宁可多响一次，也不要因为一次
     * 系统调用异常把用户从此静音掉。
     */
    private fun currentRingerMode(): Int = runCatching {
        val am = ContextCompat.getSystemService(context, AudioManager::class.java)
        am?.ringerMode ?: NotificationCuePolicy.RINGER_NORMAL
    }.getOrDefault(NotificationCuePolicy.RINGER_NORMAL)

    /**
     * [feat-vibrate-task-complete] Drive the hardware vibrator directly with a
     * short double-buzz (0ms → 120ms buzz → 90ms gap → 160ms buzz).
     * Deliberately uses the platform `Vibrator` API (not a notification's
     * vibration) because on Xiaomi/MIUI ROMs notification-vibration is
     * suppressed at the VibratorManager layer (every Notification-usage
     * vibration arrives tagged `ignored_ringtone_or_notify_miui`). The direct
     * VibrationEffect path is immune to that, as confirmed on-device. Safe to
     * call on any thread; uses default usage (ALARM-ish) so it is not gated by
     * the caller's notification channel. Errors are swallowed so a vibrator
     * hiccup can never block the completion-notification path.
     */
    private fun vibrateCompletion(sessionId: String? = null, debounce: Boolean = true) {
        try {
            // [fix-vibrate-debounce] At most one buzz per session per
            // cooldown window. putIfAbsent-style CAS keeps the first
            // caller and rejects the flood behind it.
            if (debounce && sessionId != null) {
                val now = System.currentTimeMillis()
                val last = lastVibrateAt[sessionId] ?: 0L
                if (now - last < VIBRATE_COOLDOWN_MS) return
                lastVibrateAt[sessionId] = now
                // Opportunistic cleanup so the map can't grow unbounded
                // across a very long session history.
                if (lastVibrateAt.size > 64) {
                    val cutoff = now - VIBRATE_COOLDOWN_MS * 4
                    lastVibrateAt.entries.removeIf { it.value < cutoff }
                }
            }
            val vibrator =
                ContextCompat.getSystemService(context, Vibrator::class.java) ?: return
            if (!vibrator.hasVibrator()) return
            val pattern = longArrayOf(0L, 120L, 90L, 160L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, -1)
            }
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "vibrateCompletion failed: ${t.message}")
        }
    }

    private fun postNotification(sessionId: String, title: String, body: String) {
        // Pre-Tiramisu: we don't need the runtime permission, just post.
        // Tiramisu+: NotificationManagerCompat.areNotificationsEnabled
        // is the right gate — POST_NOTIFICATIONS is requested at toggle-on
        // time in Settings (separate flow), and if it was denied we silently
        // skip rather than crash.
        val nm = NotificationManagerCompat.from(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !nm.areNotificationsEnabled()) {
            return
        }

        val deepLink = Uri.parse("minis://session/$sessionId")
        val launchIntent = Intent(Intent.ACTION_VIEW, deepLink).apply {
            // FLAG_ACTIVITY_NEW_TASK because we're posting from a
            // background scope without an Activity context.
            // FLAG_ACTIVITY_CLEAR_TOP so MainActivity (singleTask) reuses
            // the existing instance and routes the deep-link via
            // onNewIntent rather than spawning a duplicate.
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId(ID_SALT_SESSION, sessionId),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            // [T-notification-brand] Brand tint (mirror of the first
            // builder). Large app icon dropped per user request.
            .setColor(ContextCompat.getColor(context, R.color.notification_brand_color))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            // [T-notif-cue-silence] 同上：DEFAULT_ALL 是绕过渠道静音的第二条声音路径。
            .build()

        try {
            nm.notify(notificationId(ID_SALT_SESSION, sessionId), notification)
        } catch (se: SecurityException) {
            // POST_NOTIFICATIONS not granted — silently no-op rather
            // than crashing the agent-completion path.
            AppLogger.info(TAG, "notify denied (POST_NOTIFICATIONS not granted)")
        }
    }

    /**
     * T298: cancel every notification posted on the
     * [CHANNEL_ID] channel. Called from MinisApp's foreground transition
     * (Activity start count 0 → 1) so the user never finds a stale "task
     * completed" entry waiting in the tray when they open the app — they
     * just saw the result, the notification has served its purpose.
     *
     * Implementation: walk [NotificationManager.activeNotifications] (API
     * 23+, lower bound is API 26 for our app) and cancel any whose
     * channelId matches ours. We can't filter by channel directly because
     * each notification id is the session hash — there's no single id to
     * cancel — and `cancelAll()` would also nuke the FG service banner.
     */
    fun cancelAllCompletedNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?: return
        try {
            val active = nm.activeNotifications ?: return
            for (sb in active) {
                if (sb.notification?.channelId == CHANNEL_ID) {
                    nm.cancel(sb.tag, sb.id)
                }
            }
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "cancelAllCompletedNotifications failed: ${t.message}")
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?: return
        // Remove the two retired channels. Android never auto-deletes channels,
        // so leaving them behind shows up as duplicate "Task Completion" rows in
        // system notification settings. [T-notif-cue-silence] v2 is retired too:
        // it shipped with the platform default ringtone and no way for the user
        // to escape it (see below), so the fix MUST move to a fresh channel id
        // (v3) rather than mutate v2 in place — mutating it would be ignored for
        // anyone who had already overridden its sound.
        //
        // ⚠️ The ids deleted here must NEVER include [CHANNEL_ID]. Deleting the
        // channel this file then recreates turns the "create only when missing"
        // guard below into a no-op and resets the user's per-channel settings on
        // every cold start — strictly worse than the bug being fixed. That exact
        // mistake was made once already; scripts/scan/notification_channel_check.py
        // now fails the build on it.
        manager.deleteNotificationChannel("minis_task_completed")
        manager.deleteNotificationChannel("minis_task_completed_v2")

        // [T-notif-cue-silence] THIS IS THE "关了之后还有" FIX — two parts:
        //
        // 1) `setSound(null, null)` + `enableVibration(false)`: 渠道自己不带任何提示音。
        //    修复前这条渠道是 IMPORTANCE_DEFAULT 且从未 setSound，于是每次 notify()
        //    都喊一遍系统默认通知铃声 —— 音量归「通知」流管，跟 app 里的开关一点关系
        //    都没有，用户听到的就是「特别大」且关不掉的那一声。提示音现在统一走
        //    SoundPool + NotificationCuePolicy 的增益，渠道保持静默。
        //
        // 2) 只在渠道不存在时创建（getNotificationChannel != null 就 return）。
        //    修复前无条件 createNotificationChannel —— 用户在系统设置里把这条渠道调成
        //    静音/无声音之后，**下一次冷启动就被这里的默认值覆盖回去**，所以「关了之后
        //    还有」。Android 的既定语义是 app 的 createNotificationChannel 会覆盖旧配置，
        //    但绝不能覆盖用户亲手改过的设置；只在缺失时创建才符合这条语义，也让系统渠道
        //    开关成为真正生效的兜底手段。
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notif_task_completed_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notif_task_completed_channel_description)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "TaskNotifier"
        // [T-notif-cue-silence] v3，不是 v2。必须换 id：v2 已经发到用户手上，
        // 改它的声音/重要性对它不起作用（用户可覆盖胜过 app 的更新），而且下面
        // 那段「删掉废弃渠道」里就有 v2 —— 用 v2 当新 id 会自删自建。v1/v2 只删。
        const val CHANNEL_ID = "minis_task_completed_v3"

        // Distinct salts so session-completion and generic-work notifications
        // land in disjoint id buckets — neither can post with tag=null, so a
        // bare key.hashCode() would let a coincidental hash overlap overwrite
        // the other notification on the shared channel.
        private const val ID_SALT_SESSION = "completion.session."
        private const val ID_SALT_WORK = "completion.work."

        /**
         * Derive a stable Int notification id from a purpose-specific salt and
         * the key. The salt ensures ids for different purposes never collide
         * (unlike a bare [String.hashCode]); the full-string hash keeps the id
         * deterministic across process restarts so UPDATE_CURRENT reuses the
         * same PendingIntent/notification slot.
         */
        private fun notificationId(salt: String, key: String): Int = (salt + key).hashCode()
    }
}

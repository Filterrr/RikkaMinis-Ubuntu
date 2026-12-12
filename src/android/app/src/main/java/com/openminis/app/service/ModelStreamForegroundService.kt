package com.openminis.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.openminis.app.R
import java.io.File

/**
 * [OPT3-fgs-modelservice] Foreground wrapper that runs INSIDE the
 * `:modelservice` process while an LLM generation stream is in flight.
 *
 * Why: `:modelservice` is a regular (non-foreground) started service in its
 * own process. On a long streaming generation (tens of minutes of steady SSE
 * output) the OS may kill the cached background process under memory
 * pressure or OEM background limits — the worker dies mid-stream, the client
 * classifies death via the liveness beat, and the turn restarts from zero.
 * Promoting to foreground (FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) while
 * `ChatStreamOffloadHandler.activeStreams > 0` keeps the process out of the
 * cached bucket for the duration of the stream; it is demoted as soon as the
 * last stream ends, so idle workers remain fully killable (the whole point
 * of the short-lived-worker containment model).
 *
 * Notification policy: LOW importance, no sound, ongoing — a silent
 * "Generating reply…" row. The channel is created on first start; the
 * notification is updated with the live stream count.
 *
 * [FIX-fgs-datasync-budget] Type is mediaPlayback, NOT dataSync. The Android 15
 * dataSync budget is CUMULATIVE per rolling 24h across every dataSync service
 * of the app; a day of long chat turns exhausts it, and from then on EVERY
 * startForeground() throws ForegroundServiceStartNotAllowedException ("Time
 * limit already exhausted for foreground service type dataSync"). Because the
 * call happens in this process's onStartCommand, the throw is a
 * RuntimeException in ActivityThread.handleServiceArgs — the whole
 * `:modelservice` process dies, once per retry, forever. Reproduced on
 * OnePlus PJZ110 / Android 15. mediaPlayback has no cumulative cap (the same
 * escape AgentForegroundService already took). On top of the type change, the
 * call is now wrapped so a refusal can never crash the process again, and a
 * refusal is remembered so callers stop hammering a dead budget.
 *
 * Threading/lifecycle: startForeground is called synchronously in
 * [onStartCommand] (Android 12+ FGS launch restrictions do not apply — this
 * service is only ever started from its own app, which will be in the
 * foreground during a chat turn). stopForeground+stopSelf happens when the
 * count drains to zero.
 */
class ModelStreamForegroundService : Service() {

    companion object {
        private const val TAG = "ModelStreamFGS"
        private const val CHANNEL_ID = "model_stream_status"
        private const val NOTIFICATION_ID = 9003

        /**
         * [perf/wakelock-timeout] Bounded hold for the stream wake lock.
         * Long enough that any healthy stream turn keeps its lease (each new
         * stream re-arms it — see [onStreamStarted]), short enough that a
         * worker whose end callbacks were lost cannot pin the CPU past the
         * ceiling.
         */
        private const val WAKELOCK_CEILING_MS = 10 * 60 * 1000L

        /**
         * [FIX-fgs-datasync-budget] How long callers stop trying to promote the
         * worker after the system refuses a startForeground(). The refusal
         * happens in the `:modelservice` process (this class's onStartCommand),
         * so the caller's try/catch around startForegroundService() can NEVER
         * see it — without this marker every retry would spawn a fresh worker
         * process, watch it die 40 ms later, and repeat forever. Written to a
         * file because the two processes share only the app's data dir.
         */
        private const val REFUSED_MARKER = "fgs_refused_until_ms"
        private const val REFUSED_COOLDOWN_MS = 10 * 60 * 1000L

        /** Mirrors [ChatStreamOffloadHandler.activeStreams] semantics. */
        private var streamCount = 0

        private var isRunning = false

        private fun markerFile(context: Context) = File(context.filesDir, REFUSED_MARKER)

        /**
         * [FIX-fgs-datasync-budget] True while a previous startForeground()
         * refusal is still in its cooldown window. Cheap (one small file read)
         * and only consulted on the 0→1 edge.
         */
        private fun promotionRefusedRecently(context: Context): Boolean = try {
            val until = markerFile(context).takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull()
            until != null && until > System.currentTimeMillis()
        } catch (_: Exception) {
            false
        }

        private fun rememberRefusal(context: Context) {
            try {
                markerFile(context).writeText(
                    (System.currentTimeMillis() + REFUSED_COOLDOWN_MS).toString(),
                )
            } catch (_: Exception) {}
        }

        /**
         * Called by ChatStreamOffloadHandler around every offloaded stream.
         *
         * Start semantics: the 0→1 edge starts the FGS; every subsequent
         * call still delivers an intent (the service's [onStartCommand]
         * re-arms the [WAKELOCK_CEILING_MS] lease — see
         * [ModelStreamForegroundService.armWakeLock]). The service's own
         * companion copy of [streamCount] is always 0 in the `:modelservice`
         * process, so the arm-on-every-start contract is the ONLY
         * cross-process renewal channel available; it must not be gated on
         * the caller-side count.
         *
         * [FIX-fgs-datasync-budget] The 0→1 edge is also where a recently
         * refused promotion is honoured: the stream still runs, it just runs
         * as a plain background worker instead of killing a fresh process on
         * every retry.
         */
        @Synchronized
        fun onStreamStarted(context: Context) {
            streamCount += 1
            val firstStart = !isRunning
            if (firstStart && promotionRefusedRecently(context)) {
                // Degraded on purpose — do NOT start the service, do NOT mark
                // ourselves running (there is nothing to stop later).
                Log.w(TAG, "FGS promotion refused recently — running as background worker")
                return
            }
            if (firstStart) isRunning = true
            val intent = Intent(context, ModelStreamForegroundService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                // FES start can legitimately throw on some OEMs (background
                // start restrictions) — degrade to non-foreground worker
                // rather than failing the stream.
                if (firstStart) isRunning = false
                rememberRefusal(context)
                Log.w(TAG, "FGS start failed (degraded to background worker): ${e.message}")
            }
        }

        /** @return true when the service was stopped by THIS call. */
        @Synchronized
        fun onStreamEnded(context: Context): Boolean {
            streamCount = (streamCount - 1).coerceAtLeast(0)
            if (streamCount == 0 && isRunning) {
                isRunning = false
                try {
                    context.stopService(Intent(context, ModelStreamForegroundService::class.java))
                } catch (_: Exception) {}
                return true
            }
            return false
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        // Same rationale as AgentForegroundService: Doze can suspend worker
        // threads mid-stream after screen-off on aggressive OEM ROMs. Held for
        // the service lifetime only.
        //
        // [perf/wakelock-timeout] The ceiling is re-armed by the companion's
        // stream-count edges (start/end) rather than a timer: this service
        // exists exactly while `streamCount > 0`, and every new stream calls
        // [onStreamStarted] which re-acquires the lease. If the SERVICE is
        // alive but the count tracked stale (worker died without its end
        // callback), no further re-arm happens and the ceiling lapses — the
        // same fail-safe shape as the main process fix.
        armWakeLock()
    }

    /** [perf/wakelock-timeout] Bounded acquire + renew (see onCreate note). */
    private fun armWakeLock() {
        try {
            val lock = wakeLock ?: (getSystemService(POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Minis:ModelStreamFgs")
                ?.apply { setReferenceCounted(false) }
                ?.also { wakeLock = it }
            // Non-reference-counted re-acquire replaces the pending timeout
            // releaser (AOSP PowerManager.WakeLock.acquireLocked removes it),
            // so this doubles as "extend the lease".
            lock?.acquire(WAKELOCK_CEILING_MS)
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock acquire failed: ${e.message}")
        }
    }

    /**
     * [FIX-audit-P1-timeout] Kept as a safety net even though the type is no
     * longer dataSync: a future type change (or a system that applies a budget
     * to mediaPlayback) must still demote gracefully instead of being killed.
     * onTimeout() only fires for a service that is ALREADY running and runs
     * past its budget — it never fires for a refused start (that is the
     * ForegroundServiceStartNotAllowedException path, handled in
     * [onStartCommand]), so it cannot be the only defence.
     *
     * What stopping the FGS means here: the worker DEMOTES from foreground —
     * the in-flight LLM stream itself keeps running (the service has no
     * handle into ModelExecutionService's provider call, and killing it would
     * corrupt the stream.jsonl protocol). Worst case after a timeout is the
     * original pre-OPT3 status quo: an OEM may kill the background worker
     * under pressure and the turn retries.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "FGS budget timeout (fgsType=$fgsType) — demoting to background")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        rememberRefusal(this)
        stopSelf()
    }

    /**
     * API 34 (U) single-arg variant — called instead of the two-arg form on
     * older floors. Both route to the same demote path.
     */
    override fun onTimeout(startId: Int) {
        onTimeout(startId, -1)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val notification = buildNotification()
        // [FIX-fgs-datasync-budget] startForeground() must never be allowed to
        // throw out of here. When the system refuses the promotion
        // (ForegroundServiceStartNotAllowedException on an exhausted dataSync
        // budget, or an OEM background-start restriction) the exception
        // propagates through ActivityThread.handleServiceArgs and takes the
        // whole `:modelservice` process down — once per retry, forever, with a
        // fresh process each time. A refused promotion is NOT fatal to the
        // stream: the worker simply keeps running unpromoted (exactly the
        // pre-OPT3 behaviour). So: swallow, remember, stop self, return.
        val promoted = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "FGS promotion refused — degrading to background worker: ${e.message}")
            rememberRefusal(this)
            false
        }
        if (!promoted) {
            // Nothing to hold: no wake lock, no ongoing row, no service.
            stopSelf()
            return START_NOT_STICKY
        }
        // [perf/wakelock-timeout] Every start delivery re-arms the bounded
        // wake-lock lease. The main process sends one intent per stream start
        // ([onStreamStarted] deliberately does NOT gate the start call on its
        // companion count, which is always 0 in this process), so a busy
        // session keeps the lock alive while a worker whose end callbacks
        // were lost lets it lapse.
        armWakeLock()
        // NOTE: deliberately NO "count drained → stop immediately" check here.
        // streamCount lives in the CALLER's process (main); this service runs
        // in :modelservice, where the companion copy is always 0 — a drain
        // check here would stop the FGS the instant it started. The stop path
        // is owned by onStreamEnded() (main process, stopService). A very
        // short stream may briefly show the row then stop it — acceptable.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0,
            packageManager.getLaunchIntentForPackage(packageName)
                ?: Intent().also { it.`package` = packageName },
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.model_stream_fgs_generating))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(contentIntent)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun createChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        // [T-notif-cue-silence] 缺失才创建，别每次起服务都重建一遍 —— 重建会把用户
        // 在系统设置里对这条渠道的任何改动顶回去。
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.model_stream_fgs_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
        channel.setSound(null, null)
        channel.enableVibration(false)
        nm.createNotificationChannel(channel)
    }
}

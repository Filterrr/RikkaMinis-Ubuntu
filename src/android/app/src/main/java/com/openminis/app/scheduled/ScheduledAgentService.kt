package com.openminis.app.scheduled

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.openminis.app.MainActivity
import com.openminis.app.R
import com.openminis.app.data.ScheduledTask
import com.openminis.app.data.ScheduledTaskStore
import com.openminis.app.logging.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * [feat/scheduled-agent] Foreground host for one `mode = "agent"` task.
 *
 * Why a foreground service: the alarm receiver gets ~10 seconds and no
 * guaranteed process lifetime. A scheduled agent run takes minutes and must
 * survive the device going back to sleep — a dataSync FGS plus a bounded
 * partial wake lock is the only combination Android lets us use here.
 *
 * Start legality: on Android 12+ a background FGS start is normally blocked,
 * but an exact-alarm broadcast is one of the documented exemptions — which is
 * exactly how this service is started.
 *
 * Lifecycle is deliberately boring: start foreground IMMEDIATELY (5 s rule),
 * run once, write the outcome into the task record, post the result
 * notification, stop. Retries happen INSIDE the runner and are bounded by the
 * task budget; the service only reports the final outcome.
 */
class ScheduledAgentService : Service() {

    companion object {
        private const val TAG = "ScheduledAgentService"
        const val EXTRA_TASK_ID = "task_id"

        /**
         * [feat/scheduled-agent] True when the run was started by the user
         * (`run_now`) instead of by the alarm. A manual run must NOT consume
         * a one-shot task — the reminder the user scheduled still exists.
         */
        const val EXTRA_MANUAL = "manual"

        private const val CHANNEL_RUNNING = "scheduled_agent_running"
        private const val CHANNEL_RESULTS = "scheduled_agent_results"
        private const val RUNNING_NOTIFICATION_ID = 9301

        /** Slightly above the maximum agent budget (30 min); the service must outlive it. */
        private const val WAKELOCK_TIMEOUT_MS = 32L * 60L * 1000L

        fun start(context: Context, taskId: String, manual: Boolean = false) {
            val intent = Intent(context, ScheduledAgentService::class.java)
                .putExtra(EXTRA_TASK_ID, taskId)
                .putExtra(EXTRA_MANUAL, manual)
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val taskId = intent?.getStringExtra(EXTRA_TASK_ID)?.trim().orEmpty()
        if (taskId.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        // 5-second rule: the notification must exist before any real work.
        // [FIX-fgs-datasync-budget] A refused promotion is not fatal: the run
        // proceeds unpromoted rather than dying here (and on every retry).
        val promoted = startForegroundNow(taskId)
        if (!promoted) {
            AppLogger.warning(TAG, "task $taskId running WITHOUT foreground protection")
        }
        if (!started) {
            started = true
            acquireWakeLock()
            val manual = intent?.getBooleanExtra(EXTRA_MANUAL, false) == true
            scope.launch { execute(taskId, manual) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private suspend fun execute(taskId: String, manual: Boolean) {
        val task = ScheduledTaskStore.load(this).firstOrNull { it.id == taskId }
        if (task == null) {
            AppLogger.warning(TAG, "task $taskId vanished before it could run")
            finish()
            return
        }

        // Visible trace while it runs: a process kill mid-run leaves "running"
        // in the record instead of pretending nothing happened.
        markRecord(task, ScheduledTask.STATUS_RUNNING, "", removeOneShot = false)

        val outcome = runCatching {
            ScheduledAgentRunner.run(this, task) { progress -> updateProgress(progress) }
        }
            .getOrElse { e ->
                AppLogger.warning(TAG, "task ${task.id} crashed: ${e.message}")
                ScheduledAgentRunner.Outcome(
                    success = false,
                    summary = "The scheduled run crashed: ${e.message ?: e.javaClass.simpleName}",
                    fullText = "",
                    sessionId = null,
                    detail = e.message.orEmpty(),
                )
            }

        markRecord(
            task,
            if (outcome.success) ScheduledTask.STATUS_OK else ScheduledTask.STATUS_FAILED,
            outcome.summary,
            // A manual run must not consume the one-shot reminder.
            removeOneShot = !task.daily && !manual,
            sessionId = outcome.sessionId,
        )
        notifyResult(task, outcome)
        finish()
    }

    /**
     * Persist the outcome on the task row.
     *
     * One-shot tasks are removed only AFTER the run: the receiver deliberately
     * leaves them in place so this write has a row to update. `rescheduleAll`
     * already drops stale one-shot tasks on the next boot, so a crash between
     * the alarm and this point cannot cause a second execution.
     */
    private fun markRecord(
        task: ScheduledTask,
        status: String,
        summary: String,
        removeOneShot: Boolean,
        sessionId: String? = null,
    ) {
        runCatching {
            if (removeOneShot) {
                ScheduledTaskStore.remove(this, task.id)
                return
            }
            val current = ScheduledTaskStore.load(this).firstOrNull { it.id == task.id } ?: task
            ScheduledTaskStore.upsert(
                this,
                current.copy(
                    lastRunAtMillis = System.currentTimeMillis(),
                    lastStatus = status,
                    lastSummary = ScheduledAgentRunner.clip(summary),
                    lastSessionId = sessionId ?: current.lastSessionId,
                ),
            )
        }.onFailure { AppLogger.warning(TAG, "record update failed for ${task.id}: ${it.message}") }
    }

    // ── Foreground plumbing ───────────────────────────────────────────────

    private fun startForegroundNow(taskId: String): Boolean {
        ensureChannels()
        val notif = NotificationCompat.Builder(this, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.scheduled_agent_running))
            .setContentText(getString(R.string.scheduled_agent_running_desc))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent())
            .build()
        // [FIX-fgs-datasync-budget] A refused promotion must never escape
        // onStartCommand: ForegroundServiceStartNotAllowedException thrown
        // there becomes a RuntimeException in ActivityThread.handleServiceArgs
        // and kills the process — the scheduled run would die before it starts
        // AND every retry would die the same way. Degrade instead: the run
        // continues unpromoted (a background service started from an exact
        // alarm keeps its process for a while), and the outcome is recorded.
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    RUNNING_NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(RUNNING_NOTIFICATION_ID, notif)
            }
            true
        } catch (e: Exception) {
            AppLogger.warning(
                TAG,
                "FGS promotion refused for $taskId — running unpromoted: ${e.message}",
            )
            false
        }
    }

    /**
     * [FIX-fgs-datasync-budget] Safety net for a future budget on this type:
     * demote instead of being killed for missing the grace period.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        AppLogger.warning(TAG, "FGS budget timeout (fgsType=$fgsType) — demoting")
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int) {
        onTimeout(startId, -1)
    }

    /**
     * [feat/scheduled-agent-ux] Replace the static "running" text with real
     * progress: turn counter, current tool, or the retry attempt. Runs on the
     * service scope; a notify() failure must never kill the run.
     */
    private fun updateProgress(progress: ScheduledAgentRunner.RunProgress) {
        val text = when {
            progress.retryAttempt > 0 -> getString(
                R.string.scheduled_agent_retrying,
                progress.retryAttempt,
                progress.maxAttempts,
            )
            progress.turn <= 0 && progress.toolName == null ->
                getString(R.string.scheduled_agent_progress_queued)
            progress.turn <= 0 -> getString(R.string.scheduled_agent_progress_thinking, 1)
            progress.toolName.isNullOrBlank() ->
                getString(R.string.scheduled_agent_progress_thinking, progress.turn)
            else -> getString(R.string.scheduled_agent_progress, progress.turn, progress.toolName)
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.scheduled_agent_running))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent())
            .build()
        runCatching {
            NotificationManagerCompat.from(this).notify(RUNNING_NOTIFICATION_ID, notif)
        }.onFailure { AppLogger.warning(TAG, "progress notify failed: ${it.message}") }
    }

    private fun notifyResult(task: ScheduledTask, outcome: ScheduledAgentRunner.Outcome) {
        // [feat/scheduled-silent-patrol] A silent patrol notifies ONLY when
        // something is wrong. The transcript is still written to the chat
        // (the runner does that unconditionally), so "silent" means "no tray
        // row", never "no record" — the user asked not to be interrupted, not
        // to be kept in the dark.
        //
        // [ScheduledRunPolicy.isAlert] treats a report that ignores the OK:/
        // ALERT: contract as an alert, so a model that "forgot" the contract
        // cannot silence a real problem.
        if (task.silentWhenOk &&
            !ScheduledRunPolicy.isAlert(outcome.fullText.ifBlank { outcome.summary }, outcome.success)
        ) {
            AppLogger.info(TAG, "silent patrol ${task.id}: nothing to report — no notification")
            return
        }
        val nm = NotificationManagerCompat.from(this)
        if (!nm.areNotificationsEnabled()) {
            AppLogger.warning(TAG, "notifications disabled; result of ${task.id} only in the chat")
            return
        }
        val full = outcome.fullText.ifBlank { outcome.summary }
        val content = outcome.sessionId?.let { sid ->
            PendingIntent.getActivity(
                this,
                task.id.hashCode(),
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("minis://session/$sid"),
                    this,
                    MainActivity::class.java,
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } ?: openAppIntent()

        val title = (if (outcome.success) "✓ " else "✗ ") + task.label
        val notif = NotificationCompat.Builder(this, CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title.take(80))
            .setContentText(outcome.summary.ifBlank { getString(R.string.scheduled_agent_no_output) })
            .setStyle(NotificationCompat.BigTextStyle().bigText(full.take(2000)))
            .setAutoCancel(true)
            .setContentIntent(content)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { nm.notify(task.id.hashCode(), notif) }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (mgr.getNotificationChannel(CHANNEL_RUNNING) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_RUNNING,
                    getString(R.string.scheduled_agent_channel_running),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = getString(R.string.scheduled_agent_channel_running_desc) },
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_RESULTS) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_RESULTS,
                    getString(R.string.scheduled_agent_channel_results),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = getString(R.string.scheduled_agent_channel_results_desc) },
            )
        }
    }

    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "minis:scheduled-agent")
                .apply {
                    setReferenceCounted(false)
                    acquire(WAKELOCK_TIMEOUT_MS)
                }
        }.onFailure { AppLogger.warning(TAG, "wakelock failed: ${it.message}") }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    private fun finish() {
        releaseWakeLock()
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}

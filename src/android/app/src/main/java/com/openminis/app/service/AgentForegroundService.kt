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
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.openminis.app.MinisApp
import com.openminis.app.agent.SoulMetadata
import com.openminis.app.agent.SoulStore
import com.openminis.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that displays a persistent notification while agent sessions
 * are actively running. Shows session count, current tool name, and elapsed time.
 */
class AgentForegroundService : Service() {

    companion object {
        /**
         * [T-STALL-DIAG] How many times onStartCommand has run in THIS process.
         * A START_STICKY revival lands in a fresh process, so a value of 1 with
         * `revival=true` proves the system re-created the service after the
         * process died — distinguishing that from an ordinary in-process
         * restart (which would show an increasing count).
         */
        private val onStartCommandCalls = java.util.concurrent.atomic.AtomicInteger(0)

        /**
         * [T-STALL-DIAG] Process-start reference so every diagnostic line can
         * report how long THIS process has been alive. Pairs with the pid to
         * tell "same dirty process the user failed to kill" apart from "clean
         * cold start" when comparing against `adb shell ps`.
         */
        private val processStartElapsedMs = android.os.SystemClock.elapsedRealtime()

        private const val TAG = "AgentForegroundService"
        private const val CHANNEL_ID = "agent_status"
        private const val CHANNEL_NAME = "Agent Status"
        private const val NOTIFICATION_ID = 9001

        /**
         * [T-android-notification-chronometer] Convert a
         * `SystemClock.elapsedRealtime()` instant into the wall-clock instant
         * `Notification.setWhen()` expects.
         *
         * Extracted as a pure function for one reason: it is the only piece of
         * real arithmetic in this change, and it fails SILENTLY and hugely if
         * dropped. elapsedRealtime counts from BOOT; setWhen is interpreted as
         * System.currentTimeMillis(). Pass the former straight through and the
         * chronometer's origin lands at the epoch plus the device's uptime — a
         * phone up five days renders "120:00:00" and climbing, on a task that
         * started two seconds ago. Nothing crashes, nothing logs; it just reads
         * as a nonsense clock.
         *
         * `buildNotification` needs a Context and a live tracker, so the
         * conversion cannot be exercised there from a JVM test. Here it can.
         *
         * @param instantElapsedMs the instant to convert, in elapsedRealtime.
         * @param nowElapsedMs elapsedRealtime "now".
         * @param nowWallMs currentTimeMillis "now". Both nows are passed in
         *   (rather than read inside) so a test can pin them and so the two
         *   conversions in one rebuild share a single consistent instant.
         */
        internal fun elapsedRealtimeToWallClock(
            instantElapsedMs: Long,
            nowElapsedMs: Long,
            nowWallMs: Long,
        ): Long = nowWallMs - (nowElapsedMs - instantElapsedMs)

        /**
         * [T-fgs-idle-revival] Whether a start command should satisfy the FG
         * contract and then stop, because nothing needs the service. A null
         * [action] is both an ordinary start and a START_STICKY revival (null
         * intent); neither may keep an idle service alive. Only Stop is exempt -
         * it has its own branch.
         */
        internal fun startHasNothingToRun(action: String?, shouldRun: Boolean): Boolean =
            action != ACTION_STOP && !shouldRun

        // [T-bg-overlay phase 2 fix] Separate channel + notification id
        // for the SYSTEM_ALERT_WINDOW permission nudge so it can have a
        // higher importance than the ongoing FGS status row (which is
        // intentionally LOW so it doesn't make sound on every tool).
        private const val OVERLAY_NUDGE_CHANNEL_ID = "overlay_permission_nudge"
        private const val OVERLAY_NUDGE_NOTIFICATION_ID = 9002

        /**
         * [T-android-overlay-completion-survives-stop] How long a completed
         * capsule may hold the foreground service alive waiting to be tapped.
         * Long enough that a user who glances at their phone within a few
         * minutes still sees the result; short enough that a forgotten task
         * cannot pin an FGS + wake lock indefinitely.
         */
        private const val COMPLETION_LINGER_TIMEOUT_MS = 5 * 60 * 1000L

        private const val EXTRA_SESSION_COUNT = "session_count"
        private const val EXTRA_TOOL_STATUS = "tool_status"
        // [T-android-live-update-chip] Chip timer refresh period.
        private const val CHIP_TICK_MS = 1_000L

        private const val ACTION_STOP = "com.openminis.app.STOP_AGENT_SERVICE"

        /**
         * [perf/wakelock-timeout] Upper bound on a single wake-lock hold.
         * Ten minutes comfortably exceeds a normal tool/stream segment, and a
         * live turn renews the ceiling before it lapses (see
         * [startWakeLockRenewal]) — so this bound is invisible to healthy
         * runs and only ever bites a session that is "active" on paper while
         * nothing is actually driving it.
         */
        private const val WAKELOCK_CEILING_MS = 10 * 60 * 1000L

        /** How often a still-progressing turn re-arms [WAKELOCK_CEILING_MS]. */
        private const val WAKELOCK_RENEW_INTERVAL_MS = 5 * 60 * 1000L

        /**
         * [perf/wakelock-timeout] A turn with no observable forward progress
         * (no stream flush, no tool-status change) for this long stops
         * extending the lease. Combined with [WAKELOCK_CEILING_MS] this caps
         * any single "stuck active" tail at roughly ceiling + this window,
         * instead of the unbounded pin the old always-held lock produced.
         * Generous on purpose: a legitimately silent long tool run is covered
         * separately by `isToolRunning` (see the renewal loop), and genuine
         * stream silence is already bounded by the 30 s first-chunk timeout
         * and the 5 min stream-idle stall watchdog.
         */
        private const val WAKELOCK_PROGRESS_STALE_MS = 15 * 60 * 1000L

        /**
         * Starts or updates the foreground service with current status.
         */
        /**
         * [T-scheduled-active-session-android] True between onCreate and
         * onDestroy. Lets the scheduled hold refresh or stop a running service
         * without ever starting one from the background.
         */
        @Volatile
        var isAlive: Boolean = false
            private set

        /**
         * Start or refresh the service. Returns false when the system refused
         * the start.
         *
         * [T-fgs-start-not-allowed-guard] On Android 12+ a
         * startForegroundService() from the background without a start
         * exemption throws ForegroundServiceStartNotAllowedException (an
         * IllegalStateException). Nothing caught it, so a turn that started
         * in the background - a debug chat.prompt, or a continuation after an
         * alarm's allow-list window closed - crashed the whole process from
         * SessionActivityTracker.setActive, and two such crashes put the app
         * in safe mode (Pixel 4a, 18:45:46 and 18:53:02). The run itself does
         * not need the service to proceed: the refusal is logged, the run
         * continues without it, and SessionActivityTracker retries when the
         * app comes back to the foreground.
         */
        fun startService(context: Context, sessionCount: Int, toolStatus: String): Boolean {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                putExtra(EXTRA_SESSION_COUNT, sessionCount)
                putExtra(EXTRA_TOOL_STATUS, toolStatus)
            }
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (e: IllegalStateException) {
                val kind = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is android.app.ForegroundServiceStartNotAllowedException
                ) "ForegroundServiceStartNotAllowedException" else e.javaClass.simpleName
                com.openminis.app.logging.AppLogger.warning(
                    TAG,
                    "start refused ($kind): ${e.message} - the run continues without the foreground service; " +
                        "retried when the app comes to the foreground",
                )
                false
            }
        }

        /**
         * Stops the foreground service.
         */
        fun stopService(context: Context) {
            val intent = Intent(context, AgentForegroundService::class.java)
            context.stopService(intent)
        }
    }

    private var startTimeMs: Long = 0L
    /**
     * Partial wake lock acquired while the foreground service is alive.
     * Required because Android can put the CPU to sleep even with a
     * foreground service running — Doze can suspend non-FGS background
     * threads, and on some OEM ROMs (MIUI, EMUI, ColorOS) the CPU
     * throttles aggressively after screen-off. Without this lock, long
     * shell commands can stall mid-stream when the device sleeps.
     *
     * Held only while the service runs; released in [onDestroy] so we
     * never leak across orientation changes or process restarts.
     */
    private var wakeLock: PowerManager.WakeLock? = null

    /**
     * [perf/wakelock-timeout] Renewal loop for the bounded wake lock. While
     * any session remains active it re-arms the ceiling; it exits when the
     * active set drains (or on service teardown). See [startWakeLockRenewal].
     */
    private var wakeLockRenewalJob: Job? = null

    /**
     * T-bg-overlay phase 2: floating tool-status overlay manager + its
     * collector scope. The overlay is *aspirational* — visible only when:
     *   1. User toggled `backgroundOverlayEnabled` ON, AND
     *   2. SYSTEM_ALERT_WINDOW is granted, AND
     *   3. App is currently backgrounded, AND
     *   4. A tool is in flight (isToolRunning), OR was recently in flight
     *      and we're in the 30-second linger window.
     * Falls back silently to Phase 1 notification when any precondition
     * fails. Bound to the service lifetime so onDestroy tears everything
     * down deterministically.
     */
    private var overlayController: ToolOverlayController? = null
    private val overlayScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // [T-android-live-update-chip] See ensureChipTicker().
    private var chipTickerJob: Job? = null
    private var lingerJob: Job? = null

    // [T-android-overlay-completion-pending] X9: linger a completed-state
    // capsule after the busy edge, but ONLY when the turn ended while the
    // app was backgrounded (and the overlay was eligible to show). Scoping
    // the flag to that exact busy→idle edge is what keeps the old
    // pre-show-if-busy regression out: lastOutcome / lastReplyExcerpt
    // persist across turns in the tracker, so any rule that consults them
    // without an edge guard re-pops the capsule on every later home-screen
    // visit. The flag clears on user dismissal (tap-to-open / X) and on
    // foreground (the user saw the reply in-app).
    private var hasCompletionPending = false
    private var wasBusy = false

    override fun onCreate() {
        super.onCreate()
        isAlive = true
        // Safe-mode bail-out. When CrashFrequencyDetector tripped in
        // MinisApp.onCreate, the Application skipped its lateinit init
        // for repositories — but a sticky FG service that was running
        // pre-crash will still be re-created by the system on the next
        // process spawn. Reading MinisApp.backgroundSettingsRepository
        // from ToolOverlayController.<init> here would throw
        // UninitializedPropertyAccessException and write a second crash
        // log, which is exactly the "detection logic recursively
        // crashing" pattern. Skip the overlay observer and let
        // onStartCommand satisfy the FG-deadline + stopSelf.
        if (com.openminis.app.crash.CrashFrequencyDetector.isSafeMode()) {
            Log.w(TAG, "safe-mode ON — skipping overlay/wake-lock bring-up")
            createNotificationChannel()
            return
        }
        createNotificationChannel()
        startTimeMs = SystemClock.elapsedRealtime()
        // [RC4] The CPU wakelock is no longer tied to the service lifecycle.
        // It is held only while an active stream is in flight — driven by
        // SessionActivityTracker.activeSessions (see startOverlayObserver's
        // wakelock collector). A present-only FGS (user composing/reading,
        // no stream) keeps the stable foreground adj without pinning the CPU.
        startOverlayObserver()
        startAskingObserver()
        Log.d(TAG, "Service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // [T-STALL-DIAG] Revival probe. `intent == null` means the SYSTEM
        // re-created this service under START_STICKY after the process died —
        // the suspected "dirty shell" path behind "killing the app doesn't
        // help". Log the call ordinal, whether this is a revival, and the
        // in-memory tracker state, which is what a revived process CANNOT have
        // restored (SessionActivityTracker is a plain object + StateFlow).
        //
        // Reading `activeSessions` empty on a revival is the smoking gun: the
        // service is being kept alive for streams that no longer exist.
        val call = onStartCommandCalls.incrementAndGet()
        val active = SessionActivityTracker.activeSessions.value
        println(
            "[T-STALL-DIAG] FGS onStartCommand#$call pid=${android.os.Process.myPid()} " +
                "revival=${intent == null} flags=$flags startId=$startId " +
                "activeSessions=${active.size}[${active.joinToString(",")}] " +
                "processAliveMs=${android.os.SystemClock.elapsedRealtime() - processStartElapsedMs} " +
                "slots=${SessionConcurrencyManager.diagSnapshot()}",
        )
        // Safe-mode: system restarted us under START_STICKY (intent==null)
        // after a crash. Satisfy the 5-second startForeground deadline
        // with a stub notification, then unwind. The crash share dialog
        // owns the UX from here; running a background service in this
        // state would re-trip the lateinit access that brought us down.
        if (com.openminis.app.crash.CrashFrequencyDetector.isSafeMode()) {
            try {
                val stub = androidx.core.app.NotificationCompat.Builder(this, CHANNEL_ID)
                    .setContentTitle("RikkaMinis")
                    .setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setOngoing(false)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        stub,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                } else {
                    startForeground(NOTIFICATION_ID, stub)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "safe-mode stub startForeground failed: ${t.message}")
            }
            stopSelf()
            return START_NOT_STICKY
        }
        // [T-android-fgs-start-after-stop] GH#329 backstop.
        //
        // The tracker now refuses to dispatch a start once the stop has been
        // decided (SessionActivityTracker.serviceLock), which removes the race
        // at its source. This is the second line of defence, for a start that
        // reaches us anyway — a queued Intent the system had already accepted
        // before the stop landed, or a future caller that bypasses the tracker.
        //
        // Android's rule is absolute: an instance created by
        // startForegroundService() MUST call startForeground() within ~5s or the
        // system kills the PROCESS with
        // ForegroundServiceDidNotStartInTimeException. "There is nothing to do"
        // is not an exemption — returning or calling stopSelf() without ever
        // promoting is precisely what trips it. So satisfy the contract first,
        // then unwind.
        //
        // The notification is removed in the same breath via
        // STOP_FOREGROUND_REMOVE, so the user sees nothing: the promote/demote
        // pair completes within one main-thread message, well under the frame
        // the shade would need to draw it. This is the pattern Android's own
        // docs prescribe for "started, but no longer needed".
        //
        // [T-fgs-idle-revival] This also covers `intent == null`: the system
        // re-creating the service under START_STICKY in a fresh process. The
        // tracker there is empty (presence, streams and overlay state live in
        // memory only), so the old `intent != null` exemption promoted a
        // "0 sessions | Idle" notification and returned START_STICKY again -
        // an ongoing notification and status-bar chip that nothing would ever
        // stop, reported as "the Agent is running" with no chat open.
        if (startHasNothingToRun(intent?.action, SessionActivityTracker.shouldRunServiceNow())) {
            Log.d(TAG, "start with nothing to run — satisfying the FG contract, then stopping")
            try {
                val stub = buildNotification(0, "Idle")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        stub,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                } else {
                    startForeground(NOTIFICATION_ID, stub)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    @Suppress("DEPRECATION")
                    stopForeground(true)
                }
            } catch (t: Throwable) {
                // Never let the backstop itself be the thing that crashes: a
                // failure here is strictly better than the process death it
                // exists to prevent.
                Log.w(TAG, "FG-contract stub failed: ${t.message}")
            }
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            // T50: the notification's Stop action — also cancel every
            // running agent loop. Without this, stopSelf() alone leaves
            // streamJobs running until the OS reclaims the process; the
            // user taps Stop and sees the notification go away but tools
            // keep firing in the background. SessionActivityTracker holds
            // the per-session cancel callbacks registered by each VM at
            // streamJob start.
            // [T-scheduled-active-session-android] ...and turn off the
            // scheduled tasks keeping chats active: otherwise their hold keeps
            // shouldRunService() true and the next refresh restarts the service.
            SessionActivityTracker.stopAllByUser()
            stopSelf()
            return START_NOT_STICKY
        }

        val sessionCount = intent?.getIntExtra(EXTRA_SESSION_COUNT, 0)
            ?: SessionActivityTracker.sessionCountForNotification()
        val toolStatus = intent?.getStringExtra(EXTRA_TOOL_STATUS)
            ?: SessionActivityTracker.statusForNotification()

        val notification = buildNotification(sessionCount, toolStatus)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        ensureChipTicker()

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Swipe-from-recents handler. Default Service behaviour on some OEM
     * builds is to silently end the service when the task is removed
     * even if it's a foreground service — we lose the streamJob, the
     * notification disappears, and the user thinks "Stop" was tapped.
     *
     * Re-anchor the service to its own intent and call startForeground
     * again. AOSP keeps it alive across task removal as long as at least
     * one active session is registered; if zero sessions remain (the
     * task removal raced a natural completion), [stopSelf] cleans up.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // [T-STALL-DIAG] Record the FULL keep-alive decision. The branch taken
        // here decides whether a swipe-away leaves a service behind that the
        // system will later revive with START_STICKY.
        val activeAtRemoval = SessionActivityTracker.activeSessions.value
        println(
            "[T-STALL-DIAG] FGS onTaskRemoved pid=${android.os.Process.myPid()} " +
                "activeSessions=${activeAtRemoval.size}[${activeAtRemoval.joinToString(",")}] " +
                "scheduled=${SessionActivityTracker.scheduledSessions.value.size} " +
                "decision=${if (activeAtRemoval.isEmpty() && SessionActivityTracker.scheduledSessions.value.isEmpty()) "stopSelf" else "KEEP-ALIVE"} " +
                "slots=${SessionConcurrencyManager.diagSnapshot()}",
        )
        // T166: swiping from recents kills the Activity but the FG
        // service should survive iff a stream is still running. Pure
        // presence (user was reading a chat, then swiped away) is no
        // longer a reason to keep alive — they explicitly dismissed
        // the app, so clear presence here and re-evaluate.
        SessionActivityTracker.clearPresence()
        // [T-scheduled-active-session-android] A chat waiting on its own
        // scheduled task is still processing: swiping the app away keeps the
        // service, as a running loop does.
        if (SessionActivityTracker.activeSessions.value.isEmpty() &&
            SessionActivityTracker.scheduledSessions.value.isEmpty()
        ) {
            Log.d(TAG, "onTaskRemoved with no active or scheduled sessions, stopping self")
            stopSelf()
            return
        }
        Log.d(TAG, "onTaskRemoved with ${SessionActivityTracker.activeSessions.value.size} active session(s) — keeping service alive")
        // Re-issue the foreground notification with current state so the
        // OS sees us as a "live" foreground service after the task tear-
        // down. Without this, OEM ROMs sometimes downgrade us to a plain
        // background service and reclaim within ~60 s.
        val notification = buildNotification(
            SessionActivityTracker.sessionCountForNotification(),
            SessionActivityTracker.statusForNotification(),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    // [T-android-overlay-landscape-width-rotation-drift] A Service receives
    // raw configuration changes regardless of any manifest configChanges
    // filter. Forward orientation flips / multi-window resizes to the
    // overlay controller so the WindowManager capsule (which is not
    // recreated on rotation) re-clamps itself back into the new screen
    // bounds and picks up the new capped width.
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        overlayController?.onConfigurationChanged()
    }

    override fun onDestroy() {
        // [RC4] The wakelock is normally driven by the active-stream collector
        // below; releaseWakeLock() here is a defensive final cleanup (it is
        // idempotent) so a service teardown can never leave a wakelock behind.
        releaseWakeLock()
        try {
            overlayController?.hide()
        } catch (_: Throwable) {}
        overlayController = null
        overlayScope.cancel()
        super.onDestroy()
        Log.d(TAG, "Service destroyed")
    }

    /**
     * T-bg-overlay phase 2: collect the (foreground, toolName, toolStatus,
     * isToolRunning, toggle) tuple and reflect it into the overlay. We
     * combine() inside the service so the collector dies cleanly with
     * onDestroy and we never leak views across service restarts.
     *
     * Linger behaviour: when [SessionActivityTracker.isToolRunning] flips
     * false (tool finished), we don't hide immediately — Phase 2 spec
     * wants 30 s of "task ended" feedback while the app stays
     * backgrounded. Foreground transitions always hide instantly so the
     * overlay doesn't draw on top of the chat itself.
     */
    /**
     * [T-android-user-ask-chip] Re-post the ongoing notification whenever a
     * user_ask question starts or ends waiting (or its deadline moves), so the
     * ASKING phase - and the chip promotion that depends on the phase - is
     * right without waiting for the tracker's next start command.
     */
    private fun startAskingObserver() {
        overlayScope.launch {
            com.openminis.app.agent.userask.UserAskCenter.asks
                .map { askingStateFor(it.values) }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    refreshOngoingNotification()
                    ensureChipTicker()
                }
        }
    }

    /** [T-android-user-ask-chip] The question the notification shows while ASKING. */
    private fun askingNow() = askingStateFor(com.openminis.app.agent.userask.UserAskCenter.asks.value.values)

    private fun startOverlayObserver() {
        val app = applicationContext as? MinisApp ?: return
        overlayController = ToolOverlayController(applicationContext).apply {
            // [T-android-overlay-reply-status-34599] Tap-to-open or X
            // dismissal clears the lingered completion state so the
            // observer's AND-gate stops re-showing the capsule on
            // subsequent emissions (e.g. a stale toolStatus flip).
            // [T-android-overlay-completion-pending] Also drop the
            // completion-pending linger — the user has either opened the
            // session or explicitly dismissed. No re-emission is needed:
            // the controller hides itself on the dismissal path, and the
            // cleared flag only matters on the NEXT applyOverlayState pass.
            onDismissByUser = {
                hasCompletionPending = false
                SessionActivityTracker.dismissOverlay()
            }
        }
        val backgroundRepo = app.backgroundSettingsRepository

        overlayScope.launch {
            combine(
                app.isAppForegroundFlow,
                SessionActivityTracker.currentToolName,
                SessionActivityTracker.currentToolStatus,
                SessionActivityTracker.isToolRunning,
                backgroundRepo.backgroundOverlayEnabled,
                SessionActivityTracker.lastToolOutcome,
                SessionActivityTracker.lastReplyExcerpt,
                SessionActivityTracker.currentSessionId,
                SessionActivityTracker.currentToolTitle,
                SessionActivityTracker.cameraSuppressActive,
                SessionActivityTracker.lastToolName,
                SessionActivityTracker.lastToolTitle,
                SessionActivityTracker.lastToolStatus,
                SessionActivityTracker.activeSessions,
            ) { values: Array<Any?> ->
                @Suppress("UNCHECKED_CAST")
                val activeSessions = values[13] as Set<String>
                OverlayState(
                    isForeground = values[0] as Boolean,
                    toolName = values[1] as String?,
                    toolStatus = values[2] as String,
                    isRunning = values[3] as Boolean,
                    enabled = values[4] as Boolean,
                    lastOutcome = values[5] as ToolOutcome,
                    lastReplyExcerpt = values[6] as String?,
                    currentSessionId = values[7] as String?,
                    toolTitle = values[8] as String?,
                    cameraSuppress = values[9] as Boolean,
                    lastToolName = values[10] as String?,
                    lastToolTitle = values[11] as String?,
                    lastToolStatus = values[12] as String?,
                    hasActiveStream = activeSessions.isNotEmpty(),
                )
            }.distinctUntilChanged().collect { state -> applyOverlayState(state) }
        }

        // [RC4] CPU wakelock is held ONLY while an active stream is in
        // flight. We take `activeSessions` empty -> non-empty as "stream
        // started" (acquire) and non-empty -> empty as "stream ended"
        // (release). A present-only FGS (composing/reading, no stream) does
        // NOT pin the CPU — it keeps the stable foreground adj via the
        // notification alone. collectLatest would race release-on-empty with
        // a re-acquire; a plain collect on the StateFlow gives us every
        // observed value so the acquire/release edge logic stays correct.
        //
        // [perf/wakelock-timeout] HARD CEILING: the lock is acquired WITH a
        // timeout so a stuck/leaked `activeSessions` entry (killed streamJob,
        // OEM process kill mid-finalize, crash between setActive and the
        // finally) can never pin the CPU indefinitely — the original
        // "pocket warmer" failure mode. A live turn re-acquires on every
        // observed emission of the active set (the collector below re-arms
        // the ceiling whenever the lock is still wanted), so a genuinely
        // long stream keeps its lock; only a stale-or-absent collector lets
        // it lapse.
        overlayScope.launch {
            SessionActivityTracker.activeSessions.collect { active ->
                if (active.isNotEmpty()) {
                    acquireWakeLock()
                } else {
                    releaseWakeLock()
                }
            }
        }
    }

    private data class OverlayState(
        val isForeground: Boolean,
        val toolName: String?,
        val toolStatus: String,
        val isRunning: Boolean,
        val enabled: Boolean,
        val lastOutcome: ToolOutcome,
        val lastReplyExcerpt: String?,
        val currentSessionId: String?,
        val toolTitle: String?,
        val cameraSuppress: Boolean,
        val lastToolName: String?,
        val lastToolTitle: String?,
        val lastToolStatus: String?,
        // T-android-overlay-show-if-busy: at least one session has an
        // active streamJob (assistant generating reply). Together with
        // isRunning (tool executing) this is the only signal the overlay
        // uses to decide whether to surface — the previous "linger after
        // completion" semantics are dropped per spec.
        val hasActiveStream: Boolean,
    )

    private fun applyOverlayState(state: OverlayState) {
        val controller = overlayController ?: return
        val hasPerm = controller.hasOverlayPermission()

        // [T-android-overlay-show-if-busy] Overlay surfaces while the
        // agent is actively working — either an assistant streamJob is
        // mid-generation OR a tool is executing.
        // [T-android-overlay-completion-pending] X9 brings back a linger,
        // but edge-scoped: when busy flips false WHILE the overlay is
        // eligible and the app is backgrounded, the capsule stays in a
        // completed/replied rendering until the user taps it (open or X).
        // A turn that ends in the foreground sets nothing, so
        // backgrounding later does NOT re-pop — that edge guard is the
        // fix for the old regression where lastOutcome / lastReplyExcerpt
        // (which persist across turns) re-popped the capsule on every
        // home-screen visit.
        val isBusy = state.hasActiveStream || state.isRunning
        if (wasBusy && !isBusy && !state.isForeground && state.enabled &&
            hasPerm && !state.cameraSuppress
        ) {
            hasCompletionPending = true
            // [T-android-overlay-completion-survives-stop] Tell the tracker the
            // service still has a job to do. Otherwise the very next
            // setInactive() — which is what produced this edge — finds no
            // active session and no presence (Activity already destroyed) and
            // stops the service, taking the capsule with it.
            SessionActivityTracker.setOverlayCompletionPending(true)
        }
        wasBusy = isBusy
        val shouldShow = state.enabled && hasPerm && !state.isForeground &&
            !state.cameraSuppress &&
            (isBusy || hasCompletionPending)
        Log.d(
            TAG,
            "applyOverlayState fg=${state.isForeground} enabled=${state.enabled} " +
                "perm=$hasPerm streaming=${state.hasActiveStream} toolRunning=${state.isRunning} " +
                "cameraSuppress=${state.cameraSuppress} completionPending=$hasCompletionPending " +
                "toolName=${state.toolName} toolTitle=${state.toolTitle} shouldShow=$shouldShow shown=${controller.isShown}",
        )
        // [T-bg-overlay phase 2 fix] Permission nudge — the user opted in
        // via the Settings toggle but Android still rejects our
        // SYSTEM_ALERT_WINDOW. Post a high-importance notification that
        // deep-links to the system overlay-permission screen.
        if (state.enabled && !hasPerm && isBusy && !state.isForeground) {
            maybePostOverlayPermissionNudge()
        } else if (hasPerm) {
            // [T-android-overlay-nudge-stale] Clear the nudge once the grant
            // actually lands. The notification is setAutoCancel(true), so it
            // disappears if the user taps IT — but the grant is just as often
            // given from Settings > Display over other apps, or from the
            // in-app toggle's own deep-link (BackgroundSettingsScreen sends
            // the user to the same system screen and returns them here). In
            // those paths nothing dismissed it, so a stale "permission needed"
            // notification sat in the shade contradicting a now-working
            // overlay. Also re-arm the once-per-service latch so a LATER
            // revocation can nudge again — without this, one grant/revoke
            // cycle silenced the nudge for the rest of the service's life.
            clearOverlayPermissionNudge()
        }
        // Foreground / toggle-off / no-perm → hide immediately, cancel
        // any (legacy) linger timer. [T-android-overlay-foreground-hide]
        // We deliberately do NOT clear tracker state on a foreground
        // transition: the user only saw the chat, they didn't explicitly
        // dismiss the capsule. If they background the app again while a
        // tool is still running OR the post-completion linger hasn't been
        // explicitly cleared (X / tap-to-open route through
        // `onDismissByUser` → `dismissOverlay()`), the capsule should
        // reappear. Toggle-off / no-perm also leave tracker state alone
        // so a subsequent re-enable picks up where we left off.
        if (state.isForeground || !state.enabled || !hasPerm || state.cameraSuppress) {
            // [T-android-overlay-completion-pending] Foreground means the
            // user saw the reply in-app — drop the pending linger so a
            // later backgrounding doesn't re-pop a stale completion.
            // Toggle-off / no-perm / camera-suppress keep the flag, same
            // as they leave tracker state alone (see comment above): a
            // re-enable picks up where we left off.
            if (state.isForeground) {
                hasCompletionPending = false
                SessionActivityTracker.setOverlayCompletionPending(false)
            }
            lingerJob?.cancel()
            lingerJob = null
            hideOverlay()
            return
        }

        if (shouldShow) {
            // [T-android-overlay-completion-survives-stop] Only a BUSY state
            // cancels the linger timer. This cancel used to sit here
            // unconditionally, which was harmless when the linger was
            // unbounded — but the completion branch below now arms a timeout
            // job, and every subsequent emission re-enters this block, so an
            // unconditional cancel here would kill the timer on the very next
            // tick and restore the unbounded (now FGS-pinning) behaviour.
            if (isBusy) {
                lingerJob?.cancel()
                lingerJob = null
            }
            // [T-android-overlay-show-if-busy] When a tool is active the
            // tracker has live toolName/toolTitle/toolStatus; otherwise
            // (stream-only, no tool yet) those may be null/Idle, in which
            // case we fall back to the lastTool* snapshot from the most
            // recent tool of THIS turn so the capsule isn't a bare
            // spinner.
            // [T-android-overlay-stale-tool] Only fall back to the finished
            // tool's identity while the model is still WORKING on the same
            // turn — a streaming stretch between two tool calls, which is what
            // the fallback was added for.
            //
            // It used to apply unconditionally, and the capsule passes
            // isRunning=true on this branch, so a tool that had already
            // finished kept rendering as running: observed on device at
            // 10:57:55 with `toolRunning=false toolName=null` in the state and
            // the previous tool's glyph and title still on screen, then still
            // there minutes later on the launcher. Worse, at 10:58:01 the
            // bound session had moved on while the title had not, so the
            // capsule showed one task's tool above another task's id.
            //
            // Gating on isThinking/hasActiveStream keeps the no-bare-spinner
            // behaviour for the case it was written for and drops the snapshot
            // the moment the turn stops producing anything.
            val stillWorkingThisTurn = state.isRunning || state.isThinking || state.hasActiveStream
            val effectiveToolName =
                state.toolName ?: state.lastToolName?.takeIf { stillWorkingThisTurn }
            val effectiveToolTitle =
                state.toolTitle ?: state.lastToolTitle?.takeIf { stillWorkingThisTurn }
            val effectiveStatus = if (!state.toolStatus.equals("Idle", ignoreCase = true)) {
                state.toolStatus
            } else {
                state.lastToolStatus ?: state.toolStatus
            }
            // [T-android-overlay-multitask] Resolve the focused slot ONCE per
            // render and pass both halves down together, so the title and the
            // index can never describe different tasks.
            //
            // Read here rather than added to the combine() above: that call is
            // already at 17 flows (its positional `values[n]` indexing is the
            // reason this file renumbers so badly), and the slot list changes
            // only on session start/stop — both of which already push a state
            // emission through activeSessions.
            val slot = SessionActivityTracker.focusedTaskSlot()
            if (isBusy) {
                controller.show(
                    toolName = effectiveToolName,
                    statusText = effectiveStatus,
                    isRunning = true,
                    outcome = ToolOutcome.Unknown,
                    replyExcerpt = null,
                    targetSessionId = state.currentSessionId,
                    toolTitle = effectiveToolTitle,
                    // [T-android-overlay-streaming-state] isBusy is
                    // hasActiveStream || isRunning, so passing it alone told
                    // the capsule only "something is happening". Forward the
                    // tool half separately so it can distinguish an executing
                    // tool from the model merely streaming text — the latter
                    // must not show the previous tool's glyph and title, which
                    // effectiveToolName/-Title still carry by design.
                    isToolRunning = state.isRunning,
                    isThinking = state.isThinking,
                    sessionTitle = slot?.first?.title,
                    taskIndex = slot?.second ?: 0,
                    taskTotal = slot?.third ?: 0,
                )
            } else if (overlayWaitFor(state.scheduledWait, state.currentSessionId) != null) {
                // [T-port-sched-overlay-waiting] Between two fires of a scheduled
                // task the chat is not finished, it is waiting (iOS fa7adaf9e:
                // the Live Activity card turns into a countdown to the next run
                // instead of a completed card). Show that - "Next run · 2/3"
                // counting down - not the last run's "completed" and reply.
                // No 5-minute cap here: the schedule itself keeps the service,
                // and the capsule goes on its own when the run starts (busy) or
                // the schedule ends (wait gone -> the ordinary linger below).
                val wait = overlayWaitFor(state.scheduledWait, state.currentSessionId)!!
                lingerJob?.cancel()
                lingerJob = null
                controller.show(
                    toolName = null,
                    statusText = "",
                    isRunning = false,
                    outcome = ToolOutcome.Unknown,
                    replyExcerpt = null,
                    targetSessionId = state.currentSessionId ?: wait.sessionId,
                    toolTitle = null,
                    sessionTitle = slot?.first?.title ?: wait.chatTitle,
                    taskIndex = slot?.second ?: 0,
                    taskTotal = slot?.third ?: 0,
                    waiting = ToolOverlayController.Waiting(
                        statusText = waitStatusText(getString(R.string.scheduled_detail_next_run), wait.runCounter),
                        nextRunElapsedMs = wait.nextRunMs?.let {
                            wallClockToElapsedRealtime(it, System.currentTimeMillis(), SystemClock.elapsedRealtime())
                        },
                    ),
                )
            } else {
                // [T-android-overlay-completion-pending] Completion linger:
                // the turn ended while backgrounded. Render the controller's
                // existing completed state (outcome glyph + localized
                // completion word + reply excerpt row + visible X); it stays
                // until tap-to-open / X clears hasCompletionPending via
                // onDismissByUser, or a foreground transition does.
                // [T-android-overlay-completion-survives-stop] Cap the
                // linger. Before, an un-tapped capsule cost nothing once the
                // service had stopped for other reasons; now the pending flag
                // is itself a keep-alive reason, so an unbounded linger would
                // pin a foreground service (and its wake lock) forever on a
                // user who simply never came back. After the cap we clear the
                // latch, which drops the last keep-alive reason and lets the
                // tracker stop the service normally.
                if (lingerJob == null) {
                    lingerJob = overlayScope.launch {
                        delay(COMPLETION_LINGER_TIMEOUT_MS)
                        Log.d(TAG, "completion linger expired — releasing overlay keep-alive")
                        hasCompletionPending = false
                        lingerJob = null
                        SessionActivityTracker.setOverlayCompletionPending(false)
                        // Last: hideOverlay() also drops the finished slots, which
                        // were kept (and kept their numbers) only while the
                        // capsule was visible to show them.
                        hideOverlay()
                    }
                }
                controller.show(
                    toolName = effectiveToolName,
                    statusText = effectiveStatus,
                    isRunning = false,
                    outcome = state.lastOutcome,
                    replyExcerpt = state.lastReplyExcerpt,
                    targetSessionId = state.currentSessionId,
                    toolTitle = effectiveToolTitle,
                    // [T-android-overlay-multitask] A finished task still on
                    // screen keeps its index and its place in the total — "① of
                    // 2" must not start pointing at nothing the moment one of
                    // the two ends.
                    sessionTitle = slot?.first?.title,
                    taskIndex = slot?.second ?: 0,
                    taskTotal = slot?.third ?: 0,
                )
            }
            return
        }

        // Not busy AND no completion pending from this round — drop the
        // overlay if it's up. [T-android-overlay-completion-pending] With
        // the edge-scoped linger above, this branch now only fires when
        // the user already dismissed the completion (or none was pending,
        // e.g. the turn ended in foreground), so the old "task finished →
        // proactively hide" semantics still hold for those cases.
        hideOverlay()
    }

    /**
     * [T-android-overlay-multitask] Takes the capsule down AND drops the
     * finished task slots it was holding open. Running tasks keep theirs
     * ([T-android-overlay-hide-keeps-running-slots]).
     *
     * These two must not be separable. Finished slots are kept deliberately —
     * a task the user can still see has to stay numbered — but that only holds
     * while the capsule is up. Originally only the linger-expiry path cleared
     * them, so every other route down (this branch, the foreground
     * transition, the dynamic-island swap) left them behind, and the NEXT run
     * counted them: one task on screen reporting "3 of 3" after two earlier
     * runs. Reported as "实际执行的只有一个任务，怎么展示 2 of 2".
     */
    private fun hideOverlay() {
        overlayController?.let { if (it.isShown) it.hide() }
        // [T-android-overlay-hide-keeps-running-slots] Finished slots only: a
        // hide is often a foreground/camera/island transition while tasks
        // still run, and their slots are never re-registered mid-run.
        SessionActivityTracker.dropFinishedOverlayTasks()
    }

    private fun acquireWakeLock() {
        // [perf/wakelock-regression] The whole construction is guarded: the
        // collector that drives this runs on overlayScope (Main) — an
        // uncaught throw here would kill the overlay/wake-lock collector
        // coroutine for the life of the service. (The original code also had
        // this inside its try; the bounded-acquire rewrite must not regress.)
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val lock = wakeLock ?: pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "minis:inference",
            ).apply {
                setReferenceCounted(false)
            }.also { wakeLock = it }

            // [perf/wakelock-timeout] Bounded acquisition + safe renewal in
            // ONE call. On a non-reference-counted lock every acquire()
            // runs acquireLocked(), which (a) removes the previously queued
            // timeout releaser before posting the fresh one, and (b)
            // re-acquires at the system level even when mHeld was already
            // true (AOSP comment: "a subsequent call to acquire should
            // immediately acquire the wake lock once again despite never
            // having been explicitly released"). So repeated calls with a
            // timeout are exactly "extend the lease" — no isHeld guard,
            // which would silently skip the refresh and let a live turn
            // fall off its ceiling.
            //
            // The timeout is the last-resort bound: if every software
            // release path is lost (stuck activeSessions entry, crash
            // between setActive and the streamJob finally, collector death),
            // the CPU still unpins after the ceiling. Healthy long turns
            // are kept alive by [startWakeLockRenewal].
            lock.acquire(WAKELOCK_CEILING_MS)
            Log.d(TAG, "WakeLock acquired/renewed (ceiling ${WAKELOCK_CEILING_MS / 60_000}min)")
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock acquire failed: ${e.message}")
        }
        startWakeLockRenewal()
    }

    /**
     * [perf/wakelock-timeout] While any session is still active, re-arm the
     * wake-lock ceiling at [WAKELOCK_RENEW_INTERVAL_MS]. This is what keeps
     * the bounded acquisition safe for legitimate long turns: every renewal
     * interval the holder checks for LIVE evidence of work and extends the
     * lease only when it finds it. When the active set drains — or goes stale
     * with nothing running — the loop releases the lock itself.
     *
     * "Live evidence" is deliberately two-sided:
     *  - [SessionActivityTracker.progressAgeMs] fresh → the turn is producing
     *    stream output / tool-status changes (the normal hot path);
     *  - [SessionActivityTracker.isToolRunning] true → a tool is mid-flight
     *    and may legitimately emit nothing for many minutes (a long build,
     *    an apt install). Status polling is the progress signal here.
     *
     * A stuck `activeSessions` entry satisfies neither and therefore stops
     * renewing — the exact failure mode the old always-held lock turned into
     * an indefinite CPU pin.
     *
     * Runs on [overlayScope] (Main) on purpose: if the main thread wedges the
     * renewal loop stops running, and the pending ceiling expires on its own
     * — the fail-safe this change exists to provide.
     */
    private fun startWakeLockRenewal() {
        if (wakeLockRenewalJob?.isActive == true) return
        wakeLockRenewalJob = overlayScope.launch {
            while (isActive) {
                delay(WAKELOCK_RENEW_INTERVAL_MS)
                if (SessionActivityTracker.activeSessions.value.isEmpty()) break
                val progressing = SessionActivityTracker.progressAgeMs() < WAKELOCK_PROGRESS_STALE_MS
                val toolRunning = SessionActivityTracker.isToolRunning.value
                if (!progressing && !toolRunning) {
                    // No observable work for the whole stale window — do NOT
                    // extend; let the outstanding ceiling lapse on its own.
                    // The loop keeps polling so that if real progress resumes
                    // (e.g. a socket recovers) the lease is re-acquired.
                    Log.w(
                        TAG,
                        "WakeLock renewal skipped: no progress for " +
                            "${SessionActivityTracker.progressAgeMs() / 60_000}min, no tool running",
                    )
                    continue
                }
                try {
                    val lock = wakeLock ?: break
                    lock.acquire(WAKELOCK_CEILING_MS)
                    Log.d(TAG, "WakeLock renewed (progress=$progressing, tool=$toolRunning)")
                } catch (e: Exception) {
                    Log.w(TAG, "WakeLock renewal failed: ${e.message}")
                }
            }
            wakeLockRenewalJob = null
            // The loop only exits when the active set drained — release so we
            // do not rely solely on the collector's edge (they are both
            // idempotent; whichever runs first wins).
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLockRenewalJob?.cancel()
            wakeLockRenewalJob = null
            wakeLock?.let {
                if (it.isHeld) {
                    it.release()
                    Log.d(TAG, "WakeLock released")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock release failed: ${e.message}")
        } finally {
            wakeLock = null
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.bg_service_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.bg_service_channel_description)
                setShowBadge(false)
            }
            // [T-bg-overlay phase 2 fix] Higher-importance channel for the
            // SYSTEM_ALERT_WINDOW permission nudge. IMPORTANCE_DEFAULT
            // gets a heads-up surface so the user actually sees that the
            // overlay they enabled needs one more grant.
            val nudgeChannel = NotificationChannel(
                OVERLAY_NUDGE_CHANNEL_ID,
                getString(R.string.bg_overlay_nudge_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = getString(R.string.bg_overlay_nudge_channel_description)
                setShowBadge(true)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
            manager.createNotificationChannel(nudgeChannel)
        }
    }

    /**
     * [T-bg-overlay phase 2 fix] Throttle for the SAW permission nudge.
     * `true` after the first emission this service lifetime so a single
     * agent loop that calls 10 tools doesn't post 10 identical
     * heads-up notifications. Reset on service destroy so a fresh
     * launch after the user has had a chance to think about it can
     * remind them again.
     */
    private var overlayNudgePosted: Boolean = false

    /**
     * [T-android-overlay-nudge-stale] Drop a previously posted nudge and re-arm
     * the latch. Called from the overlay observer as soon as the grant is
     * observed, so the shade never keeps a "grant this permission" prompt for a
     * permission the user already granted.
     */
    private fun clearOverlayPermissionNudge() {
        if (!overlayNudgePosted) return
        overlayNudgePosted = false
        try {
            getSystemService(NotificationManager::class.java)
                ?.cancel(OVERLAY_NUDGE_NOTIFICATION_ID)
            Log.d(TAG, "overlay permission nudge cleared (SAW now granted)")
        } catch (e: Throwable) {
            Log.w(TAG, "overlay permission nudge cancel failed: ${e.message}")
        }
    }

    private fun maybePostOverlayPermissionNudge() {
        if (overlayNudgePosted) return
        overlayNudgePosted = true
        try {
            val mgrIntent = Intent(
                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:$packageName"),
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            val pi = PendingIntent.getActivity(
                this,
                2,
                mgrIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(this, OVERLAY_NUDGE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(R.string.bg_overlay_nudge_title))
                .setContentText(getString(R.string.bg_overlay_nudge_body))
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText(getString(R.string.bg_overlay_nudge_body)),
                )
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .build()
            val mgr = getSystemService(NotificationManager::class.java)
            mgr?.notify(OVERLAY_NUDGE_NOTIFICATION_ID, notif)
            Log.d(TAG, "overlay permission nudge posted (SAW not granted but toggle is ON)")
        } catch (e: Throwable) {
            Log.w(TAG, "overlay permission nudge failed: ${e.message}", e)
        }
    }

    private fun buildNotification(sessionCount: Int, toolStatus: String): Notification {
        // [T-android-live-update-completed] The service outlives the task: it
        // stays alive while the user is merely *present* in a chat (see
        // SessionActivityTracker.shouldRunService), so after the agent finishes
        // the ongoing notification / Live Update chip remains on screen. Anchor
        // the elapsed time to the task's finish moment when there is one, so the
        // timer freezes at the real run duration instead of counting service
        // uptime forever — the reported bug was a completed task whose dynamic
        // island kept ticking as though it were still running.
        val finishedAtMs = SessionActivityTracker.lastTaskFinishedAtMs.value
        // [T-port-sched-wait-notification] Nothing running and a chat waiting
        // for its next scheduled run: the WAITING phase, not "completed" - the
        // previous run's finish stamp is still set between fires, and resting
        // on it hid Stop (stopAllByUser) for exactly the window it was built
        // for.
        val scheduledWait = SessionActivityTracker.scheduledWait.value
            ?.takeIf { SessionActivityTracker.activeSessions.value.isEmpty() }
        // [T-android-user-ask-chip] A question waiting for the user.
        val asking = askingNow()
        val isCompleted = scheduledWait == null && asking == null &&
            finishedAtMs != null && SessionActivityTracker.activeSessions.value.isEmpty()
        val endMs = if (isCompleted) finishedAtMs!! else SystemClock.elapsedRealtime()
        // Anchor to the current run's start, not the service's. The service is
        // created once per presence window and outlives individual tasks, so
        // startTimeMs would report "time spent in this chat" — and a second task
        // in the same sitting would show a duration that already included the
        // first. Fall back to startTimeMs for the presence-only case (user in a
        // chat having never run anything), where no run anchor exists.
        val anchorMs = SessionActivityTracker.currentRunStartedAtMs.value ?: startTimeMs
        val elapsedMs = (endMs - anchorMs).coerceAtLeast(0L)
        val timeString = chipTimerText(elapsedMs)

        // [T-android-notification-chronometer] Wall-clock instant this run
        // began, for setWhen()/setUsesChronometer().
        //
        // The conversion is NOT optional. Every anchor in this file is
        // SystemClock.elapsedRealtime() (SessionActivityTracker stamps both
        // currentRunStartedAtMs and lastTaskFinishedAtMs from it), which counts
        // from BOOT. setWhen() is interpreted as System.currentTimeMillis().
        // Feeding an elapsedRealtime value straight in would place the timer's
        // origin at the epoch plus the device's uptime — on a phone up for five
        // days the chip would read "120:00:00" and climb. So rebase: take how
        // long ago the anchor was, and subtract that from the wall clock.
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val nowWallMs = System.currentTimeMillis()
        val runStartWallMs = elapsedRealtimeToWallClock(anchorMs, nowElapsedMs, nowWallMs)
        // Completed: freeze at the finish instant so `when` reads as the moment
        // the task ended rather than continuing to tick.
        val finishedWallMs = elapsedRealtimeToWallClock(endMs, nowElapsedMs, nowWallMs)

        val mainIntent = Intent(this, Class.forName("com.openminis.app.MainActivity")).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            mainIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, AgentForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sessionLabel = resources.getQuantityString(
            R.plurals.bg_service_sessions, sessionCount, sessionCount,
        )

        // T-bg-overlay phase 1: enrich the ongoing notification.
        // Title:   "Minis is using <Tool>"  (or session-count summary when idle/between turns)
        // Text:    one-line "<sessionLabel> · <elapsed>" so the always-visible row stays compact
        // BigText: full status string from SessionActivityTracker.currentToolStatus when expanded
        // Progress: indeterminate while a tool is in flight (isToolRunning), hidden otherwise
        // The system Doze-friendly setOnlyAlertOnce keeps repeated rebuilds silent.
        val toolName = SessionActivityTracker.currentToolName.value
        val toolTitle = SessionActivityTracker.currentToolTitle.value
        // [T-android-user-ask-chip] While a question waits, user_ask is the
        // "running" tool; a spinning progress bar would say the agent is busy.
        val isToolRunning = SessionActivityTracker.isToolRunning.value && askingNow() == null
        val hasActiveSessions = SessionActivityTracker.activeSessions.value.isNotEmpty()

        // [T-android-live-update-content] One phase drives icon, title and
        // text, resolved by the same pure function the unit tests cover.
        // Phases: COMPLETED (resting, checkmark, frozen time) / TOOL (tool
        // glyph + tool title) / THINKING (reasoning, no text yet) /
        // GENERATING (visible reply streaming) / IDLE (presence only).
        // Previously a finished task, a running tool and plain streaming
        // shared the generic "Minis Agent Active" title and a grey wrench,
        // and the tool title was the sentence "Minis is using Shell", which
        // OEM chips truncated to "Minis is usin…".
        val phase = resolveAgentPhase(
            isCompleted = isCompleted,
            toolName = toolName,
            isThinking = SessionActivityTracker.isThinking.value,
            hasActiveSessions = hasActiveSessions,
            isScheduledWaiting = scheduledWait != null,
            isAwaitingAnswer = asking != null,
        )
        // [T-fgs-presence-no-chip] Merely present in a chat: a plain row, see
        // isPresenceOnly. Re-evaluated on every rebuild, so the start command a
        // run's setActive dispatches re-posts it promoted, and the one the
        // tracker dispatches when the last reason other than presence goes
        // away re-posts it demoted.
        val presenceOnly = isPresenceOnly(
            phase,
            hasScheduledHold = SessionActivityTracker.scheduledSessions.value.isNotEmpty(),
        )
        val smallIcon = notificationSmallIconFor(phase, toolName, waitHasClock = scheduledWait?.nextRunMs != null)
        val soulName = SoulStore.cachedMetadata.value.name.ifBlank { SoulMetadata.DEFAULT.name }
        val titleText = when (phase) {
            AgentPhase.COMPLETED -> getString(R.string.bg_service_notification_title_completed)
            AgentPhase.TOOL -> toolRowTitle(toolName!!, toolTitle)
            AgentPhase.THINKING, AgentPhase.GENERATING -> soulName
            AgentPhase.IDLE -> getString(R.string.bg_service_notification_title)
            // iOS's waiting card is titled with the conversation.
            AgentPhase.WAITING -> scheduledWait?.chatTitle
                ?: scheduledWait?.label?.takeIf { it.isNotBlank() }
                ?: getString(R.string.notif_scheduled_waiting)
            // The chat that asks, like the question's own notification.
            AgentPhase.ASKING -> asking?.sessionTitle ?: getString(R.string.user_ask_needs_answer)
        }
        // [T-port-sched-running-counter] While a scheduled fire runs in a chat
        // it keeps active, the running status carries the run counter.
        val firingCounter = SessionActivityTracker.scheduledFiring.value
            ?.takeIf { it.sessionId in SessionActivityTracker.activeSessions.value }
            ?.runCounter
        val collapsedText = when (phase) {
            // Completed is a RESTING state: the chronometer is off, so the
            // total run time has to stay in the text or it would vanish.
            // [T-port-sched-completed-copy] No "0 sessions" when nothing is left.
            AgentPhase.COMPLETED -> if (sessionCount > 0) {
                getString(completedTextResFor(sessionCount), sessionLabel, timeString)
            } else {
                getString(completedTextResFor(sessionCount), timeString)
            }
            // [T-android-notification-chronometer] No baked-in time while
            // running — the system Chronometer (compat branch) or the ticked
            // shortCriticalText (promoted branch) renders the clock.
            AgentPhase.TOOL -> getString(
                R.string.bg_service_notification_text_running,
                sessionLabel,
                withRunCounter(humanizeToolStatus(toolStatus, toolName), firingCounter),
            )
            AgentPhase.THINKING -> getString(
                R.string.bg_service_notification_text_running,
                sessionLabel,
                withRunCounter(getString(R.string.overlay_thinking), firingCounter),
            )
            AgentPhase.GENERATING -> getString(
                R.string.bg_service_notification_text_running,
                sessionLabel,
                withRunCounter(getString(R.string.overlay_streaming), firingCounter),
            )
            AgentPhase.IDLE -> getString(R.string.bg_service_notification_text_running, sessionLabel, toolStatus)
            // "1 session | Next run · 2/30"; the countdown is the chronometer.
            AgentPhase.WAITING -> getString(
                R.string.bg_service_notification_text_running,
                sessionLabel,
                waitStatusText(getString(R.string.scheduled_detail_next_run), scheduledWait?.runCounter),
            )
            // "1 session | Waiting for your answer…"; the countdown is the chronometer.
            AgentPhase.ASKING -> getString(
                R.string.bg_service_notification_text_running,
                sessionLabel,
                getString(R.string.user_ask_waiting),
            )
        }
        val clock = notificationClockFor(
            phase = phase,
            runStartWallMs = runStartWallMs,
            finishedWallMs = finishedWallMs,
            nextRunWallMs = scheduledWait?.nextRunMs,
            nowWallMs = nowWallMs,
            presenceOnly = presenceOnly,
            askExpiresWallMs = asking?.expiresAtMs,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(toolSmallIconRes(toolName))
            // [T-notification-brand] Brand tint so the ongoing row reads as
            // "Minis" at a glance instead of a generic system service
            // notification. setColor tints the small icon + title. The large
            // app icon (setLargeIcon) was dropped per user request — the small
            // status-bar icon carries the identity, keeping the row compact.
            .setColor(ContextCompat.getColor(this, R.color.notification_brand_color))
            .setContentTitle(titleText)
            .setContentText(collapsedText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(collapsedText))
            .setOngoing(true)
            // [T-android-notification-chronometer] Let the system render the
            // clock. SystemUI binds a real Chronometer view for this, so it
            // ticks once a second locally — no notify() per second, which would
            // be rate-limited as a notification flood and cost wakeups.
            // Completed freezes at the finish instant (chronometer off, `when`
            // pinned there); running counts up from the run's start; waiting
            // counts down to the next run (notificationClockFor).
            .setShowWhen(clock.showWhen)
            .setWhen(clock.whenMs)
            .setUsesChronometer(clock.usesChronometer)
            .setChronometerCountDown(clock.countDown)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)

        // [T-android-live-update-completed] Same rule as the promoted branch:
        // no Stop once there is nothing left to stop.
        if (!isCompleted) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.bg_service_stop_action),
                stopPendingIntent,
            )
        }

        if (isToolRunning) {
            // Tools rarely report determinate progress (shell/browser/a11y
            // are open-ended). Always indeterminate while a tool is in
            // flight; explicitly drop progress when not, so the bar
            // disappears at idle/between-turn moments.
            builder.setProgress(0, 0, true)
        }

        return builder.build()
    }

    /**
     * T-bg-overlay phase 1: human-readable label per tool, mirroring
     * `ChatScreen.kt:5974 toolTitleLabel` so the notification's title
     * matches what the in-app FloatingToolStatusBar shows. Falls back
     * to the raw tool name for unknowns rather than a generic string,
     * so the user still gets a hint about what's running.
     */
    private fun toolDisplayLabel(toolName: String): String = when (toolName) {
        "shell_execute" -> "RikkaMinis is using Shell"
        "file_read" -> "RikkaMinis is reading File"
        "file_write" -> "RikkaMinis is using Editor"
        "file_edit" -> "RikkaMinis is editing File"
        "browser_use" -> "RikkaMinis is using Browser"
        "read_image" -> "RikkaMinis is reading Image"
        "memory_write", "memory_get" -> "RikkaMinis is using Memory"
        "web_search" -> "RikkaMinis is using Search"
        else -> "RikkaMinis is using $toolName"
    }

    /**
     * T-bg-overlay phase 1: pick a system small-icon hint per tool kind.
     * Notification small icons must be tintable monochrome — we use
     * built-in framework drawables instead of pulling in app icon
     * resources to avoid the Android < 24 "white square" fallback for
     * vector drawables. The default (`ic_menu_manage`) preserves the
     * pre-T pixel-identical look for idle / between-turn rebuilds.
     */
    private fun toolSmallIconRes(toolName: String?): Int = when (toolName) {
        "shell_execute" -> android.R.drawable.ic_menu_edit
        "file_read", "read_image" -> android.R.drawable.ic_menu_view
        "file_write", "file_edit" -> android.R.drawable.ic_menu_edit
        "browser_use" -> android.R.drawable.ic_menu_compass
        "memory_write", "memory_get" -> android.R.drawable.ic_menu_save
        "web_search" -> android.R.drawable.ic_menu_search
        else -> android.R.drawable.ic_menu_manage
    }
}

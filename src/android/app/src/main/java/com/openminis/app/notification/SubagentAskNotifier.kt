package com.openminis.app.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.openminis.app.R
import com.openminis.app.logging.AppLogger

/**
 * [feat/subagent-ask-notify] "A sub-agent is waiting for your answer."
 *
 * [T-subagent-ask-user] already routes a child's `ask_user` into the chat's
 * own dialog, which is right when the user is looking at that chat. The hole
 * is everywhere else:
 *  - the run is DETACHED and the user moved to another conversation;
 *  - the user is on the sub-agent detail page (that page renders the dialog,
 *    but only for the run it shows);
 *  - the app is in the background — the dialog is composed nowhere, so the
 *    child sits on the queue until its `timeout_seconds` expires and then
 *    proceeds on a guess the user never saw. A question you never saw is worse
 *    than no question: the report reads as if the ambiguity was resolved.
 *
 * So a child's question also posts a tray notification. Tapping it deep-links
 * into the chat, where the SAME queue renders the SAME dialog — this does not
 * add a second answer path, it only guarantees the first one is visible.
 *
 * Deliberately NOT gated on "is the app foreground": a question from a
 * background run can arrive while the user is reading an unrelated chat, and
 * the notification is cheap, dismissible and auto-cancels on tap.
 */
object SubagentAskNotifier {

    private const val TAG = "SubagentAskNotifier"
    private const val CHANNEL_ID = "minis_subagent_question_v1"

    /**
     * Post (or refresh) the question notification.
     *
     * @param questionId stable id of the ask (the queue request id) — two
     *   questions from the same agent must not collapse into one row.
     */
    fun notify(
        context: Context,
        sessionId: String,
        agentLabel: String,
        question: String,
        questionId: String,
    ) {
        if (!notificationsAllowed(context)) return
        runCatching {
            ensureChannel(context)
            val nm = NotificationManagerCompat.from(context)
            val body = question.trim().take(300)
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setColor(ContextCompat.getColor(context, R.color.notification_brand_color))
                .setContentTitle(
                    context.getString(R.string.notif_subagent_question_title, agentLabel),
                )
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(chatIntent(context, sessionId, questionId))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                // No sound/haptics by default: a batch of four children can
                // ask four questions in a minute, and each buzz would be a
                // penalty for delegating.
                .build()
            nm.notify(notificationId(questionId), notif)
        }.onFailure { AppLogger.warning(TAG, "ask notification failed: ${it.message}") }
    }

    /** Auto-cancel is the normal path; this removes it when the answer arrives first. */
    fun clear(context: Context, questionId: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(notificationId(questionId)) }
    }

    private fun notificationId(questionId: String): Int =
        (questionId.hashCode() * 31 + 0x51) and 0x7fffffff

    private fun chatIntent(context: Context, sessionId: String, questionId: String): PendingIntent {
        val launch = Intent(Intent.ACTION_VIEW, Uri.parse("minis://session/$sessionId")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            notificationId(questionId),
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * POST_NOTIFICATIONS is a runtime permission: without it `notify()` is a
     * no-op on API 33+ and throws on some OEM builds of older versions. The
     * manifest always declares it; the question is the RUNTIME grant, so ask
     * the notification manager rather than the manifest.
     */
    private fun notificationsAllowed(context: Context): Boolean = runCatching {
        val nm = NotificationManagerCompat.from(context)
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || nm.areNotificationsEnabled()
    }.getOrDefault(false)

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = ContextCompat.getSystemService(context, NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_subagent_question_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notif_subagent_question_channel_description)
                enableVibration(false)
                setShowBadge(true)
            },
        )
    }
}
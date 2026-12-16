package com.openminis.app.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.openminis.app.MainActivity
import com.openminis.app.R
import com.openminis.app.data.db.PendingQuestionEntity
import com.openminis.app.data.repository.AssistantQuestionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Notification UI is a projection of persisted state; receiver only writes via the repository. */
object AssistantQuestionNotifier {
    const val ACTION_ANSWER = "com.openminis.app.action.ANSWER_ASSISTANT_QUESTION"
    const val EXTRA_QUESTION_ID = "assistant_question_id"
    const val EXTRA_OPTION_INDEX = "assistant_question_option"
    const val EXTRA_EXPECTED_STEP = "assistant_question_expected_step"
    const val EXTRA_SKIP = "assistant_question_skip"
    private const val REMOTE_INPUT_KEY = "assistant_question_reply"
    private const val CHANNEL = "assistant_question_v1"
    private const val NOTIFICATION_BASE = 810000

    fun show(context: Context, id: String, sessionId: String, title: String, question: String, options: List<String>, expectedStep: Int = 0, stepCount: Int = 1, allowFreeText: Boolean = options.isEmpty()) {
        ensureChannel(context)
        val open = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = android.net.Uri.parse("minis://session/$sessionId?question=$id")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(context, id.hashCode(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stepText = context.getString(R.string.assistant_question_step_count, expectedStep + 1, stepCount)
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_question)
            .setContentTitle(title.ifBlank { context.getString(R.string.assistant_question_title) })
            .setContentText("$stepText · $question")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$stepText\n$question"))
            .setContentIntent(openPending).setAutoCancel(false).setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)

        if (options.size in 1..3 && !allowFreeText) {
            options.forEachIndexed { index, label ->
                builder.addAction(answerAction(context, id, expectedStep, index, label.take(28)))
            }
        } else {
            // Android displays at most three actions; a single RemoteInput keeps all choices reachable.
            builder.addAction(answerAction(context, id, expectedStep, null,
                context.getString(R.string.assistant_question_reply), options.takeIf { it.isNotEmpty() }, allowFreeText))
        }
        if (options.size != 3 || allowFreeText) {
            builder.addAction(answerAction(context, id, expectedStep, null,
                context.getString(R.string.assistant_question_skip), skip = true))
        }
        NotificationManagerCompat.from(context).notify(notificationId(id), builder.build())
    }

    fun showAnswered(context: Context, id: String, title: String, answer: String) {
        ensureChannel(context)
        NotificationManagerCompat.from(context).notify(notificationId(id),
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification_question)
                .setContentTitle(context.getString(R.string.assistant_question_answered_title, title))
                .setContentText(answer.take(180)).setAutoCancel(true).setOnlyAlertOnce(true).build())
    }

    fun dismiss(context: Context, id: String) = NotificationManagerCompat.from(context).cancel(notificationId(id))

    fun restore(context: Context, row: PendingQuestionEntity) {
        val step = row.steps().getOrNull(row.currentStep) ?: return
        show(context, row.id, row.sessionId, row.title, step.question, step.options, row.currentStep, row.steps().size, step.allowFreeText)
    }

    private fun answerAction(context: Context, id: String, step: Int, option: Int?, label: String, choices: List<String>? = null, freeText: Boolean = false, skip: Boolean = false): NotificationCompat.Action {
        val intent = Intent(context, AssistantQuestionAnswerReceiver::class.java).apply {
            action = ACTION_ANSWER
            putExtra(EXTRA_QUESTION_ID, id)
            putExtra(EXTRA_EXPECTED_STEP, step)
            if (option != null) putExtra(EXTRA_OPTION_INDEX, option)
            if (skip) putExtra(EXTRA_SKIP, true)
            data = android.net.Uri.Builder().scheme("minis-question").authority("answer")
                .appendPath(id).appendPath("step").appendPath(step.toString())
                .appendPath("action").appendPath(option?.toString() ?: if (skip) "skip" else "reply").build()
        }
        val remote = freeText || choices != null
        val mutability = if (remote) {
            if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        } else PendingIntent.FLAG_IMMUTABLE
        val pending = PendingIntent.getBroadcast(context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or mutability)
        val action = NotificationCompat.Action.Builder(0, label, pending)
        if (remote) {
            val input = RemoteInput.Builder(REMOTE_INPUT_KEY)
                .setLabel(context.getString(if (freeText) R.string.assistant_question_free_text else R.string.assistant_question_reply))
                .setAllowFreeFormInput(freeText)
            if (choices != null) input.setChoices(choices.toTypedArray())
            action.addRemoteInput(input.build())
        }
        return action.build()
    }

    private fun notificationId(id: String) = NOTIFICATION_BASE + (id.hashCode() and 0x7ffff)
    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL) == null) manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.assistant_question_channel_name), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = context.getString(R.string.assistant_question_channel_description)
                })
        }
    }
}

class AssistantQuestionAnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AssistantQuestionNotifier.ACTION_ANSWER) return
        val id = intent.getStringExtra(AssistantQuestionNotifier.EXTRA_QUESTION_ID) ?: return
        val expectedStep = intent.getIntExtra(AssistantQuestionNotifier.EXTRA_EXPECTED_STEP, -1)
        if (expectedStep < 0) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repository = AssistantQuestionRepository(context.applicationContext)
                val option = if (intent.hasExtra(AssistantQuestionNotifier.EXTRA_OPTION_INDEX)) intent.getIntExtra(AssistantQuestionNotifier.EXTRA_OPTION_INDEX, -1) else null
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REMOTE_INPUT_KEY)?.toString()
                val skip = intent.getBooleanExtra(AssistantQuestionNotifier.EXTRA_SKIP, false)
                if (repository.answer(id, expectedStep, option, text, skip)) {
                    val row = repository.get(id) ?: return@launch
                    AssistantQuestionNotifier.dismiss(context, id)
                    if (row.status == PendingQuestionEntity.STATUS_PENDING) AssistantQuestionNotifier.restore(context, row)
                    else AssistantQuestionNotifier.showAnswered(context, id, row.title, row.resultBody())
                }
            } catch (failure: Throwable) {
                android.util.Log.e("AssistantQuestionReceiver", "Could not persist answer", failure)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object { const val REMOTE_INPUT_KEY = "assistant_question_reply" }
}

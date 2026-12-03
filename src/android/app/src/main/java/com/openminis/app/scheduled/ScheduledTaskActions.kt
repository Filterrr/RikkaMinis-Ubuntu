package com.openminis.app.scheduled

import android.content.Context
import com.openminis.app.data.ScheduledTask
import com.openminis.app.data.ScheduledTaskScheduler
import com.openminis.app.data.ScheduledTaskStore
import com.openminis.app.logging.AppLogger

/**
 * [feat/scheduled-agent-ux] One place for UI-side task mutations.
 *
 * The chat tool and the management screen must create/schedule tasks the same
 * way; duplicating "store.upsert + scheduler.schedule" in Compose would drift
 * (forget the alarm, forget the clamp). Pure-ish: Android Context only.
 */
object ScheduledTaskActions {

    data class Draft(
        val label: String,
        val prompt: String,
        val triggerAtMillis: Long,
        val daily: Boolean,
        val mode: String,
        val maxMinutes: Int = ScheduledTask.DEFAULT_AGENT_MINUTES,
        val outputMode: String = ScheduledTask.OUTPUT_DEDICATED,
        val outputSessionId: String? = null,
        /** [feat/scheduled-role-binding] Roster name, empty = general. */
        val agentRole: String? = null,
        /** [feat/scheduled-silent-patrol] Notify only on ALERT/failure. */
        val silentWhenOk: Boolean = false,
    )

    /** Create or replace a task; returns the persisted row, or null when invalid. */
    fun save(context: Context, existingId: String?, draft: Draft): ScheduledTask? {
        val prompt = draft.prompt.trim().take(ScheduledTask.MAX_PROMPT_CHARS)
        if (prompt.isEmpty()) return null
        val label = draft.label.trim().ifBlank { prompt.take(40) }.take(80)
        val now = System.currentTimeMillis()
        val existing = existingId?.let { id -> ScheduledTaskStore.load(context).firstOrNull { it.id == id } }

        var at = draft.triggerAtMillis
        if (at <= now) {
            at = if (draft.daily) {
                ScheduledTaskFormat.nextDailyAt(
                    hour = ScheduledTaskFormat.hourOf(at),
                    minute = ScheduledTaskFormat.minuteOf(at),
                    now = now,
                )
            } else {
                now + 60_000L
            }
        }

        val mode = ScheduledTask.normalizeMode(draft.mode)
        val outputMode = ScheduledTask.normalizeOutputMode(draft.outputMode)
        val task = ScheduledTask(
            id = existing?.id ?: ScheduledTaskStore.newId(),
            label = label,
            prompt = prompt,
            sessionId = existing?.sessionId,
            triggerAtMillis = at,
            daily = draft.daily,
            mode = mode,
            enabled = existing?.enabled ?: true,
            lastRunAtMillis = existing?.lastRunAtMillis ?: 0L,
            lastStatus = existing?.lastStatus.orEmpty(),
            lastSummary = existing?.lastSummary.orEmpty(),
            maxMinutes = ScheduledTask.clampAgentMinutes(draft.maxMinutes),
            outputMode = outputMode,
            outputSessionId = if (outputMode == ScheduledTask.OUTPUT_SESSION) {
                draft.outputSessionId?.trim()?.takeIf { it.isNotEmpty() }
            } else null,
            lastSessionId = existing?.lastSessionId,
            // [feat/scheduled-role-binding] Kept on edit when the caller does
            // not name one, so editing the schedule does not silently detach
            // the role the task was configured with.
            agentRole = draft.agentRole?.trim()?.takeIf { it.isNotEmpty() }
                ?: existing?.agentRole,
            silentWhenOk = draft.silentWhenOk,
        )
        return runCatching {
            ScheduledTaskStore.upsert(context, task)
            ScheduledTaskScheduler.schedule(context, task)
            task
        }.onFailure {
            AppLogger.warning("ScheduledTaskActions", "save failed: ${it.message}")
        }.getOrNull()
    }

    fun setEnabled(context: Context, task: ScheduledTask, enabled: Boolean) {
        val now = System.currentTimeMillis()
        var at = task.triggerAtMillis
        if (enabled && at <= now) {
            at = if (task.daily) {
                ScheduledTaskFormat.nextDailyAt(
                    hour = ScheduledTaskFormat.hourOf(at),
                    minute = ScheduledTaskFormat.minuteOf(at),
                    now = now,
                )
            } else {
                now + 60_000L
            }
        }
        val updated = task.copy(enabled = enabled, triggerAtMillis = at)
        runCatching {
            ScheduledTaskStore.upsert(context, updated)
            if (enabled) ScheduledTaskScheduler.schedule(context, updated)
            else ScheduledTaskScheduler.cancel(context, updated.id)
        }.onFailure { AppLogger.warning("ScheduledTaskActions", "toggle failed: ${it.message}") }
    }

    fun remove(context: Context, id: String) {
        runCatching {
            ScheduledTaskStore.remove(context, id)
            ScheduledTaskScheduler.cancel(context, id)
        }.onFailure { AppLogger.warning("ScheduledTaskActions", "remove failed: ${it.message}") }
    }

    fun runNow(context: Context, id: String) {
        runCatching { ScheduledAgentService.start(context, id, manual = true) }
            .onFailure { AppLogger.warning("ScheduledTaskActions", "run_now failed: ${it.message}") }
    }
}

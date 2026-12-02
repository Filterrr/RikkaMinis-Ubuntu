package com.openminis.app.scheduled

import com.openminis.app.data.ScheduledTask
import org.json.JSONObject

/**
 * [feat/scheduled-agent] Pure formatting shared by the service, the runner
 * and the tests.
 *
 * Lives apart from [ScheduledAgentRunner] on purpose: the runner pulls in
 * Android services, the browser pool and the whole tool runtime, so anything
 * defined there cannot be unit-tested on the JVM. These two functions are the
 * only pieces with interesting string behaviour — the rest is wiring.
 */
internal object ScheduledTaskFormat {

    /**
     * The exact parts shape the chat pipeline writes:
     * `[{"type":"text","value":…}]`.
     *
     * Built with [JSONObject.quote] instead of hand-rolled escaping — a
     * report full of quotes, newlines and backslashes is the normal case,
     * and a broken parts JSON makes the message unreadable in the UI.
     */
    fun partsText(text: String): String =
        """[{"type":"text","value":${JSONObject.quote(text)}}]"""

    /**
     * One-line, bounded summary for a notification and the task record.
     *
     * Collapses all whitespace: a report's first "line" is often an empty
     * string or a markdown header, and a notification body with raw newlines
     * renders as a truncated mess on some OEMs.
     */
    fun clip(text: String, max: Int = ScheduledTask.MAX_SUMMARY_CHARS): String {
        val oneLine = text.replace(Regex("\\s+"), " ").trim()
        if (max <= 1) return oneLine.take(max.coerceAtLeast(0))
        return if (oneLine.length <= max) oneLine else oneLine.take(max - 1) + "…"
    }

    // ── [feat/scheduled-agent-ux] Time helpers for the management UI ──────

    private val HH_MM = Regex("""^(\d{1,2}):(\d{2})$""")
    private val DATE_TIME = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})[ T](\d{1,2}):(\d{2})$""")

    /**
     * Parse the same formats `schedule_task` accepts:
     *  - `HH:mm` → today, or tomorrow when the time already passed;
     *  - `YYYY-MM-DD HH:mm` → exactly that instant.
     * Returns null when the input is not one of those shapes or the date is
     * impossible (Feb 30, hour 25). Never lenient — a typo must not silently
     * become "midnight".
     */
    fun parseTrigger(raw: String, now: Long = System.currentTimeMillis()): Long? {
        val text = raw.trim()
        HH_MM.matchEntire(text)?.let { m ->
            val hour = m.groupValues[1].toIntOrNull() ?: return null
            val minute = m.groupValues[2].toIntOrNull() ?: return null
            if (hour !in 0..23 || minute !in 0..59) return null
            val cal = calendar(now)
            cal.set(java.util.Calendar.HOUR_OF_DAY, hour)
            cal.set(java.util.Calendar.MINUTE, minute)
            cal.set(java.util.Calendar.SECOND, 0)
            cal.set(java.util.Calendar.MILLISECOND, 0)
            var at = cal.timeInMillis
            if (at <= now) at += DAY_MS
            return at
        }
        DATE_TIME.matchEntire(text)?.let { m ->
            val year = m.groupValues[1].toIntOrNull() ?: return null
            val month = m.groupValues[2].toIntOrNull() ?: return null
            val day = m.groupValues[3].toIntOrNull() ?: return null
            val hour = m.groupValues[4].toIntOrNull() ?: return null
            val minute = m.groupValues[5].toIntOrNull() ?: return null
            if (hour !in 0..23 || minute !in 0..59 || year !in 1970..2200) return null
            val cal = calendar(now)
            cal.isLenient = false
            return runCatching {
                cal.clear()
                cal.set(year, month - 1, day, hour, minute, 0)
                cal.timeInMillis
            }.getOrNull()
        }
        return null
    }

    /** `HH:mm` when it fires today, otherwise `MM-dd HH:mm`. */
    fun formatTrigger(triggerAt: Long, now: Long = System.currentTimeMillis()): String {
        val trigger = calendar(triggerAt)
        val today = calendar(now)
        val sameDay = trigger.get(java.util.Calendar.YEAR) == today.get(java.util.Calendar.YEAR) &&
            trigger.get(java.util.Calendar.DAY_OF_YEAR) == today.get(java.util.Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
        return java.text.SimpleDateFormat(pattern, java.util.Locale.US).format(java.util.Date(triggerAt))
    }

    /** `HH:mm` of an instant — used to prefill the editor. */
    fun timeOfDay(triggerAt: Long): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(triggerAt))

    fun hourOf(triggerAt: Long): Int = timeOfDay(triggerAt).substring(0, 2).toIntOrNull() ?: 9

    fun minuteOf(triggerAt: Long): Int = timeOfDay(triggerAt).substring(3, 5).toIntOrNull() ?: 0

    /** `yyyy-MM-dd HH:mm` — the editor's exact-date shape. */
    fun fullDateTime(triggerAt: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
            .format(java.util.Date(triggerAt))

    /** Next occurrence of a wall-clock time, today or tomorrow. */
    fun nextDailyAt(hour: Int, minute: Int, now: Long = System.currentTimeMillis()): Long {
        val cal = calendar(now)
        cal.set(java.util.Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
        cal.set(java.util.Calendar.MINUTE, minute.coerceIn(0, 59))
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        var at = cal.timeInMillis
        if (at <= now) at += DAY_MS
        return at
    }

    /** Next Sunday 20:00-style one-shot, used by the weekly template. */
    fun nextWeekdayAt(dayOfWeek: Int, hour: Int, minute: Int, now: Long = System.currentTimeMillis()): Long {
        val cal = calendar(now)
        cal.set(java.util.Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
        cal.set(java.util.Calendar.MINUTE, minute.coerceIn(0, 59))
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        var at = cal.timeInMillis
        while (at <= now || cal.get(java.util.Calendar.DAY_OF_WEEK) != dayOfWeek) {
            at += DAY_MS
            cal.timeInMillis = at
        }
        return at
    }

    private fun calendar(ms: Long): java.util.Calendar =
        java.util.Calendar.getInstance().apply { timeInMillis = ms }

    private const val DAY_MS = 24L * 60L * 60L * 1000L
}

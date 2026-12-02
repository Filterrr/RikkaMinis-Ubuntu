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
}

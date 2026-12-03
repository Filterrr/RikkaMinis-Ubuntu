package com.openminis.app.scheduled

import com.openminis.app.data.ScheduledTask
import com.openminis.app.data.ScheduledTaskStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/scheduled-silent-patrol] The OK:/ALERT: contract.
 *
 * The dangerous direction is a false "all clear": a silent task that swallows
 * a real alert is the failure mode this whole feature is judged on, so most
 * of these cases assert that something NON-committal is treated as an alert.
 */
class ScheduledSubagentPatrolTest {

    @Test
    fun `an explicit OK is not an alert`() {
        assertFalse(ScheduledRunPolicy.isAlert("OK: server healthy, 3 checks passed", true))
    }

    @Test
    fun `the marker is case-insensitive and may follow a blank line`() {
        assertFalse(ScheduledRunPolicy.isAlert("\n\n  ok: nothing to report", true))
    }

    @Test
    fun `an explicit ALERT is an alert`() {
        assertTrue(ScheduledRunPolicy.isAlert("ALERT: disk at 96%", true))
    }

    @Test
    fun `a report that ignores the contract is an alert, never a pass`() {
        assertTrue(ScheduledRunPolicy.isAlert("The server looks fine to me.", true))
        assertTrue(ScheduledRunPolicy.isAlert("", true))
        assertTrue(ScheduledRunPolicy.isAlert(null, true))
    }

    @Test
    fun `a failed run is always an alert`() {
        assertTrue(ScheduledRunPolicy.isAlert("OK: pretend everything is fine", false))
    }

    @Test
    fun `a mid-report OK does not count`() {
        assertTrue(ScheduledRunPolicy.isAlert("Something broke.\nOK: maybe", true))
    }

    @Test
    fun `the contract wraps the task and never replaces it`() {
        val prompt = ScheduledRunPolicy.withSilentContract("check disk usage")
        assertTrue(prompt.contains("check disk usage"))
        assertTrue(prompt.contains(ScheduledRunPolicy.OK_PREFIX))
        assertTrue(prompt.contains(ScheduledRunPolicy.ALERT_PREFIX))
        assertTrue(prompt.indexOf("OUTPUT CONTRACT") < prompt.indexOf("check disk usage"))
    }

    // ── Persistence ──────────────────────────────────────────────────────

    @Test
    fun `role and silent flag survive a store round trip`() {
        val task = ScheduledTask(
            id = "task-1",
            label = "nightly audit",
            prompt = "audit the box",
            triggerAtMillis = 1_900_000_000_000L,
            daily = true,
            mode = ScheduledTask.MODE_AGENT,
            agentRole = "security-reviewer",
            silentWhenOk = true,
        )
        val parsed = ScheduledTaskStore.parse(ScheduledTaskStore.toJsonArray(listOf(task)).toString())
        assertEquals(1, parsed.size)
        assertEquals("security-reviewer", parsed[0].agentRole)
        assertTrue(parsed[0].silentWhenOk)
    }

    @Test
    fun `old rows without the new keys keep the noisy default`() {
        val legacy = """
            [{"id":"task-old","label":"old","prompt":"do it","triggerAtMillis":1900000000000,
              "daily":false,"mode":"agent","enabled":true,"maxMinutes":5}]
        """.trimIndent()
        val parsed = ScheduledTaskStore.parse(legacy)
        assertEquals(1, parsed.size)
        assertNull(parsed[0].agentRole)
        assertFalse(parsed[0].silentWhenOk)
    }
}
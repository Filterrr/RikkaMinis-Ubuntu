package com.openminis.app.scheduled

import com.openminis.app.ProductionSources
import com.openminis.app.data.ScheduledTask
import com.openminis.app.data.ScheduledTaskStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/scheduled-agent] Tests for the "agent executes the task" mode.
 *
 * Two layers:
 *  - the pure data/format behaviour (round-trip, clamping, unknown modes);
 *  - source guards for the wiring that JVM tests cannot execute (receiver →
 *    foreground service → runner), because the UI/service layer does not
 *    compile in the pure-JVM pass.
 */
class ScheduledAgentTaskTest {

    // ── Data ─────────────────────────────────────────────────────────────

    @Test
    fun `agent mode and run record survive a round trip`() {
        val task = ScheduledTask(
            id = "t1",
            label = "Morning digest",
            prompt = "Summarize /var/minis/shared/inbox",
            sessionId = null,
            triggerAtMillis = 1_800_000_000_000L,
            daily = true,
            mode = ScheduledTask.MODE_AGENT,
            maxMinutes = 25,
            lastRunAtMillis = 1_799_000_000_000L,
            lastStatus = ScheduledTask.STATUS_OK,
            lastSummary = "3 new files, 1 action item",
        )
        val parsed = ScheduledTaskStore.parse(ScheduledTaskStore.toJsonArray(listOf(task)).toString())
        assertEquals(1, parsed.size)
        assertEquals(task, parsed.first())
    }

    @Test
    fun `unknown or corrupted mode falls back to notify`() {
        // Safety rule: never auto-run an agent because a file was edited or a
        // future build wrote a mode this one does not know.
        assertEquals(ScheduledTask.MODE_NOTIFY, ScheduledTask.normalizeMode(null))
        assertEquals(ScheduledTask.MODE_NOTIFY, ScheduledTask.normalizeMode(""))
        assertEquals(ScheduledTask.MODE_NOTIFY, ScheduledTask.normalizeMode("agentx"))
        assertEquals(ScheduledTask.MODE_NOTIFY, ScheduledTask.normalizeMode("AGENT_EXEC"))
        assertEquals(ScheduledTask.MODE_AGENT, ScheduledTask.normalizeMode(" Agent "))
        assertEquals(ScheduledTask.MODE_AGENT, ScheduledTask.normalizeMode("AGENT"))
    }

    @Test
    fun `legacy rows without the new keys keep working`() {
        val legacy = """
            [{"id":"old","label":"L","prompt":"P","triggerAtMillis":1800000000000,
              "daily":false,"mode":"notify","enabled":true}]
        """.trimIndent()
        val parsed = ScheduledTaskStore.parse(legacy)
        assertEquals(1, parsed.size)
        assertEquals(ScheduledTask.MODE_NOTIFY, parsed.first().mode)
        assertEquals(0L, parsed.first().lastRunAtMillis)
        assertEquals("", parsed.first().lastStatus)
        assertEquals(ScheduledTask.DEFAULT_AGENT_MINUTES, parsed.first().maxMinutes)
    }

    @Test
    fun `run budget is clamped to the documented bounds`() {
        assertEquals(ScheduledTask.MIN_AGENT_MINUTES, ScheduledTask.clampAgentMinutes(-5))
        assertEquals(ScheduledTask.MIN_AGENT_MINUTES, ScheduledTask.clampAgentMinutes(0))
        assertEquals(ScheduledTask.MAX_AGENT_MINUTES, ScheduledTask.clampAgentMinutes(999))
        assertEquals(15, ScheduledTask.clampAgentMinutes(15))
    }

    @Test
    fun `an out-of-range maxMinutes is repaired on parse`() {
        val raw = """
            [{"id":"x","label":"L","prompt":"P","triggerAtMillis":1,
              "mode":"agent","maxMinutes":9999}]
        """.trimIndent()
        assertEquals(
            ScheduledTask.MAX_AGENT_MINUTES,
            ScheduledTaskStore.parse(raw).first().maxMinutes,
        )
    }

    // ── Formatting ───────────────────────────────────────────────────────

    @Test
    fun `parts json escapes quotes and newlines`() {
        val text = "He said \"hi\"\nand\\left"
        val json = ScheduledTaskFormat.partsText(text)
        val arr = org.json.JSONArray(json)
        assertEquals(1, arr.length())
        val obj = arr.getJSONObject(0)
        assertEquals("text", obj.getString("type"))
        assertEquals(text, obj.getString("value"))
    }

    @Test
    fun `summary is one line and bounded`() {
        val messy = "line one\n\n   line two\t\tand   more"
        assertEquals("line one line two and more", ScheduledTaskFormat.clip(messy))
        val long = "a".repeat(1000)
        val clipped = ScheduledTaskFormat.clip(long, max = 50)
        assertEquals(50, clipped.length)
        assertTrue(clipped.endsWith("…"))
        assertEquals("", ScheduledTaskFormat.clip("   \n  "))
    }

    // ── Wiring guards ────────────────────────────────────────────────────

    private val receiver = ProductionSources.read("data/ScheduleAlarmReceiver.kt")
    private val service = ProductionSources.read("scheduled/ScheduledAgentService.kt")
    private val runner = ProductionSources.read("scheduled/ScheduledAgentRunner.kt")
    private val tools = ProductionSources.read("tools/AgentTools.kt")
    private val chatVm = ProductionSources.read("ui/chat/ChatViewModel.kt")
    private val manifest = ProductionSources.read("../../../../AndroidManifest.xml")

    @Test
    fun `the alarm receiver routes agent tasks to the service and stops`() {
        val agentBranch = receiver.substringAfter("if (task.mode == ScheduledTask.MODE_AGENT)")
            .substringBefore("notifyUser(context, task)")
        assertTrue(agentBranch.contains("ScheduledAgentService.start(context, task.id)"))
        assertTrue(
            "the agent branch must return before the notify path",
            agentBranch.contains("return"),
        )
        // Daily tasks still advance BEFORE the service starts, so a crash in
        // the run cannot lose tomorrow's slot.
        assertTrue(agentBranch.contains("ScheduledTaskStore.upsert(context, updated)"))
        assertTrue(agentBranch.contains("ScheduledTaskScheduler.schedule(context, updated)"))
    }

    @Test
    fun `the service is a declared dataSync foreground service`() {
        assertTrue(
            manifest.contains("android:name=\".scheduled.ScheduledAgentService\""),
        )
        assertTrue(manifest.contains("android:foregroundServiceType=\"dataSync\""))
        assertTrue(service.contains("FOREGROUND_SERVICE_TYPE_DATA_SYNC"))
        assertTrue(service.contains("startForeground("))
        assertTrue(
            "a partial wake lock keeps the run alive while the screen is off",
            service.contains("PARTIAL_WAKE_LOCK"),
        )
        assertTrue(
            "stopForeground must remove the ongoing row",
            service.contains("STOP_FOREGROUND_REMOVE"),
        )
    }

    @Test
    fun `the headless run bounds itself and forbids recursion`() {
        assertTrue(runner.contains("withTimeoutOrNull(HARD_TIMEOUT_MS)"))
        assertTrue(
            "a scheduled run must not spawn sub-agents",
            runner.contains("SubagentSkill.NAME") && runner.contains("filterNot"),
        )
        assertTrue(
            "the run is recorded in the dedicated chat",
            runner.contains("SESSION_TITLE"),
        )
        assertTrue(
            "the prompt is persisted before the run",
            runner.contains("appendMessage(\n                session.id,"),
        )
        // ask_user must stay at the runner's default (explicit error): a
        // scheduled run has nobody to answer it.
        assertFalse(runner.contains("override suspend fun executeAskUser"))
    }

    @Test
    fun `the tool schema exposes both modes and run_now`() {
        assertTrue(tools.contains("\"mode\" to AgentToolParam("))
        assertTrue(tools.contains("\"max_minutes\" to AgentToolParam("))
        assertTrue(tools.contains("run_now"))
        assertTrue(
            "notify must be described as reminder-only",
            tools.contains("NOTHING runs"),
        )
    }

    @Test
    fun `the view model stores mode and can run a task immediately`() {
        assertTrue(chatVm.contains("ScheduledTask.normalizeMode("))
        assertTrue(chatVm.contains("maxMinutes = maxMinutes"))
        assertTrue(chatVm.contains("\"run_now\" ->"))
        assertTrue(chatVm.contains("ScheduledAgentService.start(context, task.id, manual = true)"))
        // run_now must NOT require the task to already be mode=agent, and it
        // must not consume a one-shot reminder.
        val runNowBranch = chatVm.substringAfter("\"run_now\" ->").substringBefore("else ->")
        assertFalse(runNowBranch.contains("MODE_AGENT"))
        assertTrue(runNowBranch.contains("manual = true"))
    }
}

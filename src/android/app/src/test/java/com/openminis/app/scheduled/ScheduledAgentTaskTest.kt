package com.openminis.app.scheduled

import com.openminis.app.ProductionSources
import com.openminis.app.data.ScheduledTask
import com.openminis.app.data.ScheduledTaskStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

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
    fun `the service is a declared mediaPlayback foreground service`() {
        // [FIX-fgs-datasync-budget] NOT dataSync: the Android 15 dataSync budget
        // is cumulative per 24h across every dataSync service of the app, so a
        // long chat day would starve scheduled runs — startForeground() then
        // throws ForegroundServiceStartNotAllowedException and kills the
        // process. mediaPlayback carries no such cap.
        assertTrue(
            manifest.contains("android:name=\".scheduled.ScheduledAgentService\""),
        )
        val decl = manifest
            .substringAfter("android:name=\".scheduled.ScheduledAgentService\"")
            .substringBefore("/>")
        assertTrue(
            "scheduled runs must not share the app's dataSync budget",
            decl.contains("android:foregroundServiceType=\"mediaPlayback\""),
        )
        assertTrue(service.contains("FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK"))
        assertTrue(service.contains("startForeground("))
        assertTrue(
            "a refused promotion must degrade, never crash the process",
            service.contains("catch") && service.contains("running unpromoted"),
        )
        assertTrue(
            "a partial wake lock keeps the run alive while the screen is off",
            service.contains("PARTIAL_WAKE_LOCK"),
        )
        assertTrue(
            "stopForeground must remove the ongoing row",
            service.contains("STOP_FOREGROUND_REMOVE"),
        )
        assertTrue(
            "missing the grace period after onTimeout kills the process",
            service.contains("override fun onTimeout(startId: Int, fgsType: Int)"),
        )
    }

    @Test
    fun `the headless run bounds itself and forbids recursion`() {
        assertTrue(runner.contains("withTimeoutOrNull(timeoutMs)"))
        assertTrue("the hard cap survives budget math", runner.contains("coerceAtMost(HARD_TIMEOUT_MS)"))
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

    // ── [feat/scheduled-agent-ux] output routing / retry / UI wiring ──────

    @Test
    fun `output routing survives a round trip`() {
        val task = ScheduledTask(
            id = "t2",
            label = "Review",
            prompt = "Do it",
            triggerAtMillis = 1_800_000_000_000L,
            mode = ScheduledTask.MODE_AGENT,
            outputMode = ScheduledTask.OUTPUT_SESSION,
            outputSessionId = "chat-42",
            lastSessionId = "chat-42",
        )
        val parsed = ScheduledTaskStore.parse(ScheduledTaskStore.toJsonArray(listOf(task)).toString())
        assertEquals(task, parsed.single())
        assertEquals(ScheduledTask.OUTPUT_SESSION, parsed.single().outputMode)
        assertEquals("chat-42", parsed.single().outputSessionId)
        assertEquals("chat-42", parsed.single().lastSessionId)
    }

    @Test
    fun `legacy rows default to the dedicated chat`() {
        val parsed = ScheduledTaskStore.parse(
            """[{"id":"old","prompt":"P","triggerAtMillis":1,"mode":"notify"}]""",
        ).single()
        assertEquals(ScheduledTask.OUTPUT_DEDICATED, parsed.outputMode)
        assertNull(parsed.outputSessionId)
        assertNull(parsed.lastSessionId)
        assertEquals(ScheduledTask.OUTPUT_DEDICATED, ScheduledTask.normalizeOutputMode(null))
        assertEquals(ScheduledTask.OUTPUT_NEW, ScheduledTask.normalizeOutputMode(" NEW "))
        assertEquals(ScheduledTask.OUTPUT_SESSION, ScheduledTask.normalizeOutputMode("session"))
        assertEquals(ScheduledTask.OUTPUT_DEDICATED, ScheduledTask.normalizeOutputMode("bogus"))
    }

    @Test
    fun `time parser accepts both shapes and rejects junk`() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 2, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val sameDay = ScheduledTaskFormat.parseTrigger("11:30", now)!!
        val at = Calendar.getInstance().apply { timeInMillis = sameDay }
        assertEquals(11, at.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, at.get(Calendar.MINUTE))
        assertEquals(Calendar.DECEMBER, at.get(Calendar.MONTH))
        assertEquals(2, at.get(Calendar.DAY_OF_MONTH))

        val nextDay = ScheduledTaskFormat.parseTrigger("09:00", now)!!
        val nd = Calendar.getInstance().apply { timeInMillis = nextDay }
        assertEquals(3, nd.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, nd.get(Calendar.HOUR_OF_DAY))

        val exact = ScheduledTaskFormat.parseTrigger("2026-12-05 08:15", now)!!
        val ex = Calendar.getInstance().apply { timeInMillis = exact }
        assertEquals(5, ex.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, ex.get(Calendar.HOUR_OF_DAY))
        assertEquals(15, ex.get(Calendar.MINUTE))

        assertNull(ScheduledTaskFormat.parseTrigger("25:00", now))
        assertNull(ScheduledTaskFormat.parseTrigger("9:5", now))
        assertNull(ScheduledTaskFormat.parseTrigger("2026-02-30 10:00", now))
        assertNull(ScheduledTaskFormat.parseTrigger("noon", now))
    }

    @Test
    fun `daily and weekday helpers stay in the future`() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 2, 23, 50, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val daily = ScheduledTaskFormat.nextDailyAt(9, 0, now)
        assertTrue(daily > now)
        val d = Calendar.getInstance().apply { timeInMillis = daily }
        assertEquals(9, d.get(Calendar.HOUR_OF_DAY))

        val sunday = ScheduledTaskFormat.nextWeekdayAt(Calendar.SUNDAY, 20, 0, now)
        assertTrue(sunday > now)
        val s = Calendar.getInstance().apply { timeInMillis = sunday }
        assertEquals(Calendar.SUNDAY, s.get(Calendar.DAY_OF_WEEK))
        assertEquals(20, s.get(Calendar.HOUR_OF_DAY))
    }

    @Test
    fun `retry policy tells transient and provider failures apart`() {
        assertTrue(ScheduledRunPolicy.isTransient("HTTP 503 service unavailable"))
        assertTrue(ScheduledRunPolicy.isTransient("Connection reset by peer"))
        assertTrue(ScheduledRunPolicy.isTransient("read timed out"))
        assertFalse(ScheduledRunPolicy.isTransient("file not found: /tmp/x"))
        assertFalse(ScheduledRunPolicy.isTransient(null))

        assertTrue(ScheduledRunPolicy.isProviderFailure("401 Unauthorized"))
        assertTrue(ScheduledRunPolicy.isProviderFailure("invalid api key"))
        assertTrue(ScheduledRunPolicy.isProviderFailure("HTTP 429 too many requests"))
        assertFalse(ScheduledRunPolicy.isProviderFailure("command exited 1"))
        assertFalse(ScheduledRunPolicy.isProviderFailure("permission denied"))

        assertEquals(20_000L, ScheduledRunPolicy.retryDelayMs(1))
        assertEquals(60_000L, ScheduledRunPolicy.retryDelayMs(2))
        assertEquals(60_000L, ScheduledRunPolicy.retryDelayMs(9))
    }

    @Test
    fun `retry policy refuses a doomed last-minute attempt`() {
        assertTrue(ScheduledRunPolicy.hasBudgetForRetry(60_000L, 600_000L))
        assertFalse("past half the budget", ScheduledRunPolicy.hasBudgetForRetry(400_000L, 600_000L))
        assertFalse("under two minutes left", ScheduledRunPolicy.hasBudgetForRetry(100_000L, 180_000L))
        assertFalse("no budget", ScheduledRunPolicy.hasBudgetForRetry(0L, 0L))
    }

    @Test
    fun `running state and progress are wired into the service`() {
        assertTrue(service.contains("ScheduledTask.STATUS_RUNNING"))
        assertTrue(service.contains("updateProgress(progress)"))
        assertTrue(service.contains("lastSessionId = sessionId"))
        assertTrue(service.contains("scheduled_agent_progress"))
    }

    @Test
    fun `the runner retries, switches provider and reports progress`() {
        assertTrue(runner.contains("resolveCandidates("))
        assertTrue(runner.contains("ScheduledRunPolicy.isProviderFailure("))
        assertTrue(runner.contains("ScheduledRunPolicy.hasBudgetForRetry("))
        assertTrue(runner.contains("RunProgress("))
        assertTrue(runner.contains("OUTPUT_SESSION"))
        assertTrue(runner.contains("OUTPUT_NEW"))
        assertTrue(runner.contains("onProgress?.invoke("))
    }

    @Test
    fun `the management screen and chat entry are reachable`() {
        val nav = ProductionSources.read("ui/navigation/AppNavigation.kt")
        val settings = ProductionSources.read("ui/settings/SettingsScreen.kt")
        val chatScreen = ProductionSources.read("ui/chat/ChatScreen.kt")
        val editor = ProductionSources.read("ui/settings/ScheduledTaskEditorDialog.kt")
        val screen = ProductionSources.read("ui/settings/ScheduledTasksScreen.kt")

        assertTrue(nav.contains("Routes.SCHEDULED_TASKS"))
        assertTrue(nav.contains("ScheduledTasksScreen("))
        assertTrue(settings.contains("onScheduledTasksClick"))
        assertTrue(chatScreen.contains("onSchedule ="))
        assertTrue(chatScreen.contains("ScheduledTaskEditorDialog("))
        assertTrue(editor.contains("ScheduledTaskActions.save("))
        assertTrue(screen.contains("ScheduledTaskActions.runNow("))
        assertTrue(screen.contains("ScheduledTaskActions.setEnabled("))
        assertTrue(screen.contains("ScheduledTaskActions.remove("))
    }
}

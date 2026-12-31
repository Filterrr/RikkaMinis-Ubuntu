package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import com.openminis.app.conversation.ProjectTrial.Outcome
import com.openminis.app.conversation.ProjectTrial.Stage
import org.junit.Assert.*
import org.junit.Test

/** Scripted clocks only; neither Android UI execution nor live provider traffic. */
class TrialDecisionTest {
    private val a = TurnScope("sid", "pid", 8)
    private val b = a.copy(projectId = "elsewhere", bindingRevision = 9)
    private var time = 30L
    private val meter = ProjectTrial { time }
    private val mode = RankingPolicy.FEEDBACK
    private val version = "anonymous-snapshot-1"
    private fun arm(decisions: Boolean = true, target: String = "AB34", expected: Boolean = true): ProjectTrial.Ticket {
        assertTrue(meter.arm(a, 9, mode, expected, target, decisions, version))
        return checkNotNull(meter.armed())
    }
    private fun start(): ProjectTrial.Ticket {
        val t = arm()
        assertSame(t, meter.submit(a, time, 10))
        meter.bind(t, a, a, false, "row")
        return t
    }
    private fun row(t: ProjectTrial.Ticket, outcome: Outcome = Outcome.QUESTION) = meter.csv(t, a, outcome, version)
    @Test fun noGhostAnswerOrFalseMissAfterLocalQuestion() {
        val t = arm()
        meter.localQuestion(t, a, time, true)
        val before = meter.state.value!!
        assertTrue(before.local && before.asked && !before.hit && before.firstMs == null)
        assertEquals(Stage.READY, before.stage)
        assertNull(meter.armed())
        assertNull(meter.submit(a, time, 10))
        meter.bind(t, a, a, false, "row")
        meter.request(t, a, "row", 10, mode, "x\ny\nAB34", version)
        meter.acceptedBody(t, time)
        meter.finish(t, a, 10, true)
        assertSame(before, meter.state.value)
        assertEquals("9,feedback,1,1,0,0,1,,,local", row(t))
        for (o in Outcome.entries - Outcome.QUESTION) assertNull(row(t, o))
        assertNull(meter.csv(t, b, Outcome.QUESTION, version))
        assertNull(meter.csv(t, a, Outcome.QUESTION, "changed"))
        assertNull(meter.csv(t, a, Outcome.QUESTION))
        time += 1_800_001
        assertNull(row(t))
        assertNull(meter.state.value)
    }
    @Test fun falseClarificationIsNotRelabelledNecessary() {
        val t = arm(target = "", expected = false)
        meter.localQuestion(t, a, time, true)
        assertEquals("9,feedback,0,1,0,0,0,,,local", row(t))
        meter.clear(t)
        assertNull(row(t))
    }
    @Test fun nineColumnStudyCannotEatNextSend() {
        val old = arm(decisions = false)
        meter.localQuestion(old, a, time, true)
        assertNull(meter.state.value)
        assertNull(meter.submit(a, time, 10))
        val fresh = arm(decisions = false)
        assertSame(fresh, meter.submit(a, time, 10))
        meter.bind(fresh, a, a, false, "row")
        meter.request(fresh, a, "row", 10, mode, null, version)
        meter.finish(fresh, a, 10, false)
        assertEquals("9,feedback,1,0,0,0,1,0,", row(fresh, Outcome.UNANSWERED))
    }
    @Test fun wrongBindingTimeAndIneligibleAreNotQuestions() {
        for (i in 0..5) {
            val t = arm()
            val at = time
            if (i == 5) time += 1_800_001
            meter.localQuestion(t, when(i) { 0 -> b; 1 -> a.copy(bindingRevision = 10); else -> a },
                when(i) { 2 -> at - 1; 3 -> at + 1; else -> at }, i != 4)
            assertNull(meter.state.value)
            assertNull(row(t))
        }
    }
    @Test fun lateLocalCallbackCannotConsumeNewTicketOrRewriteRequest() {
        val old = arm(); meter.clear(old)
        val t = arm(); meter.localQuestion(old, a, time, true)
        assertSame(t, meter.armed())
        assertSame(t, meter.submit(a, time, 10))
        meter.localQuestion(t, a, time, true)
        assertEquals(Stage.RUNNING, meter.state.value!!.stage)
        meter.finish(t, a, 10, true)
        assertNull(meter.state.value)
    }
    @Test fun cancelledLookupOnlyDisarmsItsOwnUntouchedTicket() {
        val t = arm()
        meter.abandonIfArmed(t)
        assertNull(meter.state.value)
        val next = arm()
        meter.abandonIfArmed(t)
        assertSame(next, meter.armed())
        meter.localQuestion(next, a, time, true)
        meter.abandonIfArmed(next)
        assertNotNull(row(next))
        meter.clear(next)
        val running = start()
        meter.abandonIfArmed(running)
        assertEquals(Stage.RUNNING, meter.state.value!!.stage)
    }
    @Test fun staleFeedbackRevisionEvenOnSamePolicyCannotExport() {
        for (revision in listOf("v2", null)) {
            val t = start()
            meter.request(t, a, "row", 10, mode, "guide\nheading\nAB34", version)
            meter.request(t, a, "row", 10, mode, null, revision)
            assertNull(meter.state.value)
            assertNull(row(t))
        }
    }
    @Test fun requestRowsDistinguishNotObservedFromMissAndKeepZeroTime() {
        for (trigger in listOf(false,true)) {
            val t = start()
            meter.request(t, a, "row", 10, mode, "guide\nheading\n[AB34.md]\nAB34_suffix", version)
            meter.acceptedBody(t, time)
            if (trigger) meter.question(t)
            meter.finish(t, a, 10, true)
            assertEquals("9,feedback,1,1,0,0,1,0,,request", row(t))
            if (trigger) assertNull(row(t, Outcome.ANSWER))
            else assertEquals("9,feedback,1,0,1,0,1,0,0,request", row(t, Outcome.ANSWER))
            meter.clear(t)
        }
    }
    @Test fun unavailableOrMalformedBindingNeverCountsMetadataAsEvidence() {
        for (source in listOf("Bound memory unavailable: missing\nmeta\nAB34", "Bound memory BAD\na\nAB34")) {
            val t = start()
            meter.request(t, a, "row", 10, mode, source, version)
            meter.finish(t, a, 10, false)
            assertEquals("9,feedback,1,0,0,0,1,0,,request", row(t, Outcome.UNANSWERED))
            meter.clear(t)
        }
    }
    @Test fun discardedAttemptDoesNotSetFirstLatencyAndFailedRunCannotBeAnswered() {
        val t = start()
        meter.request(t, a, "row", 10, mode, "guide\nheading\nAB34", version)
        time += 20
        meter.request(t, a, "row", 10, mode, null, version)
        time += 19
        meter.acceptedBody(t, time)
        meter.finish(t, a, 10, true)
        // Any prepared request in the turn counts for exposure, only retained body for time.
        assertEquals("9,feedback,1,0,1,1,1,1,39,request", row(t, Outcome.CORRECTION))
        meter.clear(t)
        val failed = start()
        meter.request(failed, a, "row", 10, mode, null, version)
        meter.acceptedBody(failed, time)
        meter.finish(failed, a, 10, false)
        assertNull(row(failed, Outcome.ANSWER))
        assertEquals("9,feedback,1,0,0,0,1,0,,request", row(failed, Outcome.UNANSWERED))
    }
    @Test fun exportAndRecheckAreOnlyOnTheLocalUserPath() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val hook = vm.substringAfter("internal fun localTrial(").substringBefore("internal fun newProjectActions")
        for (s in listOf("idleForPlan()", "!hasActiveWriters()", "raw == input.text", "input.memoryOn", "projectTrial.localQuestion"))
            assertTrue(s, s in hook)
        for (s in listOf("ProjectLessons.", "streamChat", "appendUserTurn", "setInputText", "sendMessage", "clipboard"))
            assertFalse(s, s in hook)
        assertTrue("book.version == dialog.book.version" in vm)
        assertTrue("book?.ranking, recall, book?.version" in vm)
        val panel = ProductionSources.read("ui/chat/TrialPanel.kt")
        assertTrue("var decisions by remember(dialog) { mutableStateOf(false) }" in panel)
        assertTrue("if (v.local) Text(stringResource(R.string.trial_local))" in panel)
        assertTrue("trial.csv(v.ticket, input.scope, outcome, dialog.book.version)" in panel)
        assertTrue("vm.trialAllowed(dialog)" in panel && "trial.clear(v.ticket)" in panel)
        val picker = ProductionSources.read("ui/chat/ProjectActionDialogs.kt").substringAfter("fun resolve(input:").substringBefore("choices?.let")
        assertTrue(picker.indexOf("vm.projectTrial.armed()") in 0 until picker.indexOf("vm.resolvePlan(input)"))
        assertTrue("vm.projectTrial.clear(it)" in picker.substringBefore("notice(R.string.plan_reference_missing)"))
    }
}

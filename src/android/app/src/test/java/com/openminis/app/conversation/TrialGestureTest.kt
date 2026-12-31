package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import org.junit.Assert.*
import org.junit.Test

/** Source guards for the Compose and VM glue, not an Android UI run. */
class TrialGestureTest {
    private val scope = TurnScope("session", "project", 5)
    private val before = ProjectInput(scope, 7, "  分析模块  ", false, true, true, true)
    private val after = before.copy(text = "", revision = 8)
    private val meter = ProjectTrial { 100 }
    private fun arm(decisions: Boolean): ProjectTrial.Ticket {
        assertTrue(meter.arm(scope, 1, RankingPolicy.BASELINE, false, "", decisions))
        return checkNotNull(meter.armed())
    }
    @Test fun twoGesturesInSameMillisecondNeverShareATicket() {
        for (d in listOf(true, false)) {
            val old = arm(d)
            meter.clear(old)
            val fresh = arm(d)
            for (stale in listOf(null, old)) {
                assertNull(meter.submitManual(stale, 100, 2, before, after, before.text, false, false, true))
                assertSame(fresh, meter.armed())
            }
            assertSame(fresh, meter.submitManual(fresh, 100, 2, before, after, before.text, false, false, true))
            meter.bind(fresh, scope, scope, false, "row")
            meter.request(fresh, scope, "row", 2, RankingPolicy.BASELINE, null)
            meter.acceptedBody(fresh, 100)
            meter.finish(fresh, scope, 2, true)
            val suffix = if (d) ",request" else ""
            assertEquals("1,baseline,0,0,1,0,0,0,0$suffix", meter.csv(fresh, scope, ProjectTrial.Outcome.ANSWER))
            meter.clear(fresh)
        }
    }
    @Test fun invalidGestureDisarmsInsteadOfScoringTheNextSend() {
        for (d in listOf(true, false)) for (n in 0..14) {
            val t = arm(d)
            val input = when (n) {
                0 -> null
                1 -> before.copy(memoryOn = false)
                2 -> before.copy(hasAttachments = true)
                3 -> before.copy(text = "／run")
                4 -> before.copy(text = " /test")
                5 -> before.copy(text = " ")
                else -> before
            }
            val current = when (n) {
                6 -> after.copy(scope = scope.copy(bindingRevision = 6))
                7 -> after.copy(memoryOn = false)
                8 -> after.copy(revision = 10)
                9 -> after.copy(text = "different")
                10 -> after.copy(hasAttachments = true)
                else -> after
            }
            assertNull(meter.submitManual(t, 100, 2, input, current,
                if (n == 11) before.text.trim() else input?.text.orEmpty(), n == 12, n == 13, n != 14))
            assertNull("case $n", meter.state.value)
            assertNull(meter.submit(scope, 100, 2))
        }
    }
    @Test fun injectedTextMustBeCheckedBeforeReset() {
        val send = ProductionSources.read("ui/chat/ChatViewModel.kt").substringAfter("internal fun sendMessage(text: String, lessonTrace:")
            .substringBefore("// T145: claim")
        val reset = send.indexOf("if (_hasInjectedShareContent.value) _hasInjectedShareContent.value = false")
        assertTrue("share eligibility must precede reset", send.indexOf("val injected = _hasInjectedShareContent.value") in 0 until reset)
        assertTrue("submitManual(measurement," in send && "injected, lessonTrace != null" in send)
    }
    @Test fun noFreshTicketLookupAfterSuspensionOrConfirmation() {
        val ui = ProductionSources.read("ui/chat/ChatScreen.kt").substringAfter("val sendNow:").substringBefore("val submit =")
        val dialog = ProductionSources.read("ui/chat/ProjectActionDialogs.kt")
        assertFalse("late ticket lookup", "projectTrial.armed()" in ui)
        assertTrue("sendNow(input.text, null, submittedAt, result, measurement)" in dialog)
        assertTrue("sendNow(once ?: input.text, result.lessonTrace, submittedAt, null, measurement)" in dialog)
        assertTrue("measurement: ProjectTrial.Ticket? = null" in dialog)
        assertTrue("vm.projectTrial.abandonIfArmed(measurement)" in dialog.substringBefore("val pending = dialog"))
        assertTrue("viewModel.sendMessage(rawText, trace, submittedAt, plan, submission, measurement)" in ui)
    }
}

package com.openminis.app.tools

import com.openminis.app.ProductionSources
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SubagentWaitAnyTerminalRuntimeTest {
    private fun job(id: String) = SubagentOrchestration.SubagentJob(id, "skill", "skill", true)
    private fun outcome(id: String, success: Boolean) = SubagentOrchestration.JobOutcome(
        runId = id, success = success, report = "report-$id", skillName = "skill",
        error = if (success) null else "error-$id", journalPath = "/journals/$id.md",
        artifacts = listOf("/artifacts/$id.txt"),
        outcome = if (success) SubagentRunAssessment.Outcome.COMPLETED else SubagentRunAssessment.Outcome.PARTIAL,
    )
    private fun render(result: SubagentOrchestration.WaitAnyResult) =
        SubagentOrchestration.renderWaitAnyResult(result, "group", 5000) {
            SubagentResultEnvelope.render(
                facts = SubagentResultEnvelope.Facts(
                    runId = it.runId, skillName = it.skillName,
                    reportSource = it.reportSource, executedToolCalls = it.executedToolCalls,
                    turns = it.turns, maxTurns = it.maxTurns,
                    report = it.report, error = it.error, journalPath = it.journalPath,
                    outcome = it.outcome, artifacts = it.artifacts,
                ),
                framing = SubagentResultEnvelope.Framing.WAIT_ANY,
                bodyMaxChars = 5000,
            )
        }

    @Test fun `mixed terminal failure success and running classify truthfully`() = runBlocking {
        val failed = job("A").apply { deferred.complete(outcome("A", false)) }
        val winner = job("B").apply { deferred.complete(outcome("B", true)) }
        val running = job("C")
        val result = SubagentOrchestration.waitAnyResults(listOf(failed, winner, running), 5000, true)
        assertEquals("B", result.winner!!.runId)
        assertEquals(listOf("A", "B"), result.terminal.map { it.runId })
        assertEquals(listOf("C"), result.runningRunIds)
        val text = render(result)
        for (evidence in listOf("report-A", "error-A", "/journals/A.md", "/artifacts/A.txt", "PARTIAL", "report-B")) {
            assertTrue("missing $evidence in $text", text.contains(evidence))
        }
        assertTrue(text.contains("Still running (snapshot): C"))
        assertFalse(running.deferred.isCompleted)
    }

    @Test fun `all failures return terminal no winner and all partial evidence`() = runBlocking {
        val jobs = listOf("A", "B").map { id -> job(id).apply { deferred.complete(outcome(id, false)) } }
        val result = SubagentOrchestration.waitAnyResults(jobs, 5000, true)
        assertNull(result.winner)
        assertTrue(result.runningRunIds.isEmpty())
        val text = render(result)
        assertTrue(text.contains("all members finished"))
        assertFalse(text.contains("timed out"))
        assertFalse(text.contains("again"))
        assertTrue(text.contains("report-A"))
        assertTrue(text.contains("report-B"))
    }

    @Test fun `successOnly retains skipped partial completed while awaiters suppress push`() = runBlocking {
        val failed = job("A")
        val winner = job("B")
        val jobs = listOf(failed, winner)
        val race = async {
            SubagentOrchestration.awaiting(jobs) {
                SubagentOrchestration.waitAnyResults(jobs, 5000, true)
            }
        }
        delay(20)
        assertTrue(failed.hasAwaiters())
        failed.deferred.complete(outcome("A", false))
        delay(20)
        winner.deferred.complete(outcome("B", true))
        val result = race.await()
        assertEquals("B", result.winner!!.runId)
        assertEquals(outcome("A", false), result.terminal.first())
        assertTrue(render(result).contains("report-A"))
        assertFalse(failed.hasAwaiters())
    }

    @Test fun `timeout returns finished partials and only actually pending ids`() = runBlocking {
        val failed = job("A").apply { deferred.complete(outcome("A", false)) }
        val pending = job("B")
        val result = SubagentOrchestration.waitAnyResults(listOf(failed, pending), 30, true)
        assertNull(result.winner)
        assertEquals(listOf("B"), result.runningRunIds)
        assertTrue(render(result).contains("report-A"))
        assertTrue(render(result).contains("timed out"))
    }

    @Test fun `runner collects within awaiting guard and envelopes every terminal member`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("val race = SubagentOrchestration.awaiting(jobs) {\n                    SubagentOrchestration.waitAnyResults(jobs, timeoutMs, successOnly)"))
        assertTrue(runner.contains("renderWaitAnyResult(race, group.id, timeoutMs) { terminal ->"))
        assertTrue(runner.contains("facts = envelopeFacts(terminal, registry.runs.value.firstOrNull { it.id == terminal.runId })"))
        assertFalse(runner.contains("val losers = jobs.filter { it.runId != winner.runId }"))
    }
}

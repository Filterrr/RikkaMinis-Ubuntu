package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-pipeline-handoff] The hand-off block's contract:
 *  - bounded (it lands in one user message);
 *  - names every source (a silently dropped dependency is worse than a
 *    clipped one);
 *  - says what to do with the material (a bare dump invites re-research);
 *  - clips in the MIDDLE with an explicit marker, never silently.
 */
class SubagentHandoffTest {

    private fun source(
        id: String = "run-0123456789abcdef",
        skill: String = "deep-research",
        report: String = "Found the entry point in main.dart.",
        artifacts: List<String> = emptyList(),
        status: String = "DONE",
    ) = SubagentHandoff.Source(id, skill, report, artifacts, status)

    @Test
    fun `empty input renders nothing`() {
        assertEquals("", SubagentHandoff.build(emptyList()))
    }

    @Test
    fun `block names the run, the skill and the status`() {
        val text = SubagentHandoff.build(listOf(source()))
        assertTrue(text.contains("run run-0123"))
        assertTrue(text.contains("deep-research"))
        assertTrue(text.contains("DONE"))
        assertTrue(text.contains("Found the entry point in main.dart."))
    }

    @Test
    fun `block tells the child not to redo the work`() {
        val text = SubagentHandoff.build(listOf(source()))
        assertTrue(text.contains("do NOT repeat"))
    }

    @Test
    fun `a report-less run is stated, not skipped`() {
        val text = SubagentHandoff.build(listOf(source(report = "")))
        assertTrue(text.contains("without a written report"))
        assertTrue(text.contains("run-0123"))
    }

    @Test
    fun `artifacts are listed and long lists are truncated`() {
        val files = (1..15).map { "/var/minis/workspace/subagents/r/$it.md" }
        val text = SubagentHandoff.build(listOf(source(artifacts = files)))
        assertTrue(text.contains("Artifacts:"))
        assertTrue(text.contains("+3 more"))
    }

    @Test
    fun `total budget is respected even with several sources`() {
        val reports = (1..5).map { source(id = "run-$it", report = "x".repeat(5_000)) }
        val text = SubagentHandoff.build(reports)
        assertTrue("block was ${text.length} chars", text.length <= SubagentHandoff.MAX_TOTAL_CHARS + 400)
    }

    @Test
    fun `every source appears even when the budget forces clipping`() {
        val reports = (1..5).map { source(id = "run-$it", report = "y".repeat(5_000)) }
        val text = SubagentHandoff.build(reports)
        (1..5).forEach { assertTrue("missing run-$it", text.contains("run run-$it")) }
    }

    @Test
    fun `clip keeps both ends and marks what it removed`() {
        val text = ("HEAD" + "m".repeat(1_000) + "TAIL")
        val clipped = SubagentHandoff.clip(text, 300)
        assertTrue(clipped.startsWith("HEAD"))
        assertTrue(clipped.endsWith("TAIL"))
        assertTrue(clipped.contains("chars clipped"))
        assertTrue(clipped.length < text.length)
    }

    @Test
    fun `clip leaves short text untouched`() {
        assertEquals("short", SubagentHandoff.clip("short", 300))
    }

    @Test
    fun `parseIds accepts the separators models actually emit`() {
        assertEquals(
            listOf("a", "b", "c", "d"),
            SubagentHandoff.parseIds(" a , b;c\nd  "),
        )
    }

    @Test
    fun `parseIds dedupes and tolerates null`() {
        assertEquals(listOf("a", "b"), SubagentHandoff.parseIds("a,b,a"))
        assertTrue(SubagentHandoff.parseIds(null).isEmpty())
    }
}
package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-stack-row] Guards the two decisions the collapsed/expanded
 * stack row can get WRONG:
 *
 *  1. the collapsed counters — a zero must not render, a failure must never
 *     be silent, and queued must not be folded into running (a batch waiting
 *     for a slot is not "moving");
 *  2. the expanded "what is it doing" line — a queued run must not claim to
 *     be working, and a finished run must show the useful fact rather than
 *     just its state word.
 *
 * Everything here is pure: no Compose, no Android. The Compose file paints
 * what these functions return.
 */
class SubagentStackSummaryTest {

    private fun run(
        id: String = "r1",
        status: SubagentRunRegistry.RunStatus = SubagentRunRegistry.RunStatus.RUNNING,
        turn: Int = 0,
        maxTurns: Int = 0,
        timeoutSeconds: Int = 0,
        startedAt: Long = 1000L,
        endedAt: Long = 0L,
        queuedAt: Long = 0L,
        title: String = "Do the thing",
        skillName: String = "Coder",
        agentKind: String = "skill",
        steps: List<SubagentRunRegistry.Step> = emptyList(),
        error: String? = null,
        resultText: String = "",
        summary: String? = null,
        waitingSince: Long = 0L,
    ) = SubagentRunRegistry.Run(
        id = id,
        blockId = "b-$id",
        skillId = "s",
        skillName = skillName,
        query = "q",
        agentKind = agentKind,
        title = title,
        status = status,
        startedAtMs = startedAt,
        endedAtMs = endedAt,
        queuedAtMs = queuedAt,
        turn = turn,
        maxTurns = maxTurns,
        timeoutSeconds = timeoutSeconds,
        steps = steps,
        error = error,
        resultText = resultText,
        parsedReport = summary?.let {
            SubagentReportContract.ParsedReport(
                summary = it,
                summarySource = SubagentReportContract.SummarySource.MODEL,
                status = "done",
                findings = emptyList(),
                gaps = null,
                artifacts = emptyList(),
                prose = "",
            )
        },
        waitingUserSinceMs = waitingSince,
    )

    private fun step(title: String, status: SubagentRunRegistry.ToolStepStatus =
        SubagentRunRegistry.ToolStepStatus.SUCCESS) =
        SubagentRunRegistry.Step(
            id = "st-$title",
            turn = 1,
            toolName = "grep",
            toolTitle = title,
            status = status,
        )

    // ── counters ─────────────────────────────────────────────────────────

    @Test
    fun `an empty roster counts to nothing`() {
        val counts = SubagentStackSummary.counts(emptyList())
        assertTrue(counts.isEmpty)
        assertEquals(0, counts.total)
        assertTrue("nothing to render", SubagentStackSummary.parts(counts).isEmpty())
        assertNull("no rail without work", SubagentStackSummary.aggregateProgress(emptyList()))
    }

    @Test
    fun `queued is its own bucket - a waiting batch is not moving`() {
        val counts = SubagentStackSummary.counts(
            listOf(
                run("a", status = SubagentRunRegistry.RunStatus.RUNNING),
                run("b", status = SubagentRunRegistry.RunStatus.QUEUED),
            ),
        )
        assertEquals(1, counts.running)
        assertEquals(1, counts.queued)
        assertEquals(2, counts.active)
    }

    @Test
    fun `timed out and cancelled are failures, not completions`() {
        val counts = SubagentStackSummary.counts(
            listOf(
                run("ok", status = SubagentRunRegistry.RunStatus.SUCCESS),
                run("to", status = SubagentRunRegistry.RunStatus.TIMED_OUT),
                run("cx", status = SubagentRunRegistry.RunStatus.CANCELLED),
            ),
        )
        assertEquals(1, counts.completed)
        assertEquals(2, counts.failed)
        assertTrue(counts.anyFailed)
        assertFalse(counts.allClean)
    }

    @Test
    fun `zero counters are omitted, in fixed order`() {
        val counts = SubagentStackSummary.counts(
            listOf(
                run("r", status = SubagentRunRegistry.RunStatus.RUNNING),
                run("q", status = SubagentRunRegistry.RunStatus.QUEUED),
            ),
        )
        val parts = SubagentStackSummary.parts(counts)
        assertEquals(
            listOf(SubagentStackSummary.Bucket.RUNNING, SubagentStackSummary.Bucket.QUEUED),
            parts.map { it.bucket },
        )
        // No completed / failed part at all — not a zero.
        assertEquals(2, parts.size)
    }

    @Test
    fun `a failure always renders even when everything else is zero`() {
        val counts = SubagentStackSummary.counts(
            listOf(run("f", status = SubagentRunRegistry.RunStatus.FAILED)),
        )
        val parts = SubagentStackSummary.parts(counts)
        assertEquals(1, parts.size)
        assertEquals(SubagentStackSummary.Bucket.FAILED, parts[0].bucket)
        assertEquals(1, parts[0].count)
        assertTrue("a lone failure is not 'all clean'", !counts.allClean)
    }

    @Test
    fun `all clean only when nothing is active and nothing failed`() {
        val done = SubagentStackSummary.counts(
            listOf(run("a", status = SubagentRunRegistry.RunStatus.SUCCESS)),
        )
        assertTrue(done.allClean)
        val withQueued = SubagentStackSummary.counts(
            listOf(
                run("a", status = SubagentRunRegistry.RunStatus.SUCCESS),
                run("b", status = SubagentRunRegistry.RunStatus.QUEUED),
            ),
        )
        assertFalse("one still waiting is not 'all done'", withQueued.allClean)
    }

    // ── the 2dp aggregate rail ───────────────────────────────────────────

    @Test
    fun `the rail averages executing runs only`() {
        // [feat/subagent-time-only-budget] The rail tracks elapsed / timeout.
        val now = 1_000L + 50_000L
        val progress = SubagentStackSummary.aggregateProgress(
            listOf(
                run("a", timeoutSeconds = 100, startedAt = 1_000L),
                run("b", timeoutSeconds = 100, startedAt = 1_000L),
            ),
            nowMs = now,
        )
        assertNotNull(progress)
        assertEquals(0.5f, progress!!, 0.01f)
    }

    @Test
    fun `queued and finished runs do not move the rail`() {
        val onlyFinished = SubagentStackSummary.aggregateProgress(
            listOf(
                run("a", status = SubagentRunRegistry.RunStatus.SUCCESS, turn = 10, maxTurns = 10),
                run("b", status = SubagentRunRegistry.RunStatus.QUEUED),
            ),
        )
        assertNull("nothing is executing — no rail", onlyFinished)
    }

    @Test
    fun `the rail is clamped away from both ends`() {
        val early = SubagentStackSummary.aggregateProgress(
            listOf(run("a", timeoutSeconds = 100, startedAt = 1_000L)),
            nowMs = 1_000L,
        )!!
        val late = SubagentStackSummary.aggregateProgress(
            listOf(run("a", timeoutSeconds = 100, startedAt = 1_000L)),
            nowMs = 1_000L + 100_000L,
        )!!
        assertTrue("a live rail must read as moving", early >= 0.04f)
        assertTrue("a live rail must never read stuck-full", late <= 0.96f)
    }

    @Test
    fun `a run with no time cap contributes no rail`() {
        assertNull(
            SubagentStackSummary.aggregateProgress(
                listOf(run("a", turn = 3, timeoutSeconds = 0)),
                nowMs = 1_000L + 10_000L,
            ),
        )
    }

    // ── the expanded row's activity line ─────────────────────────────────

    @Test
    fun `a queued run says it is queued, never that it is working`() {
        val activity = SubagentStackSummary.activity(
            run("q", status = SubagentRunRegistry.RunStatus.QUEUED),
        )
        assertTrue("queued: $activity", activity is SubagentStackSummary.Activity.Queued)
    }

    @Test
    fun `the measured wait rides along with the queued state`() {
        val activity = SubagentStackSummary.activity(
            run(
                "q",
                status = SubagentRunRegistry.RunStatus.QUEUED,
                queuedAt = 1_000L,
            ),
        ) as SubagentStackSummary.Activity.Queued
        // Still queued → queueWaitMs is null by definition → 0 means "unknown".
        assertEquals(0L, activity.waitedMs)
    }

    @Test
    fun `a running run shows its freshest step, not its static title`() {
        val activity = SubagentStackSummary.activity(
            run(
                "a",
                title = "Static task title",
                steps = listOf(step("Read one file"), step("grep ProviderConfigMapping.kt")),
            ),
        ) as SubagentStackSummary.Activity.Working
        assertEquals("grep ProviderConfigMapping.kt", activity.text)
    }

    @Test
    fun `a running run with no steps yet falls back to its title`() {
        val activity = SubagentStackSummary.activity(
            run("a", title = "Audit the parser"),
        ) as SubagentStackSummary.Activity.Working
        assertEquals("Audit the parser", activity.text)
    }

    @Test
    fun `a failed run surfaces the reason and is marked as a failure`() {
        val activity = SubagentStackSummary.activity(
            run(
                "f",
                status = SubagentRunRegistry.RunStatus.FAILED,
                error = "upstream returned 502\nretry later",
            ),
        ) as SubagentStackSummary.Activity.Failed
        assertFalse(activity.timedOut)
        assertEquals("upstream returned 502 retry later", activity.reason)
    }

    @Test
    fun `a timed out run is distinct from a plain failure`() {
        val activity = SubagentStackSummary.activity(
            run("t", status = SubagentRunRegistry.RunStatus.TIMED_OUT),
        ) as SubagentStackSummary.Activity.Failed
        assertTrue("a timeout has different recovery advice", activity.timedOut)
        assertNull(activity.reason)
    }

    @Test
    fun `a completed run shows the report summary, not the state word`() {
        val activity = SubagentStackSummary.activity(
            run(
                "d",
                status = SubagentRunRegistry.RunStatus.SUCCESS,
                summary = "Found 2 counter-examples; the patch is incomplete",
            ),
        ) as SubagentStackSummary.Activity.Done
        assertEquals("Found 2 counter-examples; the patch is incomplete", activity.summary)
    }

    @Test
    fun `a completed run without a summary falls back to its first result line`() {
        val activity = SubagentStackSummary.activity(
            run(
                "d",
                status = SubagentRunRegistry.RunStatus.SUCCESS,
                resultText = "\n\nAll tests pass\nmore prose",
            ),
        ) as SubagentStackSummary.Activity.Done
        assertEquals("All tests pass", activity.summary)
    }

    @Test
    fun `a long reason is clipped to one line`() {
        val activity = SubagentStackSummary.activity(
            run(
                "f",
                status = SubagentRunRegistry.RunStatus.FAILED,
                error = "x".repeat(400),
            ),
        ) as SubagentStackSummary.Activity.Failed
        assertTrue(
            "clipped: ${activity.reason?.length}",
            activity.reason!!.length <= SubagentStackSummary.ERROR_MAX,
        )
        assertTrue("marked as clipped", activity.reason!!.endsWith("…"))
        assertFalse("single line", activity.reason!!.contains('\n'))
    }

    @Test
    fun `waiting for a user answer outranks everything`() {
        val activity = SubagentStackSummary.activity(
            run("w", waitingSince = 5_000L),
        )
        assertTrue(activity is SubagentStackSummary.Activity.WaitingForUser)
    }

    @Test
    fun `a cancelled run is not reported as a failure`() {
        val activity = SubagentStackSummary.activity(
            run("c", status = SubagentRunRegistry.RunStatus.CANCELLED),
        )
        assertEquals(SubagentStackSummary.Activity.Cancelled, activity)
    }

    // ── ordering ─────────────────────────────────────────────────────────

    @Test
    fun `the stack orders live first, then queued, then terminal newest-first`() {
        val ordered = SubagentStackSummary.order(
            listOf(
                run("old-done", status = SubagentRunRegistry.RunStatus.SUCCESS, endedAt = 100L),
                run("queued", status = SubagentRunRegistry.RunStatus.QUEUED, startedAt = 50L),
                run("live", status = SubagentRunRegistry.RunStatus.RUNNING, startedAt = 20L),
                run("new-done", status = SubagentRunRegistry.RunStatus.SUCCESS, endedAt = 900L),
            ),
        )
        assertEquals(listOf("live", "queued", "new-done", "old-done"), ordered.map { it.id })
    }

    // ── sections (the scrollable expanded list) ──────────────────────────

    @Test
    fun `sections split live work from history`() {
        val sections = SubagentStackSummary.sections(
            listOf(
                run("live", status = SubagentRunRegistry.RunStatus.RUNNING, startedAt = 10L),
                run("queued", status = SubagentRunRegistry.RunStatus.QUEUED),
                run("done", status = SubagentRunRegistry.RunStatus.SUCCESS, endedAt = 500L),
                run("failed", status = SubagentRunRegistry.RunStatus.FAILED, endedAt = 900L),
            ),
        )
        assertEquals(2, sections.size)
        assertEquals(SubagentStackSummary.SectionKind.ACTIVE, sections[0].kind)
        assertEquals(listOf("live", "queued"), sections[0].runs.map { it.id })
        assertEquals(SubagentStackSummary.SectionKind.FINISHED, sections[1].kind)
        assertEquals(listOf("failed", "done"), sections[1].runs.map { it.id })
    }

    @Test
    fun `an empty section is omitted`() {
        val onlyFinished = SubagentStackSummary.sections(
            listOf(run("a", status = SubagentRunRegistry.RunStatus.SUCCESS)),
        )
        assertEquals(1, onlyFinished.size)
        assertEquals(SubagentStackSummary.SectionKind.FINISHED, onlyFinished[0].kind)

        val onlyActive = SubagentStackSummary.sections(
            listOf(run("a", status = SubagentRunRegistry.RunStatus.RUNNING)),
        )
        assertEquals(1, onlyActive.size)
        assertEquals(SubagentStackSummary.SectionKind.ACTIVE, onlyActive[0].kind)
    }

    @Test
    fun `a long history is reachable - nothing is dropped by the split`() {
        val many = (1..18).map {
            run("r$it", status = SubagentRunRegistry.RunStatus.SUCCESS, endedAt = it.toLong())
        }
        val sections = SubagentStackSummary.sections(many)
        assertEquals(
            "every run must appear exactly once",
            many.map { it.id }.toSet(),
            sections.flatMap { s -> s.runs.map { it.id } }.toSet(),
        )
        assertEquals(many.size, sections.sumOf { it.runs.size })
    }

    @Test
    fun `the render cap is the registry retention, not a new data limit`() {
        assertEquals(
            SubagentRunRegistry.MAX_RETAINED_RUNS,
            SubagentStackSummary.MAX_VISIBLE_ROWS,
        )
    }

    // ── identity (which agent is this row?) ──────────────────────────────

    /**
     * [fix/subagent-stack-identity] The row showed `run.title`, the model's
     * free-form tool_title — whose default is the literal "Sub-agent". Three
     * parallel delegations all read "Sub-agent".
     */
    @Test
    fun `a generic model title does not stand in for the agent name`() {
        val id = SubagentStackSummary.identity(
            run("x", skillName = "code-scout", title = "Sub-agent"),
        )
        assertEquals("code-scout", id.label)
        assertNull("nothing to disambiguate", id.detail)
        assertFalse(id.builtIn)
    }

    @Test
    fun `an empty title falls back to the skill name`() {
        val id = SubagentStackSummary.identity(run("x", skillName = "code-scout", title = "  "))
        assertEquals("code-scout", id.label)
        assertNull(id.detail)
    }

    /**
     * The built-in runtime is the most common case and has a LOCALIZED name;
     * the model's "Sub-agent" title must not shadow it.
     */
    @Test
    fun `the built-in runtime is identified as built-in`() {
        val id = SubagentStackSummary.identity(
            run("x", skillName = "General", title = "Sub-agent", agentKind = "profile"),
        )
        assertTrue(id.builtIn)
        assertTrue("only General renders the localized general label", id.useGeneralLabel)
        assertNull("'Sub-agent' carries no identity", id.detail)
    }

    @Test
    fun `a selected non-general profile displays its actual name`() {
        val id = SubagentStackSummary.identity(
            run(
                "x",
                skillName = "Researcher",
                title = "Sub-agent",
                agentKind = "profile",
            ),
        )
        assertTrue("the runtime is still built-in", id.builtIn)
        assertFalse("do not replace every profile with the general label", id.useGeneralLabel)
        assertEquals("Researcher", id.label)
        assertNull("the generic tool title is not useful detail", id.detail)
    }

    @Test
    fun `a selected profile keeps its name alongside a real task title`() {
        val id = SubagentStackSummary.identity(
            run(
                "x",
                skillName = "Coder",
                title = "fix the parser",
                agentKind = "profile",
            ),
        )
        assertTrue(id.builtIn)
        assertFalse(id.useGeneralLabel)
        assertEquals("Coder", id.label)
        assertEquals("fix the parser", id.detail)
    }

    @Test
    fun `a real title on a built-in run survives as detail`() {
        val id = SubagentStackSummary.identity(
            run("x", skillName = "general", title = "probe the API", agentKind = "profile"),
        )
        assertTrue(id.builtIn)
        assertEquals("probe the API", id.detail)
    }

    @Test
    fun `a skill run keeps its mission title as the disambiguator`() {
        val id = SubagentStackSummary.identity(
            run("x", skillName = "reviewer", title = "review the patch"),
        )
        assertEquals("reviewer", id.label)
        assertEquals("review the patch", id.detail)
    }

    @Test
    fun `a title equal to the name is not repeated`() {
        val id = SubagentStackSummary.identity(run("x", skillName = "reviewer", title = "Reviewer"))
        assertEquals("reviewer", id.label)
        assertNull(id.detail)
    }

    // ── localization guard ───────────────────────────────────────────────

    /**
     * [fix/subagent-ui-english-state] The old capsule rendered
     * `SubagentRunFormat.statusLabel` — hard-coded English ("Running",
     * "Queued", "Completed") — so a Chinese build showed English state words
     * inside an otherwise Chinese UI. The stack row must return structured
     * facts and let Compose resolve strings.
     */
    @Test
    fun `the summary layer carries no user-facing English`() {
        // Comments are allowed to NAME the old English words (that is how the
        // next reader learns why they are gone); only real string literals in
        // code count. Strip comment lines first, or this guard fails on its
        // own documentation.
        val code = ProductionSources.read("tools/SubagentStackSummary.kt")
            .lineSequence()
            .filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
            .joinToString("\n")
        for (word in listOf("\"Running\"", "\"Queued\"", "\"Completed\"", "\"Failed\"")) {
            assertFalse(
                "no hard-coded state word in the pure layer: $word",
                code.contains(word),
            )
        }
    }
}
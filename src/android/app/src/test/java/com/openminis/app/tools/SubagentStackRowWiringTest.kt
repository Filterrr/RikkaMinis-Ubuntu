package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-stack-row] Source-level guards for the Compose row.
 *
 * Compose cannot be compiled on the plain JVM, so the wiring that turns the
 * pure model into pixels is checked by reading the source. This is the same
 * stance the rest of the sub-agent UI takes (`SubagentRoleDiagnosticsTest`,
 * `SubagentRosterNameConflictTest`), and it exists because the failure mode is
 * silent: the pure layer can be perfect while the composable renders the wrong
 * thing or nothing at all.
 *
 * What is pinned here:
 *  - the row renders the collapsed header AND the expanded rows (not one of
 *    them, and not the old capsule line);
 *  - every counter and every activity case is wired to a string RESOURCE (the
 *    old capsule hard-coded English, which is the bug being fixed);
 *  - the 2dp rail is the aggregated progress, and the row keeps its 30dp
 *    compact shape;
 *  - the ChatScreen call site passes the session key so expansion is per-chat.
 */
class SubagentStackRowWiringTest {

    private val row = ProductionSources.read("ui/chat/SubagentPromptRow.kt")
    private val chat = ProductionSources.read("ui/chat/ChatScreen.kt")

    @Test
    fun `the old horizontal capsule line is gone`() {
        assertFalse(
            "the scrolling rail was the thing being replaced",
            row.contains("horizontalScroll"),
        )
        assertFalse("no per-run capsule any more", row.contains("SubagentCapsule"))
    }

    @Test
    fun `the collapsed header renders all four counters`() {
        for (res in listOf(
            "R.string.subagent_stack_running",
            "R.string.subagent_stack_queued",
            "R.string.subagent_stack_completed",
            "R.string.subagent_stack_failed",
        )) {
            assertTrue("missing counter: $res", row.contains(res))
        }
        assertTrue(
            "counters must come from the pure layer, not be re-derived in the UI",
            row.contains("SubagentStackSummary.parts(counts)"),
        )
    }

    @Test
    fun `the expanded stack renders one row per run with its activity`() {
        assertTrue(row.contains("SubagentStackSummary.sections(runs)"))
        assertTrue(row.contains("SubagentStackSummary.activity(run)"))
        assertTrue(row.contains("SubagentStackSummary.turnLabel(run)"))
        assertTrue(
            "the overflow row states how many were left out",
            row.contains("R.string.subagent_stack_more"),
        )
    }

    /**
     * [fix/subagent-stack-identity] The row used to name itself with
     * `run.title` — the model's free-form tool_title, default "Sub-agent" —
     * so every delegation looked identical and the built-in runtime (which
     * HAS a localized name) showed the most generic word of all.
     */
    @Test
    fun `the row names the agent, not the model's generic title`() {
        assertTrue(
            "identity resolution must come from the tested pure layer",
            row.contains("SubagentStackSummary.identity(run)"),
        )
        assertFalse(
            "run.title must not be the primary label any more",
            row.contains("text = run.title.ifBlank { run.skillName }"),
        )
        assertTrue(
            "the built-in gets its localized name",
            row.contains("R.string.sub_agent_builtin_name"),
        )
    }

    /**
     * [feat/subagent-stack-scroll] The expanded list must SCROLL: history was
     * reachable in the registry (20 retained runs) but the UI folded everything
     * past three rows into a static line the user could not open.
     */
    @Test
    fun `the expanded list scrolls instead of folding history away`() {
        assertTrue(
            "expanded body must be scrollable",
            row.contains(".verticalScroll(rememberScrollState())"),
        )
        assertTrue(
            "scroll container needs a bounded height",
            row.contains("heightIn(") && row.contains("EXPANDED_MAX_HEIGHT_DP.dp"),
        )
        assertFalse(
            "the old static fold line is what made history unreachable",
            row.contains("val shown = ordered.take("),
        )
        assertTrue(
            "finished runs get their own labelled section",
            row.contains("R.string.subagent_stack_section_finished"),
        )
        assertTrue(
            "live work gets its own labelled section",
            row.contains("R.string.subagent_stack_section_active"),
        )
    }

    @Test
    fun `every activity case is localized through a string resource`() {
        for (res in listOf(
            "R.string.subagent_stack_waiting_answer",
            "R.string.subagent_stack_queued_waiting_slot",
            "R.string.subagent_stack_queued_with_wait",
            "R.string.subagent_stack_timed_out",
            "R.string.subagent_stack_failed_short",
            "R.string.subagent_stack_done_short",
            "R.string.subagent_stack_cancelled",
        )) {
            assertTrue("activity case not localized: $res", row.contains(res))
        }
        // The old capsule rendered English state words straight from the
        // formatter. Nothing user-facing may be a bare English literal now —
        // but the file header is allowed to NAME the old words while
        // explaining why they are gone, so strip comments before checking.
        val code = row.lineSequence()
            .filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
            .joinToString("\n")
        assertFalse(
            "no hard-coded state word",
            code.contains("\"Running\"") || code.contains("\"Completed\""),
        )
    }

    @Test
    fun `the rail is the aggregate progress and stays 2dp`() {
        assertTrue(
            "rail must use the pure aggregate, not a single run's turn fraction",
            row.contains("SubagentStackSummary.aggregateProgress(runs)"),
        )
        assertTrue("2dp rail", row.contains(".height(2.dp)"))
    }

    @Test
    fun `the collapsed line keeps its compact shape`() {
        // 6dp vertical padding + 16sp line box ≈ 30dp. A regression to the old
        // 8-10dp padding is the difference between "a line" and "a card".
        assertTrue(
            "compact vertical padding",
            row.contains("top = 6.dp, bottom = 6.dp"),
        )
        assertTrue(
            "line height pinned so a large font scale cannot inflate the row",
            row.contains("lineHeight = 16.sp"),
        )
    }

    @Test
    fun `expansion is remembered per session`() {
        assertTrue(
            "expansion must be saveable (survives rotation/recomposition)",
            row.contains("rememberSaveable(expansionKey)"),
        )
        assertTrue(
            "ChatScreen must pass the session id, or every chat shares one state",
            chat.contains("expansionKey = sessionId"),
        )
        assertFalse(
            "composition must not write state (that fights the user's tap)",
            row.contains("if (lastKey != expansionKey)"),
        )
    }

    @Test
    fun `a failure is visible without expanding`() {
        // The collapsed header is the only surface when the stack is closed, so
        // it must carry the failure colour, not just a counter.
        assertTrue(
            "failed counts must tint the header",
            row.contains("counts.anyFailed") && row.contains("ToolErrorColor"),
        )
    }

    @Test
    fun `the new strings exist in default and zh resources`() {
        for (res in listOf("values", "values-zh")) {
            val xml = ProductionSources.read("../../../../res/$res/strings.xml")
            for (key in listOf(
                "subagent_stack_title",
                "subagent_stack_running",
                "subagent_stack_queued",
                "subagent_stack_completed",
                "subagent_stack_failed",
                "subagent_stack_expand",
                "subagent_stack_collapse",
                "subagent_stack_more",
                "subagent_stack_section_active",
                "subagent_stack_section_finished",
            )) {
                assertTrue("$res missing $key", xml.contains("name=\"$key\""))
            }
        }
    }
}
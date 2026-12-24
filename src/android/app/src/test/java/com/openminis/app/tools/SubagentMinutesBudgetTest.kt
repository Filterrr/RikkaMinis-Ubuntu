package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/subagent-parent-minutes-budget] The parent answers ONE question per
 * spawn — how many minutes does this task need — and that answer is the
 * run's ONLY budget: the wall clock. The turn count is a derived ESTIMATE
 * (the "≈N turns est." readout), never a stop condition.
 *
 * [feat/subagent-time-only-budget] A run stops when its time is up, not
 * when a turn counter hits a number. The only hard turn stop left is
 * [SubagentSkill.HARD_TURN_FUSE], a runaway guard far above what the clock
 * can deliver.
 *
 * These tests pin the arithmetic and the precedence rules:
 *  - minutes → seconds exactly, seconds → turns at 15 s/turn, rounded UP
 *    (telemetry only);
 *  - the estimate clamps at [1, MAX_TURNS_CEILING];
 *  - minutes clamp at [1, 60] (the 3600 s wall-clock ceiling);
 *  - `timeout_seconds` may only TIGHTEN a claimed minute budget;
 *  - no `max_minutes` uses the skill `max_turns` only to pick a wall clock.
 */
class SubagentMinutesBudgetTest {

    private fun budget(
        minutes: Int = 0,
        timeoutSeconds: Int = 0,
        skillMaxTurns: Int = 75,
    ) = SubagentSkill.resolveRunBudget(
        parentMinutes = minutes,
        explicitTimeoutSeconds = timeoutSeconds,
        skillMaxTurns = skillMaxTurns,
    )

    // ── seconds → turns ─────────────────────────────────────────────────

    @Test
    fun `turns are derived at the calibrated pace and round up`() {
        assertEquals(1, SubagentSkill.turnBudgetForTimeoutSeconds(1))
        assertEquals(1, SubagentSkill.turnBudgetForTimeoutSeconds(15))
        // 16 s does not fit in one 15 s turn → round UP instead of to zero.
        assertEquals(2, SubagentSkill.turnBudgetForTimeoutSeconds(16))
        assertEquals(4, SubagentSkill.turnBudgetForTimeoutSeconds(60))
        assertEquals(60, SubagentSkill.turnBudgetForTimeoutSeconds(900))
    }

    @Test
    fun `the turn ceiling matches the frontmatter clamp`() {
        // SubagentSkill.parseSubagentConfig clamps max_turns to [1, 100].
        // A derived budget must not exceed what the token reservation was
        // sized for — turns × per-turn output ceiling is reserved up front.
        assertEquals(
            SubagentSkill.MAX_TURNS_CEILING,
            SubagentSkill.turnBudgetForTimeoutSeconds(SubagentSkill.MAX_TIMEOUT_SECONDS),
        )
        assertEquals(240, SubagentSkill.turnBudgetForTimeoutSeconds(1_000_000))
    }

    @Test
    fun `minutes form is exactly the seconds form`() {
        for (m in 1..60) {
            assertEquals(
                "turn budget for $m min must equal the same window in seconds",
                SubagentSkill.turnBudgetForTimeoutSeconds(m * 60),
                SubagentSkill.turnBudgetForMinutes(m),
            )
        }
    }

    // ── resolution: the parent's answer wins ────────────────────────────

    @Test
    fun `the parent minute answer sets both budgets`() {
        val b = budget(minutes = 10)
        assertEquals(40, b.maxTurns)      // 600 s / 15 s per turn
        assertEquals(600, b.timeoutSeconds)
        assertEquals(10, b.parentMinutes)
        assertEquals(SubagentSkill.BudgetSource.PARENT_MINUTES, b.source)
    }

    @Test
    fun `a minute estimate over the ceiling is clamped, not rejected`() {
        val b = budget(minutes = 999)
        assertEquals(SubagentSkill.MAX_MINUTES, b.parentMinutes)
        assertEquals(SubagentSkill.MAX_TIMEOUT_SECONDS, b.timeoutSeconds)
        assertEquals(SubagentSkill.MAX_TURNS_CEILING, b.maxTurns)
    }

    @Test
    fun `timeout_seconds can tighten a claimed minute budget`() {
        val b = budget(minutes = 10, timeoutSeconds = 300)
        assertEquals(300, b.timeoutSeconds)
        assertEquals(20, b.maxTurns)      // the turn ceiling follows the tighter clock
        assertEquals(SubagentSkill.BudgetSource.PARENT_MINUTES, b.source)
    }

    @Test
    fun `timeout_seconds cannot extend a claimed minute budget`() {
        val b = budget(minutes = 10, timeoutSeconds = 9999)
        assertEquals(600, b.timeoutSeconds)
        assertEquals(40, b.maxTurns)
    }

    @Test
    fun `the shortest budget is one minute, not zero`() {
        val b = budget(minutes = SubagentSkill.MIN_MINUTES)
        assertEquals(60, b.timeoutSeconds)
        assertEquals(4, b.maxTurns)
    }

    // ── legacy path: no answer supplied ─────────────────────────────────

    @Test
    fun `no max_minutes uses the skill turns to pick the clock and derives the estimate`() {
        val b = budget(skillMaxTurns = 75)
        assertNull(b.parentMinutes)
        assertEquals(SubagentSkill.BudgetSource.SKILL_TURNS, b.source)
        // 75 turns × 15 s × 1.25 headroom = 1406 s, raised to the 1800 s
        // default. The clock is the budget; the turn figure is the estimate
        // for that clock (1800 / 15 = 120).
        assertEquals(SubagentSkill.DEFAULT_TIMEOUT_SECONDS, b.timeoutSeconds)
        assertEquals(120, b.maxTurns)
    }

    @Test
    fun `no max_minutes still honours an explicit timeout`() {
        val b = budget(timeoutSeconds = 300, skillMaxTurns = 75)
        assertEquals(300, b.timeoutSeconds)
        assertEquals(20, b.maxTurns) // the estimate follows the clock, not 75
        assertEquals(SubagentSkill.BudgetSource.SKILL_TURNS, b.source)
    }

    @Test
    fun `a skill turn budget above the ceiling is clamped on the legacy path too`() {
        // The skill's max_turns only picks the wall clock now; the clock is
        // clamped to the 3600 s ceiling and the turn figure is its estimate.
        // 500 clamps to MAX_TURNS_CEILING (240) → 240 × 15 s × 1.25 = 4500 s,
        // over the 3600 s ceiling → falls back to the 1800 s default; the
        // turn figure is then the estimate for that clock (1800 / 15 = 120).
        val b = budget(skillMaxTurns = 500)
        assertEquals(SubagentSkill.DEFAULT_TIMEOUT_SECONDS, b.timeoutSeconds)
        assertEquals(120, b.maxTurns)
    }

    // ── the description shown to the parent ─────────────────────────────

    @Test
    fun `the budget description names the source and both limits`() {
        val minutes = SubagentSkill.describeBudget(budget(minutes = 10))
        assertTrue(minutes.contains("10 min"))
        assertTrue(minutes.contains("600s"))
        assertTrue(minutes.contains("40 turns"))

        val legacy = SubagentSkill.describeBudget(budget())
        assertTrue(legacy.contains("max_turns"))
        assertTrue(legacy.contains("turns est."))
    }

    // ── wiring: the schema and the spawn site ───────────────────────────

    @Test
    fun `the spawn schema asks the parent for max_minutes and makes it required`() {
        val src = ProductionSources.read("tools/SubagentSkill.kt")
        assertTrue(
            "spawn_agent must publish a max_minutes parameter",
            src.contains("\"max_minutes\" to AgentToolParam("),
        )
        assertTrue(
            "max_minutes must be REQUIRED — an optional budget question is " +
                "never asked, and the run silently falls back to the skill number",
            src.contains(
                "required = listOf(\"tool_title\", \"query\", \"max_minutes\")",
            ),
        )
        // [T-agent-profiles] The agent selector is OPTIONAL: omitting it runs
        // the built-in `general` profile. If someone ever makes it required
        // again, delegation goes back to needing a SKILL.md first.
        assertTrue(
            "agent must not be required in the spawn schema",
            !src.contains("required = listOf(\"tool_title\", \"agent\""),
        )
        // Order-insensitive on purpose: the list grows as fields are added,
        // and a substring of the whole row breaks every time another
        // parameter lands in the middle of it.
        val orderingStart = src.indexOf("propertyOrdering = listOf(")
        assertTrue(
            "spawn_agent must publish propertyOrdering (Gemini uses it for field order)",
            orderingStart > 0,
        )
        val orderingEnd = src.indexOf(')', orderingStart).let { if (it < 0) src.length else it }
        val ordering = src.substring(orderingStart, orderingEnd)
        assertTrue(
            "Gemini propertyOrdering must list max_minutes (it drives the field order shown to the model)",
            ordering.contains("\"max_minutes\""),
        )
    }

    // ── in-run budget note ──────────────────────────────────────────────

    @Test
    fun `no note while the run has plenty of time`() {
        assertEquals("", SubagentSkill.budgetNote(500, 600))
    }

    @Test
    fun `the note starts at seventy percent and gets urgent at ninety`() {
        val warn = SubagentSkill.budgetNote(150, 600)
        assertTrue(warn.contains("min"))
        assertTrue(warn.contains("intermediate findings"))
        val urgent = SubagentSkill.budgetNote(40, 600)
        assertTrue(urgent.contains("FINAL REPORT") || urgent.contains("final report NOW") || urgent.contains("NOW"))
    }

    @Test
    fun `the note is driven by the clock alone - no turn count in the text`() {
        // [feat/subagent-time-only-budget] With time as the only budget the
        // note never mentions a turn allowance, so a fast model is not told
        // to wrap up while the clock still has room.
        val note = SubagentSkill.budgetNote(150, 600)
        assertTrue(note.contains("left"))
        assertTrue(!note.contains("turn(s)"))
        assertTrue(!note.contains("turns"))
    }

    @Test
    fun `unknown clock degrades to silence, never to a wrong number`() {
        assertEquals("", SubagentSkill.budgetNote(0, 0))
        // No elapsed fraction can be computed without a total: stay silent
        // rather than invent a warning.
        assertEquals("", SubagentSkill.budgetNote(300, 0))
    }

    @Test
    fun `the loop is bounded by time and only the runaway fuse stops turns`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(
            "the model loop must not stop at config.maxTurns any more",
            !runner.contains("while (turns < config.maxTurns)"),
        )
        assertTrue(
            "the loop must run against the runaway fuse",
            runner.contains("while (turns < SubagentSkill.turnFuseForTimeoutSeconds("),
        )
        assertTrue(
            "the fuse must be far above what the 3600 s ceiling can deliver at the fastest pace",
            SubagentSkill.HARD_TURN_FUSE >= SubagentSkill.MAX_TIMEOUT_SECONDS / SubagentSkill.MIN_SECONDS_PER_TURN,
        )
    }

    @Test
    fun `the final stretch is triggered by the clock, not a turn count`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(
            "the report-only final turn must be time-triggered",
            runner.contains("isFinalStretch("),
        )
        assertTrue(
            "the old turns >= maxTurns trigger must be gone",
            !runner.contains("config.reportLastTurn && turns >= config.maxTurns"),
        )
    }
}

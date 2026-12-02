package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch3-token-budget] A spend cap that actually stops the run, with an
 * honest measurement rule: only provider-reported tokens count, so a silent
 * provider can never trip a cap it did not measure.
 */
class SubagentTokenBudgetTest {

    @Test
    fun `a disabled cap never fires`() {
        val b = SubagentTokenBudget(0)
        assertFalse(b.isEnabled)
        assertEquals(SubagentTokenBudget.Action.NONE, b.check(10_000_000))
        assertEquals(0.0, b.usedFraction(10_000_000), 0.0)
    }

    @Test
    fun `warn fires once at 80 percent`() {
        val b = SubagentTokenBudget(1_000)
        assertEquals(SubagentTokenBudget.Action.NONE, b.check(799))
        assertEquals(SubagentTokenBudget.Action.WARN, b.check(800))
        assertEquals("the wrap-up notice must not repeat", SubagentTokenBudget.Action.NONE, b.check(900))
    }

    @Test
    fun `the cap stops at or above 100 percent`() {
        val b = SubagentTokenBudget(1_000)
        assertEquals(SubagentTokenBudget.Action.EXHAUSTED, b.check(1_000))
        assertEquals(SubagentTokenBudget.Action.EXHAUSTED, b.check(5_000))
    }

    @Test
    fun `negative or unknown totals are treated as zero`() {
        val b = SubagentTokenBudget(1_000)
        assertEquals(SubagentTokenBudget.Action.NONE, b.check(-1))
        assertEquals(0.0, b.usedFraction(-1), 0.0)
    }

    @Test
    fun `used fraction is clamped`() {
        val b = SubagentTokenBudget(1_000)
        assertEquals(0.5, b.usedFraction(500), 0.0001)
        assertEquals(1.0, b.usedFraction(9_999), 0.0)
    }

    // ── Runner wiring (Android file; source-level) ─────────────────────

    @Test
    fun `spawn schema offers max_tokens and explains the honesty rule`() {
        val skill = ProductionSources.read("tools/SubagentSkill.kt")
        assertTrue(skill.contains("\"max_tokens\" to AgentToolParam("))
        assertTrue(skill.contains("HARD ceiling"))
        assertTrue(
            "the schema must state the silent-provider limit",
            skill.contains("cannot be ") && skill.contains("\"capped"),
        )
    }

    @Test
    fun `the runner parses the cap and checks it at the turn boundary`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("args.optLong(\"max_tokens\", 0L)"))
        assertTrue(runner.contains("SubagentTokenBudget(maxTokens)"))
        assertTrue(runner.contains("val tokenAction = tokenBudget.check(tokenTotal)"))
        assertTrue(runner.contains("tokenAction == SubagentTokenBudget.Action.WARN"))
        assertTrue(runner.contains("val tokensExhausted = tokenAction == SubagentTokenBudget.Action.EXHAUSTED"))
        // The stop must be a real terminal state, not a notice.
        assertTrue(runner.contains("if (tokensExhausted) {\n                        SubagentRunRegistry.RunStatus.FAILED"))
    }

    @Test
    fun `the cap is not model-adjustable at runtime`() {
        // No tool sets or raises max_tokens; only the spawn argument does.
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(!runner.contains("\"set_token_budget\""))
        assertTrue(!runner.contains("\"extend_tokens\""))
    }
}

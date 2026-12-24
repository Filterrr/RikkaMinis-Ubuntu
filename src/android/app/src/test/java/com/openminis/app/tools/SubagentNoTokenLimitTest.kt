package com.openminis.app.tools

import com.openminis.app.ProductionSources
import com.openminis.app.data.model.SubAgentDefinition
import com.openminis.app.data.model.SubAgentRoster
import org.junit.Assert.*
import org.junit.Test

/** Run-wide tokens are usage, not a quota. API output sizing remains separate. */
class SubagentNoTokenLimitTest {
    @Test
    fun `spawn schema cannot set a cumulative token quota`() {
        val definition = SubagentSkill.definition()
        assertFalse(definition.parameters.containsKey("max_tokens"))
        assertFalse(definition.required.contains("max_tokens"))
        assertFalse(definition.propertyOrdering.orEmpty().contains("max_tokens"))
        assertTrue(definition.parameters.containsKey("max_minutes"))
        assertTrue(definition.parameters.containsKey("timeout_seconds"))
        assertTrue(definition.parameters.containsKey("run_until"))
    }

    @Test
    fun `no provider schema advertises a cumulative quota`() {
        val definition = SubagentSkill.definition()
        for (schema in listOf(definition.toOpenAIJson(), definition.toAnthropicJson(), definition.toGeminiJson())) {
            assertFalse(schema.toString(), schema.toString().contains("\"max_tokens\""))
        }
    }

    @Test
    fun `all legacy role token values normalize to zero without mutating source`() {
        for (legacy in listOf(Long.MIN_VALUE, -1L, 0L, 1L, 2_000_000L, 2_000_001L, Long.MAX_VALUE)) {
            val source = SubAgentDefinition(name = "Reviewer", description = "Review", maxTokens = legacy,
                allowedTools = listOf("file_read"), disallowedTools = listOf("shell_execute"), maxMinutes = 7)
            val normalized = source.clamped()
            assertEquals(0L, normalized.maxTokens)
            assertEquals(legacy, source.maxTokens)
            assertEquals(source.allowedTools, normalized.allowedTools)
            assertEquals(source.disallowedTools, normalized.disallowedTools)
            assertEquals(7, normalized.maxMinutes)
        }
    }

    @Test
    fun `roster load clears legacy limits for builtin and custom roles`() {
        val builtin = SubAgentDefinition.makeBuiltIn().copy(maxTokens = 1)
        val custom = SubAgentDefinition(name = "Auditor", description = "Audit", maxTokens = Long.MAX_VALUE)
        val normalized = SubAgentRoster.normalize(listOf(builtin, custom))
        assertEquals(2, normalized.size)
        assertTrue(normalized.all { it.maxTokens == 0L })
        assertEquals(listOf(0, 1), normalized.map { it.sortOrder })
    }

    @Test
    fun `resolved execution types have no cumulative token field`() {
        for (type in listOf(SubagentDelegation.Target::class.java, SubagentDelegation.ConfiguredAgent::class.java)) {
            assertFalse(type.name, type.declaredFields.any { it.name == "maxTokens" })
        }
    }

    @Test
    fun `usage can cross old ceilings and later turns still run`() {
        val registry = SubagentRunRegistry()
        val run = registry.register("block", "skill", "general", "task", "title", maxTurns = 4)
        val ledger = SubagentCostLedger()
        ledger.reserve(run.id, "general", 1L)
        for (turn in 1..4) {
            registry.turnStarted(run.id, turn)
            registry.addUsage(run.id, 1_000_000, 500_000)
            val live = registry.runs.value.single()
            assertEquals(turn, live.turn)
            assertEquals(SubagentRunRegistry.RunStatus.RUNNING, live.status)
        }
        val live = registry.runs.value.single()
        val total = live.tokensIn.toLong() + live.tokensOut.toLong()
        assertEquals(6_000_000L, total)
        ledger.settle(run.id, total, hasReportedUsage = true)
        assertEquals(total, ledger.totalReportedTokens())
        assertEquals("6000000 tok", ledger.summary())
    }

    @Test
    fun `runner never reads or merges legacy quota arguments`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertFalse(runner.contains("args.optLong(\"max_tokens\""))
        assertFalse(runner.contains("delegation?.maxTokens"))
        assertFalse(runner.contains("SubagentTokenBudget"))
        assertFalse(runner.contains("clampTokens("))
        assertFalse(runner.contains("maxTokens: Long"))
    }

    @Test
    fun `loop has no token warning or exhaustion termination`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertFalse(runner.contains("tokensExhausted"))
        assertFalse(runner.contains("tokenBudget.check("))
        assertFalse(runner.contains("TOKEN BUDGET EXHAUSTED"))
        assertFalse(runner.contains("[token budget:"))
        assertTrue(runner.contains("if (timeExhausted) {"))
        assertTrue(runner.contains("while (turns < SubagentSkill.turnFuseForTimeoutSeconds("))
    }

    @Test
    fun `parent token pool can never refuse or reserve a child`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        val viewModel = ProductionSources.read("ui/chat/ChatViewModel.kt")
        assertTrue(runner.contains("if (deps.parentRunDeadlineExpired())"))
        assertTrue(viewModel.contains("override fun parentRunDeadlineExpired(): Boolean"))
        assertTrue(viewModel.contains("activeRunBudget?.isExpired() == true"))
        for (text in listOf(runner, viewModel)) {
            assertFalse(text.contains("TokenBudgetChildGuard"))
            assertFalse(text.contains("subagentBudgetGuard"))
        }
        assertFalse(runner.contains("tryReserveChildBudget"))
        assertFalse(runner.contains("consumeChildTokens"))
        assertFalse(runner.contains("worstCaseChildTokens"))
    }

    @Test
    fun `real usage ledger and per request output sizing remain wired`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(runner.contains("registry.addUsage("))
        assertTrue(runner.contains("ledger?.reserve(run.id, skillName, displayCeilingTokens)"))
        assertTrue(runner.contains("ledger?.settle("))
        assertTrue(runner.contains("maxTokens = resolveSubagentTurnMaxTokens("))
        assertTrue(runner.contains("SubagentHistoryBudget.trim("))
    }

    @Test
    fun `chat and scheduled role snapshots cannot forward deprecated caps`() {
        for (path in listOf("ui/chat/ChatViewModel.kt", "scheduled/ScheduledAgentRunner.kt")) {
            val text = ProductionSources.read(path)
            assertFalse(path, text.contains("maxTokens = def.maxTokens"))
            assertTrue(path, text.contains("maxMinutes = def.maxMinutes"))
            assertTrue(path, text.contains("disallowedTools = def.disallowedTools"))
        }
    }
}

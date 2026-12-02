package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch1] Wiring guards for the three Runner seams that plain-JVM tests
 * cannot execute (SubagentRunner.kt imports android.*): the identity-keyed
 * dedupe, the all-invocations MCP gate, and the pausable ask_user budget.
 * Source-level pins, same technique as the existing *WiringTest family.
 */
class SubagentBatch1WiringTest {

    private val runner: String by lazy { ProductionSources.read("tools/SubagentRunner.kt") }
    private val schema: String by lazy { ProductionSources.read("tools/SubagentSkill.kt") }

    @Test
    fun `dedupe is keyed by execution identity, not task text alone`() {
        assertTrue(
            "the spawn path must build a scoped identity key",
            runner.contains("SubagentTaskFingerprint.scopedIdentityKey("),
        )
        assertTrue(
            "the early probe must carry the identity",
            runner.contains("registry.findActiveDuplicate(skill.id, query, identityKey, idempotencyKey)"),
        )
        assertTrue(
            "atomic registration must persist the identity",
            runner.contains("identityKey = identityKey,") &&
                runner.contains("idempotencyKey = idempotencyKey,"),
        )
        assertTrue(
            "the schema must publish the explicit dedupe namespace",
            schema.contains("\"idempotency_key\" to AgentToolParam("),
        )
    }

    @Test
    fun `the MCP gate judges every invocation`() {
        assertTrue(
            "the shell gate must iterate all attempts, not sample the first",
            runner.contains("for (attempt in SubagentMcpScope.attemptsInCommand(command))"),
        )
        assertTrue(
            "the single-attempt gate must be gone",
            !runner.contains("when (val attempt = SubagentMcpScope.attemptInCommand(command))"),
        )
    }

    @Test
    fun `ask_user pauses the run budget and marks the wait`() {
        assertTrue(
            "the ask_user branch must pause the clock",
            runner.contains("clock?.pause()"),
        )
        assertTrue(
            "the wait must be visible to the registry",
            runner.contains("registry.setWaitingForUser(runId, true)"),
        )
        assertTrue(
            "resume must happen in finally — a thrown answer must not freeze the budget",
            runner.contains("clock?.resume()") &&
                runner.contains("registry.setWaitingForUser(runId, false)"),
        )
        assertTrue(
            "the loop deadline must read the pausable clock",
            runner.contains("runClocks[run.id]?.runDeadlineNanos ?: deadlineNanos"),
        )
    }

    @Test
    fun `offered tools have executors`() {
        assertTrue(
            "apply_patch must have a real executor branch",
            runner.contains("ApplyPatchTool.NAME -> {"),
        )
        assertTrue(
            "agent_status must have a real executor branch",
            runner.contains("\"agent_status\" -> {"),
        )
    }
}

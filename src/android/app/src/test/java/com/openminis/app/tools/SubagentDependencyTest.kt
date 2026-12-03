package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch3-dependency-orchestration] Pipelines are orchestrated by the
 * PARENT (children never spawn children), and the two load-bearing rules are
 * source-level because the wait runs on Android coroutines:
 *
 *  1. validate unknown ids BEFORE a run row exists — nothing spawned;
 *  2. wait BEFORE the scheduler slot — a waiting run must not hold the
 *     capacity its dependency needs (serial-skill deadlock);
 *  3. a failed/cancelled/timed-out dependency blocks the dependent run.
 */
class SubagentDependencyTest {

    private val runner = ProductionSources.read("tools/SubagentRunner.kt")
    private val skill = ProductionSources.read("tools/SubagentSkill.kt")

    @Test
    fun `spawn schema offers depends_on and explains pipelines`() {
        assertTrue(skill.contains("\"depends_on\" to AgentToolParam("))
        assertTrue(skill.contains("research -> code -> review"))
        assertTrue(skill.contains("NOT started"))
    }

    @Test
    fun `unknown dependencies are rejected before spawning`() {
        val parseAt = runner.indexOf("val dependsOn = args.optString(\"depends_on\"")
        val registerAt = runner.indexOf("val outcome = registry.registerOrReuse(")
        assertTrue(parseAt in 1 until registerAt)
        assertTrue(runner.contains("val dependencyIds = (dependsOn + pipeFrom).distinct()"))
        // [feat/subagent-pipeline-handoff] pipeline sources are implied dependencies
        assertTrue(runner.contains("val unknown = dependencyIds.filter { it !in known }"))
        assertTrue(runner.contains("Nothing was spawned."))
    }

    @Test
    fun `both spawn paths wait before acquiring a scheduler slot`() {
        val waitSites = Regex("""awaitDependencies\(run, dependencyIds, deadlineNanos\)""")
            .findAll(runner).count()
        assertTrue("detached + inline must both wait, found $waitSites", waitSites >= 2)
        // In each path the wait precedes its scheduler.run call.
        val detachedWait = runner.indexOf("awaitDependencies(run, dependencyIds, deadlineNanos)")
        val detachedScheduler = runner.indexOf("scheduler.run(skill.id, config.maxParallel, deadlineNanos)")
        assertTrue(detachedWait in 1 until detachedScheduler)
    }

    @Test
    fun `a failed dependency blocks the dependent run`() {
        assertTrue(runner.contains("dependency '\${blocked.id.take(8)}' ended"))
        assertTrue(runner.contains("SubagentRunRegistry.RunStatus.FAILED"))
        assertTrue(runner.contains("was not started"))
        assertTrue(runner.contains("timed out waiting for dependency run(s)"))
    }

    @Test
    fun `children still cannot spawn children`() {
        // The primitive is parent-side only: depends_on does not grant a
        // child spawn_agent (FORBIDDEN_TOOLS still removes it).
        assertTrue(skill.contains("FORBIDDEN_TOOLS"))
        assertTrue(runner.contains("if (name in SubagentSkill.FORBIDDEN_TOOLS)"))
    }
}

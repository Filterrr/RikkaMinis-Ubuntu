package com.openminis.app.tools

import android.content.Context
import com.openminis.app.data.model.*
import com.openminis.app.provider.LLMProvider
import com.openminis.app.sandbox.PRootKernel
import com.openminis.app.sandbox.offload.ProviderExecutionGateway as Gateway
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

private var assertions = 0
private fun verify(condition: Boolean, message: String) {
    assertions++
    check(condition) { message }
}

private const val REPORT = """summary: Completed the offline multi-turn regression and retained the later report.
status: done
key_findings:
- The second tool result was received after provider usage exceeded the legacy limit.
- The final report is substantive and arrived on the third model turn.
gaps: none
artifacts: none
"""

private class Fixture(val label: String) : AutoCloseable {
    val registry = SubagentRunRegistry()
    val ledger = SubagentCostLedger()
    val scheduler = SubagentScheduler()
    val orchestration = SubagentOrchestration.Registries()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val root = Files.createTempDirectory(File(System.getProperty("harness.workDir")).toPath(), "sandbox-").toFile()
    var parentExpired = false
    val browserCalls = mutableListOf<String>()
    val skill = object : SkillInfo {
        override val name = "offline-worker"
        override val description = "Offline stream regression worker"
        override val body = "Complete the requested offline regression and give a factual final report."
        override val frontmatter = "subagent: true\nmax_turns: 12\nplan_first: false\nallowed_tools: [browser_use]\nmax_parallel: 2"
    }
    val provider = object : LLMProvider {
        override var model = LLMModel("offline-model", "Offline model", "offline", contextWindow = 128_000, maxOutputTokens = 4096)
        override var instanceContext: ProviderInstance? = ProviderInstance()
    }
    val runner = SubagentRunner(Context(), scheduler, registry, orchestration, object : SubagentRunner.Deps {
        override fun findSkill(skillName: String): SkillInfo? = skill.takeIf { skillName == it.name }
        override fun isSkillEnabledForSession(skillId: String) = true
        override fun agentTools() = listOf(AgentToolDefinition("browser_use", "Offline browser seam", emptyMap()))
        override fun currentProvider() = provider
        override fun activeSessionId() = label
        override suspend fun executeBrowserUse(argsJson: String): ToolExecutionResult {
            browserCalls += JSONObject(argsJson).optString("marker")
            return ToolExecutionResult("offline evidence ${browserCalls.size}: deterministic page text", true)
        }
        override fun maybeReloadSkillsForPath(argsJson: String) = Unit
        override fun unwrapFlowException(e: Throwable) = e
        override fun orchestrationScope() = scope
        override fun subagentCostLedger() = ledger
        override fun parentRunDeadlineExpired() = parentExpired
        override fun configuredSubagents() = listOf(SubagentDelegation.ConfiguredAgent(
            name = skill.name, description = "Configured offline speciality", instructions = "CONFIGURED_MISSION_MARKER",
        ))
    })
    init { Gateway.reset(); PRootKernel.root = root }
    suspend fun spawn(mode: String = "done", extra: JSONObject = JSONObject()): ToolExecutionResult {
        val args = JSONObject().put("agent", skill.name).put("query", "Exercise $label without token quota")
            .put("max_tokens", 1).put("run_until", mode).put("tool_title", label)
        extra.keys().forEach { key -> args.put(key, extra.get(key)) }
        return runner.executeSpawnAgent(args.toString(), "block-${registry.runs.value.size}")
    }
    fun run() = registry.runs.value.first()
    suspend fun join(runId: String) = runner.executeOrchestrationTool(SubagentOrchestrationTools.JOIN_NAME,
        JSONObject().put("run_ids", runId).put("timeout_sec", 10).toString())
    override fun close() { scope.cancel(); root.deleteRecursively() }
}

private fun toolTurn(n: Int) = arrayOf<LLMStreamChunk>(
    LLMStreamChunk.Text("Collected evidence in turn $n.\n"),
    LLMStreamChunk.Usage(LLMUsage(inputTokens = 30 + n, outputTokens = 10 + n, latestContextTokens = 1000)),
    LLMStreamChunk.ToolCallComplete("tool-$n", "browser_use", JSONObject().put("marker", "turn-$n")),
    LLMStreamChunk.Finished("tool_use"),
)
private fun enqueueThreeTurns() {
    Gateway.enqueue(*toolTurn(1))
    Gateway.enqueue(*toolTurn(2))
    Gateway.enqueue(LLMStreamChunk.Text(REPORT), LLMStreamChunk.Usage(LLMUsage(33, 13, latestContextTokens = 1000)), LLMStreamChunk.Finished("end_turn"))
}
private fun assertCompleted(f: Fixture, result: ToolExecutionResult, requests: Int = 3) {
    val run = f.run()
    verify(result.success, "${f.label}: failed tool result: ${result.output}")
    verify(run.status == SubagentRunRegistry.RunStatus.SUCCESS, "${f.label}: status ${run.status}: ${run.error}")
    verify(run.runOutcome == SubagentRunAssessment.Outcome.COMPLETED, "${f.label}: outcome ${run.runOutcome}")
    verify(run.turn == 3, "${f.label}: expected 3 turns, got ${run.turn}")
    verify(run.tokensIn >= 96 && run.tokensOut >= 36, "${f.label}: cumulative provider accounting was lost")
    verify(f.browserCalls == listOf("turn-1", "turn-2"), "${f.label}: tools after legacy quota were not executed")
    verify(run.resultText.contains("third model turn"), "${f.label}: final report missing")
    verify(Gateway.requests.size == requests, "${f.label}: expected $requests gateway attempts, got ${Gateway.requests.size}")
    verify(Gateway.requests.all { it.maxTokens == 4096 }, "${f.label}: legacy limit leaked into per-call output sizing")
    verify(Gateway.requests.first().systemPrompt.orEmpty().contains("CONFIGURED_MISSION_MARKER"), "${f.label}: real delegation mission was not resolved")
    verify(Gateway.requests.last().messages.any { m -> m.contentParts.any { it is AgentContentPart.ToolResult && it.id == "tool-2" } }, "${f.label}: subsequent request did not receive real tool history")
    val noticesAndPrompts = run.notices + Gateway.requests.joinToString { it.systemPrompt.orEmpty() }
    verify(!Regex("80\\s*%|token (budget|limit|quota).{0,80}(exhaust|wrap|clos|80)|remaining token", RegexOption.IGNORE_CASE).containsMatchIn(noticesAndPrompts), "${f.label}: obsolete token wrap-up warning leaked")
    val entry = f.ledger.all().last()
    verify(entry.hasReportedUsage && entry.reportedTokens >= 132, "${f.label}: real cost ledger was not settled")
    verify(f.scheduler.activeGlobalCount() == 0, "${f.label}: scheduler permit leaked")
}

fun main() = runBlocking {
    Fixture("inline").use { f ->
        enqueueThreeTurns()
        assertCompleted(f, f.spawn())
        val joined = f.join(f.run().id)
        verify(joined.success && joined.output.contains("third model turn"), "inline join lost later report")
        println("PASS inline done + join: legacy max_tokens=1 ignored; 3 turns, 132 reported tokens")
    }
    Fixture("detached").use { f ->
        enqueueThreeTurns()
        val spawned = f.spawn("detach")
        verify(spawned.success, "detach was rejected: ${spawned.output}")
        val id = f.run().id
        val joined = f.join(id)
        assertCompleted(f, joined)
        println("PASS detach + join: actual orchestration deferred returns final third-turn report")
    }
    Fixture("resume").use { f ->
        Gateway.enqueue(*toolTurn(1))
        val first = f.spawn("turn_complete")
        val source = f.run()
        verify(source.isSettled && source.turn == 1, "resume source was not terminal after first turn")
        verify(source.tokensIn + source.tokensOut > 1, "resume source never crossed legacy quota")
        val before = Gateway.requests.size
        enqueueThreeTurns()
        // The source run already exercised one browser call; count only the
        // continuation's tool executions against the shared fixture log.
        f.browserCalls.clear()
        val resumed = f.spawn(extra = JSONObject().put("resume_run_id", source.id))
        verify(f.run().id != source.id, "resume reused a terminal run")
        verify(Gateway.requests[before].messages.any { it.content.contains(source.id) }, "resume context did not carry source run")
        verify(f.run().workspaceDir == source.workspaceDir, "resume did not inherit real workspace")
        assertCompleted(f, resumed, requests = 4)
        println("PASS turn_complete -> resume: source usage > 1 does not block continuation")
    }
    Fixture("retry").use { f ->
        Gateway.scripts.add {
            emit(LLMStreamChunk.Text("ABORTED_ATTEMPT_SHOULD_BE_ROLLED_BACK"))
            throw LLMError.NetworkError(java.io.IOException("offline transient reset"))
        }
        enqueueThreeTurns()
        assertCompleted(f, f.spawn(), requests = 4)
        verify(f.run().notices.contains("retrying"), "real transient retry notice missing")
        verify(!f.run().resultText.contains("ABORTED_ATTEMPT"), "failed stream text was not rolled back")
        println("PASS stream retry: real retry/backoff and transcript rollback, then 3 completed turns")
    }
    Fixture("timeout").use { f ->
        Gateway.scripts.add { delay(1150); toolTurn(1).forEach { emit(it) } }
        val result = f.spawn(extra = JSONObject().put("timeout_seconds", 1))
        verify(!result.success, "timeout unexpectedly succeeded")
        verify(f.run().status == SubagentRunRegistry.RunStatus.TIMED_OUT, "wall clock no longer stops Runner: ${f.run().status}")
        verify(Gateway.requests.size == 1, "expired run started another model turn")
        verify(f.run().tokensIn + f.run().tokensOut > 1, "timeout scenario failed to distinguish usage from time")
        verify(f.ledger.all().single().hasReportedUsage, "timeout lost usage ledger settlement")
        println("PASS real wall-clock timeout: stops at next turn boundary and preserves usage")
    }
    Fixture("cancel").use { f ->
        val started = CompletableDeferred<Unit>()
        Gateway.scripts.add {
            emit(LLMStreamChunk.Usage(LLMUsage(40, 20)))
            emit(LLMStreamChunk.Text("Evidence before explicit cancellation."))
            started.complete(Unit)
            awaitCancellation()
        }
        verify(f.spawn("detach").success, "cancellable detached spawn failed")
        withTimeout(5000) { started.await() }
        val id = f.run().id
        val cancelled = f.runner.executeOrchestrationTool(SubagentOrchestrationTools.CANCEL_NAME,
            JSONObject().put("run_ids", id).put("reason", "offline explicit cancel").toString())
        verify(cancelled.success, "cancel tool failed")
        withTimeout(5000) { while (f.scheduler.activeGlobalCount() != 0 || f.ledger.all().none { it.hasReportedUsage }) delay(10) }
        verify(f.run().status == SubagentRunRegistry.RunStatus.CANCELLED, "cancel did not terminate registry")
        // Pre-existing contract: buildJoinPrompt treats a deliberate user cancel as a
        // successful join (outcomes.all { it.success || it.cancelled }) and discloses it.
        val cancelledJoin = f.join(id)
        verify(cancelledJoin.output.contains("cancel", ignoreCase = true), "join did not disclose the cancellation")
        verify(!cancelledJoin.output.contains("third model turn"), "cancelled run delivered a report it never produced")
        verify(Gateway.requests.size == 1, "cancelled run called provider again")
        println("PASS detach cancellation: cancels live Flow, settles real ledger, join discloses cancellation")
    }
    Fixture("parent-deadline").use { f ->
        f.parentExpired = true
        val result = f.spawn()
        verify(!result.success, "expired parent deadline allowed spawn")
        verify(Gateway.requests.isEmpty() && f.registry.runs.value.isEmpty(), "expired parent started work")
        println("PASS parent deadline admission: rejects before provider/registry work")
    }
    println("PASS: 7 real-Runner scenarios; $assertions assertions; no network, API fees, device or real shell")
}

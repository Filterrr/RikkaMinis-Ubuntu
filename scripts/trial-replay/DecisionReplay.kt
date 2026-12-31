package com.openminis.app.conversation

import com.openminis.app.conversation.ProjectTrial.Outcome
import com.openminis.app.data.repository.MemoryRepository
import java.io.File
import java.nio.file.Files

/** Deterministic contract stress, not an estimate of policy effects. Deliberate asymmetric routes. */
fun main() {
    val root = Files.createTempDirectory("decision-replay-").toFile()
    val out = mutableListOf("pair,arm,ambiguous,asked,answered,corrected,has_target,hit,first_text_ms,route")
    try {
        val repository = MemoryRepository(root)
        File(root, "2026-02-01.md").writeText("任务标签 RX91 方案原文")
        val item = repository.listMemoryRecords().single().record
        val binding = RecordBinding("fixture", item.id, item.scope, item.fingerprint, "我说的设计思路是指原始方案")
        val fragment = repository.loadTaskDailyMemoryFragment("设计思路",
            resolution = ProjectMemoryResolution.Bound(binding))!!
        check(fragment.lines().size == 2 && fragment.endsWith("任务标签 RX91 方案原文"))
        val empty = TaskClarification.Context(loaded = true)
        check(TaskClarification.reason("请分析这个模块", empty) == TaskClarification.Reason.MISSING_TARGET)
        check(TaskClarification.reason("请分析这个模块", empty.copy(hasConversation = true)) == null)
        check(OptionReference.choices("第二个", listOf("## 打包\n1. 本地\n2. 远端", "## 测试\n1. 宿主\n2. 设备")).size == 2)
        var clock = 100L
        val meter = ProjectTrial { clock }
        val scope = TurnScope("session", "fixture", 7)
        val arms = listOf(RankingPolicy.BASELINE, RankingPolicy.FEEDBACK)
        val events = listOf("L" to "L", "L" to "C", "Q" to "L", "A" to "A",
            "C" to "A", "F" to "Q", "A" to "F", "L" to "L")
        for ((i, choices) in events.withIndex()) {
            val pair = i + 1
            for (arm in if (pair % 2 == 1) arms else arms.reversed()) {
                val feedback = arm == RankingPolicy.FEEDBACK
                val choice = if (feedback) choices.second else choices.first
                val version = "fixture-$pair-$arm"
                val target = if (pair in listOf(1, 2, 3, 4, 5, 7)) "RX91" else ""
                check(meter.arm(scope, pair, arm, pair in listOf(1, 3, 6), target, true, version))
                val ticket = checkNotNull(meter.armed())
                val outcome = when (choice) {
                    "L", "Q" -> Outcome.QUESTION
                    "A" -> Outcome.ANSWER
                    "C" -> Outcome.CORRECTION
                    else -> Outcome.UNANSWERED
                }
                if (choice == "L") {
                    meter.localQuestion(ticket, scope, clock, true)
                    check(meter.submit(scope, clock, 1) == null)
                    check(meter.csv(ticket, scope, Outcome.UNANSWERED, version) == null)
                } else {
                    check(meter.submit(scope, clock, 1) === ticket)
                    meter.bind(ticket, scope, scope, false, "row")
                    val miss = pair == 5 && !feedback || pair == 7 && feedback
                    meter.request(ticket, scope, "row", 1, arm, if (miss) null else fragment, version)
                    clock += if (pair == 4 && !feedback) 0 else if (feedback) 115 else 105
                    if (choice == "Q") meter.question(ticket) else meter.acceptedBody(ticket, clock)
                    meter.finish(ticket, scope, 1, choice in listOf("C", "A"))
                }
                check(meter.csv(ticket, scope, outcome, "replaced") == null)
                out += checkNotNull(meter.csv(ticket, scope, outcome, version))
                meter.clear(ticket)
            }
        }
    } finally { check(root.deleteRecursively()) }
    out.forEach(::println)
}

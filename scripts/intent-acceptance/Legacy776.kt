package com.openminis.app.conversation

import java.io.File
import java.util.Base64

// Standalone fixture builder, compiled against the exact #776 Git revision, NOT the new encoder.
// Use a fresh, temporary test root only. No account, preferences or app files are involved.
fun main(args: Array<String>) {
    val id = "upgrade-a"
    val root = File(args[1])
    val legacy = ProjectMemorySpace.access(root, id) { File(it, "lessons.v1") }
    val alias = Lesson(LessonKind.ALIAS, "设计思路", "架构蓝图")
    val old = Lesson(LessonKind.ALIAS, "旧代号", "旧入口")
    val ok = Lesson(LessonKind.OK, alias.value, "AX91")
    val rejected = ok.copy(kind = LessonKind.FAIL, value = "ZY55")
    val token = "00000000-0000-4000-8000-000000000776"
    val stale = "00000000-0000-4000-8000-000000000777"
    fun book() = ProjectLessons.read(root, id)
    fun change(c: ProjectLessons.Change) = check(ProjectLessons.change(root, id, book(), c))
    fun link(item: Lesson, key: String, session: String) {
        val trace = LessonTrace(TurnScope(session, id, 11L), false, key)
        check(ProjectLessons.change(root, id, book(), ProjectLessons.Change.Add(item), LessonApproval(key, trace)))
        check(ProjectLessons.linkSource(root, trace, LessonSource(session, "msg")))
    }
    when (args[0]) {
        "generate" -> {
            check(!legacy.exists())
            link(old, stale, "old")
            change(ProjectLessons.Change.Forget(old))
            link(alias, token, "active")
            repeat(3) { change(ProjectLessons.Change.Add(ok)); change(ProjectLessons.Change.Add(rejected)) }
            change(ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK))
            change(ProjectLessons.Change.Stats(true))
            val consent = checkNotNull(book().consent)
            repeat(3) {
                check(ProjectLessons.observe(root, id, consent, "web_fetch", true))
                check(ProjectLessons.observe(root, id, consent, "http_request", false))
            }
            File(args[2]).writeText(Base64.getEncoder().encodeToString(legacy.readBytes()) + "\n")
        }
        "verify" -> {
            check(!legacy.exists())
            legacy.writeBytes(Base64.getDecoder().decode(File(args[2]).readText().trim()))
        }
        else -> error("expected generate or verify")
    }
    val b = book()
    check(b.history == listOf(alias) + List(3) { listOf(ok, rejected) }.flatten())
    check(b.approvals.first() == LessonApproval(token, LessonTrace(TurnScope("active", id, 11L), false, token), LessonSource("active", "msg")))
    check(b.approvals.map { it!!.confirmationId }.distinct().size == 7)
    check(b.revokedSources == setOf(LessonSource("old", "msg")) && b.withdrawn == setOf(old))
    check(b.samples == List(3) { listOf(WebSample("web_fetch", true), WebSample("http_request", false)) }.flatten())
    check(b.consent != null && b.ranking == RankingPolicy.FEEDBACK && b.version != null)
    println("#776 ${args[0]}: history=7 samples=6 linked=1 withdrawn=1 revokedSources=1 FEEDBACK OK")
}

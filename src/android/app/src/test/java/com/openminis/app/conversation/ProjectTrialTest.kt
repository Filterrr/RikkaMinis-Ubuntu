package com.openminis.app.conversation

import com.openminis.app.conversation.ProjectTrial.Outcome
import com.openminis.app.data.repository.MemoryRecall
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ProjectTrialTest {
    private var clock = 100L
    private val trial = ProjectTrial { clock }
    private val a = TurnScope("session-private", "project-private", 7)
    private val b = a.copy(projectId = "other", bindingRevision = 8)
    private val base = RankingPolicy.BASELINE
    private val marker = "AX91"
    private val recall = "guide\nheading\n[day.md]\n目标 AX91。"
    private fun arm(scope: TurnScope = a, policy: RankingPolicy = base, label: String = marker) {
        assertTrue(trial.arm(scope, 7, policy, false, label))
    }
    private fun start(text: String? = recall): ProjectTrial.Ticket {
        arm()
        val t = trial.submit(a, clock, 4)!!
        trial.bind(t, a, a, false, "row-secret")
        trial.request(t, a, "row-secret", 4, base, text)
        return t
    }
    @Test fun offByDefaultAndRejectsUnlabelledArms() {
        assertNull(trial.submit(a, clock, 4))
        for (pair in listOf(-1,0,1000000)) assertFalse(trial.arm(a,pair,base,false,marker))
        for (target in listOf("secret", "A,12", "A".repeat(25), "AX9", "A1\n2"))
            assertFalse(trial.arm(a,1,base,true,target))
        assertFalse(trial.arm(a,1,RankingPolicy.SHADOW,true,marker))
        assertFalse(trial.arm(a.copy(projectId = null),1,base,true,marker))
        assertNull(trial.state.value)
    }
    @Test fun submitToFirstAcceptedBodyAndOnlyAnonymousNumbers() {
        arm()
        clock = 400L
        val t = trial.submit(a, 120L, 4)!!
        trial.bind(t, a, a, false, "row-secret")
        trial.request(t, a, "row-secret", 4, base, recall)
        clock = 1000L
        for (at in listOf(50L, 1020L, 465L, 615L)) trial.acceptedBody(t, at)
        assertNull(trial.csv(t,a,Outcome.ANSWER))
        trial.finish(t,a,4,true)
        trial.finish(t,a,4,false)
        assertEquals("7,baseline,0,0,1,1,1,1,345",trial.csv(t,a,Outcome.CORRECTION))
        assertEquals("7,baseline,0,1,0,0,1,1,",trial.csv(t,a,Outcome.QUESTION))
        assertNull(trial.csv(t,b,Outcome.ANSWER))
        trial.clear(t)
        assertNull(trial.csv(t,a,Outcome.ANSWER))
    }
    @Test fun questionsCannotMasqueradeAsAnswers() {
        val t = start()
        trial.acceptedBody(t,clock)
        trial.question(t)
        trial.finish(t,a,4,true)
        for (outcome in listOf(Outcome.ANSWER, Outcome.CORRECTION, Outcome.UNANSWERED))
            assertNull(trial.csv(t,a,outcome))
        assertEquals("7,baseline,0,1,0,0,1,1,",trial.csv(t,a,Outcome.QUESTION))
        assertNull(trial.state.value!!.firstMs)
    }
    @Test fun failureWithoutOrAfterPartialTextHasNoLatency() {
        for (body in listOf(false,true)) {
            val t = start(null)
            if (body) trial.acceptedBody(t,clock)
            trial.finish(t,a,4,false)
            assertNull(trial.csv(t,a,Outcome.CORRECTION))
            assertEquals("7,baseline,0,0,0,0,1,0,",trial.csv(t,a,Outcome.UNANSWERED))
            trial.clear(t)
        }
    }
    @Test fun markerIsAWholeTokenInDailyTextNotFileNameOrGuide() {
        val t = start("AX91\nAX91\n[AX91.md]\nVAX91 AX912 AX91_X")
        assertFalse(trial.state.value!!.hit)
        trial.request(t,a,"row-secret",4,base,"guide\nheading\n[AX91] annotation")
        assertTrue(trial.state.value!!.hit)
    }
    @Test fun onlyOwnDraftCanBecomeARealSession() {
        val draft = a.copy(sessionId = "__new__x")
        assertTrue(trial.arm(draft,9,RankingPolicy.FEEDBACK,true,""))
        val t = trial.submit(draft,clock,0)!!
        trial.bind(t,draft,a,true,"row")
        trial.request(t,a,"row",0,RankingPolicy.FEEDBACK,recall)
        trial.finish(t,a,0,true)
        assertNull(trial.csv(t,draft,Outcome.QUESTION))
        assertEquals("9,feedback,1,1,0,0,0,0,",trial.csv(t,a,Outcome.QUESTION))
        trial.clear(t)
        for ((target, promote) in listOf(b to true, a to false)) {
            arm(draft)
            trial.bind(trial.submit(draft,clock,0)!!,draft,target,promote,"row")
            assertNull(trial.state.value)
        }
    }
    @Test fun rebindPolicyQueueAndMessageChangesInvalidateTrial() {
        for (i in 0..4) {
            val t = start()
            trial.request(t, if (i==0) b else a, if (i==1) "other" else "row-secret", if (i==2) 5 else 4,
                when (i) { 3 -> null; 4 -> RankingPolicy.FEEDBACK; else -> base },recall)
            assertNull("case $i",trial.state.value)
        }
        for (target in listOf(b,a.copy(bindingRevision=9))) {
            val t = start();trial.finish(t,target,4,true);assertNull(trial.state.value)
        }
    }
    @Test fun staleCallbacksAndAutomaticOrDuplicateSendsCannotReuseTicket() {
        val old = start()
        assertNull(trial.submit(a, clock, 4))
        arm(); assertNull(trial.submit(a,null,4))
        val fresh = start(null)
        trial.question(old);trial.clear(old);trial.acceptedBody(old,clock);trial.finish(old,a,4,true)
        assertSame(fresh, trial.state.value!!.ticket)
        trial.finish(fresh,a,4,true)
        assertNull(trial.csv(fresh,a,Outcome.ANSWER))
        clock += 1_800_001L
        assertNull(trial.csv(fresh,a,Outcome.UNANSWERED))
        assertNull(trial.state.value)
    }
    private fun withLog(body: String, run: (List<Pair<String,java.io.File>>) -> Unit) {
        val root = Files.createTempDirectory("v7-recall").toFile()
        try {
            val f = root.resolve("2026-02-01.md");f.writeText(body)
            run(listOf(f.name to f))
        } finally { root.deleteRecursively() }
    }
    @Test fun naturalQuestionUsesSeparateEvidenceAndHonoursWithdrawal() {
        val q = "请问清泉营的手环颜色是什么？"
        val log = "<!-- 2026-02-01 01:00:00 -->\n清泉营甲队手环颜色蓝 AX91\n" +
            "<!-- 2026-02-01 02:00:00 -->\n清泉营乙队手环颜色红 HY23\n" +
            "<!-- 2026-02-01 03:00:00 -->\n清泉营入场口 NOISE\n"
        withLog(log) { files ->
            val out = MemoryRecall.task(files,q)!!
            assertTrue(MemoryRecall.GUIDE_ZH in out && "AX91" in out && "HY23" in out && "NOISE" !in out)
            assertTrue("AX91" in MemoryRecall.search(files,q,12,3780))
            assertFalse("AX91" in MemoryRecall.task(files,q,excludeDaily={ "AX91" in it })!!)
            assertFalse("AX91" in MemoryRecall.search(files,q,12,3780,literal=true))
            val t = start(out);assertTrue(trial.state.value!!.hit);trial.clear(t)
        }
    }
    @Test fun noFallbackForWeakEvidenceGenericRequestsOrDifferentCodes() {
        withLog("清泉营 本地手册") { files ->
            for (q in listOf("清泉营的手环颜色是什么？", "接着上次会话，开干", "/learn", "清泉营的手环颜色A47是什么？"))
                assertNull(q,MemoryRecall.task(files,q))
        }
    }
    @Test fun exactMatchWinsAndHeaderFitsForBothLanguages() {
        withLog("<!-- 2026-02-01 01:00:00 -->\n清泉营手环颜色是什么 AX91\n" +
            "<!-- 2026-02-01 02:00:00 -->\n清泉营乙队手环颜色 HY23\n") { files ->
            val out = MemoryRecall.task(files,"清泉营手环颜色是什么？")!!
            assertTrue("AX91" in out && "HY23" !in out)
        }
        for (word in listOf("lookup","回放")) withLog("$word " + "字".repeat(3000)) { files ->
            val out = MemoryRecall.task(files,word)!!
            assertTrue(out.toByteArray().size <= 4096)
            assertTrue("Truncated" in out)
        }
    }
}

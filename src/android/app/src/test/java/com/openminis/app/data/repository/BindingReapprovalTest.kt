package com.openminis.app.data.repository

import com.openminis.app.conversation.*
import com.openminis.app.tools.MemoryTools
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class BindingReapprovalTest {
    private val root = Files.createTempDirectory("binding-reapproval").toFile()
    private var input = ProjectInput(TurnScope("chat", "A", 1), 1, "", false, true, false, false)
    private fun repo() = ProjectMemorySpace.access(root, "A") { MemoryRepository(it) }
    private fun read() = ProjectLessons.read(root, "A")
    private fun actions() = ProjectActions({ root }, { input }, { "A" }, bindingRecords = { repo().listMemoryRecords() })
    private fun record(): MemoryRecordView {
        val dir = repo().memoryDirectory()
        File(dir, "2020-01-01.md").writeText("<!-- 2020-01-01 10:00:00 -->\n完整原始方案，绝不按同名另配。\n\n")
        return repo().listMemoryRecords().single()
    }
    private suspend fun proposal(a: ProjectActions, text: String): ProjectDialog.Lessons {
        input = input.copy(text = text, revision = input.revision + 1)
        return (a.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
    }
    private suspend fun seed(): MemoryRecordView {
        val target = record()
        val a = actions(); val d = proposal(a, "/learn alias 设计思路 = 原始方案")
        assertEquals(ProjectResult.Notice.LEARNED, a.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), target.record.id))
        return target
    }
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun previouslyBoundTopicCannotSaveAnUnresolvableUnboundReplacement() = runBlocking {
        seed()
        val before = read()
        val alias = Lesson(LessonKind.ALIAS, "设计思路", "双轨方案")
        assertFalse(ProjectLessons.change(root, "A", before, ProjectLessons.Change.Add(alias)))
        assertEquals(before, read())
        val a = actions(); val d = proposal(a, "/learn alias 设计思路 = 双轨方案")
        assertEquals(ProjectResult.Notice.EXPIRED, a.learn(d, ProjectLessons.Change.Add(alias)))
        assertEquals(before, read())
    }

    @Test fun undoForgetAndClearKeepTheNeedForAFreshExplicitRecordChoice() = runBlocking {
        val target = seed()
        for (change in listOf(ProjectLessons.Change.Undo, ProjectLessons.Change.Clear)) {
            assertTrue(ProjectLessons.change(root, "A", read(), change))
            val before = read()
            val a = actions(); val d = proposal(a, "/learn alias 设计思路 = 双轨方案")
            assertEquals(ProjectResult.Notice.EXPIRED, a.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson)))
            assertEquals(before, read())
            val fresh = proposal(a, "/learn alias 设计思路 = 双轨方案")
            assertEquals(ProjectResult.Notice.LEARNED,
                a.learn(fresh, ProjectLessons.Change.Add(fresh.proposal!!.lesson), target.record.id))
            assertEquals(target.record.id, (ProjectRecordBindings.resolve(read(), "设计思路") as ProjectMemoryResolution.Bound).binding.recordId)
        }
        val saved = read()
        assertTrue(ProjectLessons.change(root, "A", saved, ProjectLessons.Change.Forget(saved.history.single())))
        val before = read(); val a = actions(); val d = proposal(a, "/learn alias 设计思路 = 双轨方案")
        assertEquals(ProjectResult.Notice.EXPIRED, a.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson)))
        assertEquals(before, read())
        val confirmed = proposal(a, "/learn alias 设计思路 = 双轨方案")
        assertEquals(ProjectResult.Notice.LEARNED, a.learn(confirmed, ProjectLessons.Change.Add(confirmed.proposal!!.lesson), target.record.id))
        val current = read()
        for (room in listOf(false, true)) assertEquals(current, ProjectLessons.decode(ProjectLessons.encode(current, room), "A", room))
        ProjectMemorySpace.access(root, "A") { dir ->
            val p = ProjectLessons.recallPolicy(dir, "A")
            val body = MemoryTools.executeMemoryGet("{\"keywords\":\"设计思路\"}", MemoryRepository(dir), p::excludes, p::canonical, p::resolution).output
            assertTrue(body, target.original in body)
        }
    }

    @Test fun boundAndUnavailableRecordsNeverBorrowUnscopedExactOrAnalogousFeedback() = runBlocking {
        val target = record()
        val topic = "ARM64 本地构建 APK 失败"
        val a = actions(); val d = proposal(a, "/learn alias $topic = 原始方案")
        assertEquals(ProjectResult.Notice.LEARNED, a.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), target.record.id))
        fun add(item: Lesson) = assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(item)))
        for (name in listOf(topic, "aarch64 本机编译 APK 报错")) repeat(3) { add(Lesson(LessonKind.OK, name, "同名路线")) }
        fun neutral() {
            val b = read().copy(ranking = RankingPolicy.FEEDBACK)
            assertTrue(ProjectRanking.scores(b, topic).isEmpty())
            assertTrue(ProjectRanking.exactFeedback(b, topic).isEmpty())
            assertTrue(ProjectRanking.evidence(b, topic).isEmpty())
            assertNull(b.hint(topic, emptySet()))
        }
        neutral()
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Forget(d.proposal!!.lesson)))
        neutral()
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Clear))
        repeat(3) { add(Lesson(LessonKind.OK, "aarch64 本机编译 APK 报错", "同名路线")) }
        neutral()
    }

    @Test fun normalizedNamesStayIdentityManagedAndMissingRecordsHaveNoLabelFallback() = runBlocking {
        val target = record()
        val a = actions(); val initial = proposal(a, "/learn alias Ａｌｐｈａ = 原始方案")
        assertEquals(ProjectResult.Notice.LEARNED, a.learn(initial, ProjectLessons.Change.Add(initial.proposal!!.lesson), target.record.id))
        val before = read()
        assertFalse(ProjectLessons.change(root, "A", before, ProjectLessons.Change.Add(Lesson(LessonKind.ALIAS, "alpha", "其他方案"))))
        assertEquals(before, read())
        assertTrue(repo().deleteFile(target.record.file))
        input = input.copy(revision = input.revision + 1, text = "/learn alias alpha = 其他方案")
        assertEquals(ProjectResult.Notice.NO_RECORD, a.prepare(input, false))
        assertEquals(before, read())
    }

    @Test fun dialogAndCommitShareTheSameFreshRecordRequirement() {
        val source = com.openminis.app.ProductionSources.read("ui/chat/LessonsDialog.kt")
        assertTrue(source, "ProjectRecordBindings.requiresRecord(book, proposal.lesson)" in source)
        assertTrue(source, "(!requiresRecord || selected != null)" in source)
        val writer = com.openminis.app.ProductionSources.read("conversation/ProjectLessons.kt")
        assertTrue(writer, "ProjectRecordBindings.requiresRecord(book, change.item) && approval.binding == null" in writer)
    }

    @Test fun localReapprovalSavesOnlyTheFreshRecordLink() = runBlocking {
        val target = seed()
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Undo))
        val a = actions(); val d = proposal(a, "/learn alias 设计思路 = 双轨方案")
        assertFalse(d.proposal!!.sendCorrection)
        assertEquals(ProjectResult.Notice.EXPIRED, a.once(d))
        assertEquals(ProjectResult.Notice.LEARNED,
            a.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), target.record.id))
        val approval = read().approvals.single()!!
        assertNull(approval.trace)
        assertNull(approval.source)
        assertEquals(d.confirmationId, approval.confirmationId)
        assertEquals(d.input.text, approval.binding!!.correction)
        assertEquals(target.record.id, approval.binding!!.recordId)
        assertEquals(ProjectResult.Notice.EXPIRED,
            a.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), target.record.id))
    }

    @Test fun reapprovalSendOnceDoesNotSaveAndSaveAndSendCarriesTheOriginalCorrection() = runBlocking {
        val target = seed()
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Clear))
        val before = read(); val a = actions()
        val once = proposal(a, "我说的设计思路是指双轨方案")
        assertTrue(once.proposal!!.sendCorrection)
        assertEquals(ProjectResult.Notice.EXPIRED, a.learn(once, ProjectLessons.Change.Add(once.proposal!!.lesson)))
        assertEquals(ProjectResult.Send(), a.once(once))
        assertEquals(before, read())
        assertEquals(ProjectResult.Notice.EXPIRED,
            a.learn(once, ProjectLessons.Change.Add(once.proposal!!.lesson), target.record.id))
        val confirmed = proposal(a, "我说的设计思路是指双轨方案")
        val sent = a.learn(confirmed, ProjectLessons.Change.Add(confirmed.proposal!!.lesson), target.record.id) as ProjectResult.Send
        assertTrue(sent.learned)
        assertFalse(sent.saved)
        assertEquals(confirmed.confirmationId, sent.lessonTrace!!.confirmationId)
        assertEquals(confirmed.input.scope, sent.lessonTrace!!.origin)
        val after = read(); val approval = after.approvals.single()!!
        assertEquals(sent.lessonTrace, approval.trace)
        assertEquals(confirmed.input.text, approval.binding!!.correction)
        assertEquals(target.record.id, approval.binding!!.recordId)
        assertEquals(before.revokedBindings, after.revokedBindings)
        assertEquals(ProjectResult.Notice.EXPIRED, a.once(confirmed))
    }

    @Test fun cancellingOrEditingAReapprovalCannotSaveOrSend() = runBlocking {
        val target = seed()
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Clear))
        val before = read(); val a = actions()
        val cancelled = proposal(a, "我说的设计思路是指双轨方案")
        a.dismiss(cancelled)
        assertEquals(ProjectResult.Notice.EXPIRED, a.once(cancelled))
        assertEquals(ProjectResult.Notice.EXPIRED,
            a.learn(cancelled, ProjectLessons.Change.Add(cancelled.proposal!!.lesson), target.record.id))
        val edited = proposal(a, "我说的设计思路是指双轨方案")
        input = input.copy(revision = input.revision + 1)
        assertEquals(ProjectResult.Notice.EXPIRED, a.once(edited))
        assertEquals(ProjectResult.Notice.EXPIRED,
            a.learn(edited, ProjectLessons.Change.Add(edited.proposal!!.lesson), target.record.id))
        assertEquals(before, read())
    }

    @Test fun normalizedIdentityTopicCannotDowngradeButAnOrdinaryPredecessorCanPointToIt() = runBlocking {
        seed()
        val topic = "设计思路"
        val before = read()
        assertFalse(ProjectLessons.change(root, "A", before,
            ProjectLessons.Change.Add(Lesson(LessonKind.ALIAS, topic, "其他方案"))))
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(Lesson(LessonKind.ALIAS, "架构回顾", topic))))
        assertTrue(ProjectRecordBindings.resolve(read(), "架构回顾") is ProjectMemoryResolution.Bound)
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Add(Lesson(LessonKind.OK, topic, "只读查看"))))
        val direct = read().copy(ranking = RankingPolicy.FEEDBACK)
        assertTrue(ProjectRanking.scores(direct, topic).isEmpty()) // fewer than three direct confirmations
    }
}

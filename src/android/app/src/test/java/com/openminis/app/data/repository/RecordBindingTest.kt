package com.openminis.app.data.repository

import com.openminis.app.conversation.*
import com.openminis.app.tools.MemoryTools
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Actual composer actions + project snapshot codec + lifecycle + both retrieval paths. */
class RecordBindingTest {
    private val root = Files.createTempDirectory("record-binding").toFile()
    private var input = ProjectInput(TurnScope("session", "A", 1), 1, "", false, true, false, false)
    private fun repo(id: String = "A") = ProjectMemorySpace.access(root, id) { MemoryRepository(it) }
    private fun book(id: String = "A") = ProjectLessons.read(root, id)
    private val actions = ProjectActions({ root }, { input }, { it.scope.projectId },
        bindingRecords = { repo(checkNotNull(it.scope.projectId)).listMemoryRecords() })
    private val topic = "设计思路"
    private val label = "原始方案"
    private fun seed(body: String = "完整原始设计：蓝桥采用双通道，容量为四十二。", date: String = "2020-01-01"): MemoryRecordView {
        val repo = repo()
        val file = File(repo.memoryDirectory(), "$date.md")
        file.appendText("<!-- $date 10:00:00 -->\n$body\n\n")
        return repo.listMemoryRecords().last { it.record.file == file.name }
    }
    private suspend fun dialog(): ProjectDialog.Lessons {
        input = input.copy(revision = input.revision + 1, text = "我说的${topic}是指$label")
        return (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
    }
    private suspend fun bind(view: MemoryRecordView): Pair<ProjectDialog.Lessons, ProjectResult> {
        val d = dialog()
        return d to actions.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), view.record.id)
    }
    private fun resolution(query: String = topic, id: String = "A"): ProjectMemoryResolution =
        ProjectMemorySpace.access(root, id) { ProjectLessons.recallPolicy(it, id).resolution(query) }
    private fun recall(manual: Boolean, id: String = "A", request: String = topic): String? = ProjectMemorySpace.access(root, id) { dir ->
        val policy = ProjectLessons.recallPolicy(dir, id)
        val repo = MemoryRepository(dir)
        if (manual) MemoryTools.executeMemoryGet(JSONObject().put("keywords", request).put("scope", "all").toString(),
            repo, policy::excludes, policy::canonical, policy::resolution).output
        else repo.loadTaskDailyMemoryFragment(request, excludeDaily = policy::excludes,
            canonical = policy.canonical(request), resolution = policy.resolution(request))
    }
    private fun unavailable() {
        for (manual in listOf(false, true)) {
            val out = recall(manual).orEmpty()
            assertTrue(out, out.startsWith("Bound memory unavailable:"))
            assertFalse(out, "DECOY" in out)
        }
    }
    private fun lifecycle(change: MemoryChange) {
        val r = repo(); assertEquals(MemoryApprovalResult.Applied, r.applyMemoryApproval(r.prepareMemoryChange(change)))
    }
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun explicitSelectionPersistsIdentityAndFullOriginalAcrossSessionsBeyondSevenFiles() = runBlocking {
        val view = seed()
        repeat(10) { seed("$label DECOY-$it", "2026-12-${it + 10}") }
        val d = dialog()
        assertEquals(view, d.records.single { it.record.id == view.record.id })
        assertEquals(ProjectMemoryResolution.Unbound, resolution())
        val sent = actions.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), view.record.id) as ProjectResult.Send
        assertTrue(sent.learned)
        val binding = (resolution() as ProjectMemoryResolution.Bound).binding
        assertEquals(view.record.id, binding.recordId); assertEquals(view.record.scope, binding.scope)
        assertEquals(view.record.fingerprint, binding.fingerprint); assertEquals(d.input.text, binding.correction)
        assertEquals(MemoryConfirmation.UNCONFIRMED, repo().listMemoryRecords().first().record.confirmation)
        assertNull(book().aliasFor(topic)); assertNull(book().hint(topic, emptySet()))
        val source = LessonSource("session", "correction-message")
        assertTrue(ProjectLessons.linkSource(root, sent.lessonTrace!!, source))
        assertEquals(source, book().approvals.single()!!.source)
        input = input.copy(scope = TurnScope("new-session", "A", 2), revision = input.revision + 1)
        for (manual in listOf(false, true)) {
            val out = recall(manual, request = "请帮我$topic。")!!
            assertTrue(out, view.original in out && binding.recordId in out)
            assertFalse(out, "DECOY" in out)
        }
        assertEquals(ProjectMemoryResolution.Unbound, resolution(id = "B"))
        assertFalse(recall(true, "B").orEmpty().contains(view.original))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, ProjectLessons.Change.Add(d.proposal.lesson), view.record.id))
    }

    @Test fun namingAliasIsNotAutomaticallyPromotedAndOnceSavesNothing() = runBlocking {
        seed("$label DECOY")
        val d = dialog(); assertEquals(ProjectResult.Send(), actions.once(d)); assertTrue(book().history.isEmpty())
        val next = dialog()
        assertTrue(actions.learn(next, ProjectLessons.Change.Add(next.proposal!!.lesson)) is ProjectResult.Send)
        assertEquals(ProjectMemoryResolution.Unbound, resolution()); assertNull(book().approvals.single()!!.binding)
    }

    @Test fun staleSelectionMissingChangedScopeAndSameNameNeverFallback() = runBlocking {
        val view = seed()
        val d = dialog()
        File(repo().memoryDirectory(), view.record.file).writeText("$label DECOY changed")
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), view.record.id))
        assertTrue(book().history.isEmpty())
        val fresh = repo().listMemoryRecords().single()
        bind(fresh)
        File(repo().memoryDirectory(), fresh.record.file).writeText("$label DECOY new same label")
        unavailable()
    }

    @Test fun revokedTargetAndIdenticalReinsertNeverReviveByNameOrUndo() = runBlocking {
        val view = seed(); bind(view); lifecycle(MemoryChange.Revoke(view.record.id)); unavailable()
        seed("$label DECOY")
        unavailable()
        assertTrue(ProjectLessons.change(root, "A", book(), ProjectLessons.Change.Undo)); unavailable()
    }

    @Test fun pendingAndExpiredNeverSelectableOrActivatedByNaming() = runBlocking {
        repo().writeMemory("pending target", MemoryWriteOptions(pending = true))
        repo().writeMemory("expired target", MemoryWriteOptions(validUntil = LocalDate.now().minusDays(1)))
        val d = dialog(); assertTrue(d.records.isEmpty())
        val target = repo().listMemoryRecords().first()
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), target.record.id))
        assertEquals(ProjectMemoryResolution.Unbound, resolution())
        assertTrue(repo().listMemoryRecords().none { it.record.confirmation == MemoryConfirmation.USER_CONFIRMED })
    }

    @Test fun supersededBindingDoesNotFollowReplacementAndAliasCannotOverrideIdentityTopic() = runBlocking {
        val old = seed(); bind(old)
        val fresh = seed("$label DECOY replacement", "2020-01-02")
        lifecycle(MemoryChange.Confirm(fresh.record.id)); lifecycle(MemoryChange.Supersede(fresh.record.id, old.record.id))
        unavailable()
        assertTrue(ProjectLessons.change(root, "A", book(), ProjectLessons.Change.Add(Lesson(LessonKind.ALIAS, topic, "新方案"))))
        unavailable()
        assertTrue(ProjectLessons.change(root, "A", book(), ProjectLessons.Change.Undo)); unavailable()
    }

    @Test fun withdrawalTombstonesSourceAndUndoRestoresOnlyUnrevokedPriorBinding() = runBlocking {
        val first = seed(); val (d, result) = bind(first)
        val source = LessonSource("session", "message-one")
        assertTrue(ProjectLessons.linkSource(root, (result as ProjectResult.Send).lessonTrace!!, source))
        val second = seed("second complete original", "2020-01-02"); bind(second)
        assertEquals(second.record.id, (resolution() as ProjectMemoryResolution.Bound).binding.recordId)
        assertTrue(ProjectLessons.change(root, "A", book(), ProjectLessons.Change.Undo))
        assertEquals(first.record.id, (resolution() as ProjectMemoryResolution.Bound).binding.recordId)
        assertTrue(ProjectLessons.change(root, "A", book(), ProjectLessons.Change.Forget(d.proposal!!.lesson)))
        unavailable(); assertTrue(source in book().revokedSources)
        assertEquals(LessonState.REVOKED, book().state(source))
        assertFalse(ProjectLessons.linkSource(root, result.lessonTrace!!, source))
        assertFalse(ProjectLessons.change(root, "A", book(), ProjectLessons.Change.Undo))
        unavailable()
    }

    @Test fun newBinaryFormatsRoundtripAndRejectProjectOrScopeImport() = runBlocking {
        val view = seed(); bind(view)
        val saved = book()
        for (room in listOf(false, true)) {
            val bytes = ProjectLessons.encode(saved, room)
            assertEquals(if (room) "L7" else "L6", java.io.DataInputStream(bytes.inputStream()).readUTF())
            assertEquals(saved, ProjectLessons.decode(bytes, "A", room))
            assertThrows(IllegalStateException::class.java) { ProjectLessons.decode(bytes, "B", room) }
        }
        val other = Files.createTempDirectory(root.toPath(), "relocated-").toFile()
        ProjectMemorySpace.access(other, "A") { File(it, "lessons.v1").writeBytes(ProjectLessons.encode(saved, false)) }
        assertThrows(IllegalStateException::class.java) { ProjectLessons.read(other, "A") }
        assertTrue(ProjectMemoryResolution.Unavailable::class.java.isInstance(
            ProjectRecordBindings.resolve(saved.copy(approvals = saved.approvals.map { it!!.copy(binding = it.binding!!.copy(projectId = "B")) }), topic)))
    }

    @Test fun exactIdAndScopeRequiredNotStringContainsOrMatchingContent() = runBlocking {
        val view = seed(); bind(view)
        val binding = (resolution() as ProjectMemoryResolution.Bound).binding
        for (wrong in listOf(binding.copy(recordId = "prefix-${binding.recordId}"), binding.copy(scope = "0".repeat(64)),
            binding.copy(fingerprint = "0".repeat(64)))) {
            assertFalse(wrong.matches(view))
            val out = repo().loadTaskDailyMemoryFragment(topic, resolution = ProjectMemoryResolution.Bound(wrong))!!
            assertTrue(out, out.startsWith("Bound memory unavailable:"))
        }
    }
}

package com.openminis.app.data.repository

import com.openminis.app.conversation.*
import com.openminis.app.tools.MemoryTools
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Repair regression inputs are synthetic, not historical acceptance cases. */
class BindingRepairTest {
    private val root = Files.createTempDirectory("binding-repair").toFile()
    private var input = ProjectInput(TurnScope("chat", "A", 1), 1, "", false, true, false, false)
    private fun repo() = ProjectMemorySpace.access(root, "A") { MemoryRepository(it) }
    private fun book() = ProjectLessons.read(root, "A")
    private fun seed(body: String, file: String = "2020-01-01.md"): MemoryRecordView {
        File(repo().memoryDirectory(), file).writeText("<!-- ${file.removeSuffix(".md")} 10:00:00 -->\n$body\n\n")
        return repo().listMemoryRecords().single { it.record.file == file }
    }
    private suspend fun bind(topic: String = "设计思路", body: String = "完整独立记录", file: String = "2020-01-01.md"): MemoryRecordView {
        val view = seed(body, file)
        input = input.copy(revision = input.revision + 1, text = "我说的${topic}是指原始方案")
        val actions = ProjectActions({ root }, { input }, { "A" }, bindingRecords = { repo().listMemoryRecords() })
        val dialog = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
        val sent = actions.learn(dialog, ProjectLessons.Change.Add(dialog.proposal!!.lesson), view.record.id) as ProjectResult.Send
        assertTrue(ProjectLessons.linkSource(root, sent.lessonTrace!!, LessonSource("chat", "message-${input.revision}")))
        return view
    }
    private fun recall(query: String, manual: Boolean): String = ProjectMemorySpace.access(root, "A") { dir ->
        val policy = ProjectLessons.recallPolicy(dir, "A")
        if (manual) MemoryTools.executeMemoryGet(JSONObject().put("keywords", query).toString(), MemoryRepository(dir), policy::excludes, policy::canonical, policy::resolution).output
        else MemoryRepository(dir).loadTaskDailyMemoryFragment(query, excludeDaily = policy::excludes, resolution = policy.resolution(query)).orEmpty()
    }
    private fun change(change: ProjectLessons.Change) = assertTrue(ProjectLessons.change(root, "A", book(), change))
    private fun revoke(id: String) { val r = repo(); assertEquals(MemoryApprovalResult.Applied, r.applyMemoryApproval(r.prepareMemoryChange(MemoryChange.Revoke(id)))) }
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun automaticBudgetIs4096WhileManualKeepsWholeOriginal() = runBlocking {
        val view = bind(body = "多字节".repeat(700))
        val auto = recall("设计思路", false)
        assertTrue(auto, auto.startsWith("Bound memory unavailable:")); assertTrue(auto.toByteArray().size <= 4096)
        assertTrue(view.original in recall("设计思路", true))
    }
    @Test fun recognizedWrappersAndKeywordReferencesNeverDowngrade() = runBlocking {
        val view = bind()
        seed("设计思路 原始方案 DECOY", "2020-01-02.md")
        val requests = listOf("回顾一下设计思路", "设计思路 DECOY", "请帮我设计思路。", "设计思路？")
        for (q in requests) for (manual in listOf(false, true)) assertTrue(q, view.original in recall(q, manual))
        revoke(view.record.id)
        for (q in requests) for (manual in listOf(false, true)) {
            val out = recall(q, manual); assertTrue("$q: $out", out.startsWith("Bound memory unavailable:")); assertFalse("DECOY" in out)
        }
        change(ProjectLessons.Change.Undo)
        for (q in requests) for (manual in listOf(false, true)) assertTrue(recall(q, manual).startsWith("Bound memory unavailable:"))
    }
    @Test fun exactLiteralNamesKeepLeadingQingAndTrailingDot() = runBlocking {
        val first = bind("请假流程")
        val second = bind("方案.", "带点名称完整记录", "2020-01-02.md")
        for (manual in listOf(false, true)) {
            assertTrue(first.original in recall("请假流程", manual))
            assertTrue(second.original in recall("方案.", manual))
        }
        val aliases = LessonBook("A", history = listOf(Lesson(LessonKind.ALIAS, "请假流程", "休假规则"), Lesson(LessonKind.ALIAS, "方案.", "带点名字")))
        assertEquals("休假规则", aliases.aliasFor("请假流程")?.value)
        assertEquals("带点名字", aliases.aliasFor("方案.")?.value)
    }
    @Test fun multipleTopicsAndAmbiguityFailClosedWithoutSubstringIdentity() = runBlocking {
        bind(); bind("工程步骤", "第二记录", "2020-01-02.md")
        for (manual in listOf(false, true)) assertTrue(recall("设计思路 工程步骤", manual).startsWith("Bound memory unavailable:"))
        val saved = book()
        val collision = saved.copy(history = saved.history + saved.history.first().copy(topic = "设计思路"), approvals = saved.approvals + saved.approvals.first()!!.copy(confirmationId = UUID.randomUUID().toString()))
        assertTrue(ProjectRecordBindings.resolve(collision, "设计思路") is ProjectMemoryResolution.Unavailable)
        assertEquals(ProjectMemoryResolution.Unbound, ProjectRecordBindings.resolve(saved, "新设计思路扩展"))
        val tombstoned = saved.withdraw { it == 0 }
        assertTrue(ProjectRecordBindings.resolve(tombstoned, "设计思路 DECOY") is ProjectMemoryResolution.Unavailable)
    }
    @Test fun independentMethodWithdrawalDoesNotSuppressNormalOrBoundFacts() = runBlocking {
        val view = bind(body = "设计思路 远端构建 独立事实记录")
        val feedback = Lesson(LessonKind.OK, "设计思路", "远端构建")
        change(ProjectLessons.Change.Add(feedback)); change(ProjectLessons.Change.Forget(feedback))
        assertFalse(LessonWithdrawalFilter(book()).suppresses(view.original))
        for (manual in listOf(false, true)) assertTrue(view.original in recall("设计思路", manual))
        for (manual in listOf(false, true)) assertTrue(recall("独立事实", manual).contains("独立事实记录"))
        val alias = Lesson(LessonKind.ALIAS, "独立事实", "记录")
        change(ProjectLessons.Change.Add(alias)); change(ProjectLessons.Change.Forget(alias))
        assertTrue(LessonWithdrawalFilter(book()).suppresses("独立事实 记录"))
    }
    @Test fun wrappedKeywordRepeatedAndWithdrawnIntermediateReferencesFailClosed() = runBlocking {
        val view = bind()
        val hop = Lesson(LessonKind.ALIAS, "架构回顾", "设计思路")
        change(ProjectLessons.Change.Add(hop))
        for (manual in listOf(false, true)) assertTrue(view.original in recall("请回顾一下架构回顾 DECOY", manual))
        change(ProjectLessons.Change.Forget(hop))
        seed("架构回顾 DECOY", "2020-01-02.md")
        for (q in listOf("请回顾一下架构回顾 DECOY", "设计思路 设计思路"))
            for (manual in listOf(false, true)) assertTrue(recall(q, manual).startsWith("Bound memory unavailable:"))
        val saved = book()
        val targetIndex = saved.history.indexOfFirst { it.topic == "设计思路" }
        val conflict = saved.copy(history = saved.history + saved.history[targetIndex].copy(value = "未绑定标签"),
            approvals = saved.approvals + LessonApproval(UUID.randomUUID().toString()))
        assertTrue(ProjectRecordBindings.resolve(conflict, "设计思路") is ProjectMemoryResolution.Unavailable)
    }

    @Test fun revokedAuditRetainsRawCorrectionIdentityAndProvenanceAcrossReopen() = runBlocking {
        bind()
        val saved = book()
        val expectedLesson = saved.history.single()
        val expectedApproval = saved.approvals.single()!!
        change(ProjectLessons.Change.Forget(expectedLesson))
        val reopened = book()
        // Reflection keeps this regression runnable against the unmodified pre-repair model.
        val getter = reopened.javaClass.methods.singleOrNull { it.name == "getRevokedBindings" }
        assertNotNull("Revoked binding audit must exist, not just topic/source tombstones", getter)
        val rows = getter!!.invoke(reopened) as List<*>
        assertEquals(1, rows.size)
        val row = rows.single()!!
        assertEquals(expectedLesson, row.javaClass.getMethod("getLesson").invoke(row))
        assertEquals(expectedApproval, row.javaClass.getMethod("getApproval").invoke(row))
        for (room in listOf(false, true)) {
            val bytes = ProjectLessons.encode(reopened, room)
            assertEquals(if (room) "L9" else "L8", java.io.DataInputStream(bytes.inputStream()).readUTF())
            assertEquals(reopened, ProjectLessons.decode(bytes, "A", room))
            val damaged = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
            assertThrows(IllegalStateException::class.java) { ProjectLessons.decode(damaged, "A", room) }
        }
        assertFalse(ProjectLessons.change(root, "A", reopened, ProjectLessons.Change.Undo))
        assertFalse(ProjectLessons.change(root, "A", reopened, ProjectLessons.Change.Add(expectedLesson), expectedApproval))
        assertFalse(ProjectLessons.linkSource(root, expectedApproval.trace!!, expectedApproval.source!!))
        for (manual in listOf(false, true)) assertTrue(recall("设计思路 DECOY", manual).startsWith("Bound memory unavailable:"))
    }

    @Test fun normalizedUnicodeLiteralNamesPersistAndRemainAddressable() = runBlocking {
        // Legal raw names can contract to one code unit or expand beyond 64/256.
        val names = listOf("가", "ﷺ".repeat(4), "ﷺ".repeat(16), "ﷺ".repeat(32),
            "\u037Aa", "\uFE70a", "\uFC5E甲", "\uFC5E\uFC5E")
        for ((index, name) in names.withIndex()) {
            val view = bind(name, "Unicode字面名称原文$index", "2020-01-${10 + index}.md")
            val saved = book()
            for (room in listOf(false, true)) {
                assertEquals(saved, ProjectLessons.decode(ProjectLessons.encode(saved, room), "A", room))
            }
            for (manual in listOf(false, true)) {
                assertTrue(name, view.original in recall(name, manual))
                assertTrue(name, view.original in recall("请回顾一下$name。", manual))
            }
            assertTrue(ProjectRecordBindings.resolve(saved, "x".repeat(257)) is ProjectMemoryResolution.Unavailable)
            val item = saved.history.last()
            change(ProjectLessons.Change.Forget(item))
            val revoked = book()
            for (room in listOf(false, true)) {
                assertEquals(revoked, ProjectLessons.decode(ProjectLessons.encode(revoked, room), "A", room))
            }
            for (manual in listOf(false, true)) {
                assertTrue(recall(name, manual).startsWith("Bound memory unavailable:"))
                assertTrue(recall("请回顾一下$name。", manual).startsWith("Bound memory unavailable:"))
            }
        }
    }

    @Test fun writerRejectsInvalidNormalizedBindingMetadataBeforePersistence() {
        for (bad in listOf("", "x".repeat(1025), "UPPERCASE")) {
            val corrupt = LessonBook("A", bindingTopics = setOf(bad))
            for (room in listOf(false, true)) {
                assertThrows(IllegalStateException::class.java) { ProjectLessons.encode(corrupt, room) }
            }
        }
    }

    @Test fun selectedFileOnlyIsPinnedAndRevocationSurvivesReinsert() = runBlocking {
        seed("无关日志", "2020-01-02.md")
        val view = bind()
        val r = repo()
        assertTrue(r.saveIfUnchanged("2020-01-02.md", r.readFile("2020-01-02.md"), "无关日志仍可编辑"))
        assertFalse(r.saveIfUnchanged(view.record.file, view.original, "不能静默覆盖绑定源"))
        assertEquals(view.record.id, r.listMemoryRecords().single { it.record.file == view.record.file }.record.id)
        assertTrue(r.deleteFile(view.record.file))
        File(r.memoryDirectory(), view.record.file).writeText(view.original)
        assertFalse(r.listMemoryRecords().single { it.record.id == view.record.id }.effective)
        for (manual in listOf(false, true)) assertTrue(recall("设计思路", manual).startsWith("Bound memory unavailable:"))
    }
}

package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.data.repository.MemoryWriteOptions
import com.openminis.app.ui.chat.buildUserPartsJson
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Synthetic data only. Drive the actual composer decision, project store and SQL suffix. */
class CorrectionLinkTest {
    private val root = Files.createTempDirectory("correction-link").toFile()
    private val scope = TurnScope("chat", "A", 9)
    private val text = "你找错了，我说的设计思路是上次那份方案"
    private val future = "以后这个项目就这么找"
    private val topic = Lesson(LessonKind.ALIAS, "设计思路", "上次那份方案")
    private val add = ProjectLessons.Change.Add(topic)
    private val source = LessonSource("chat", "turn")
    private val intent = TurnIntent.advance(null, listOf(TurnInput(text)), "A")!!.copy(binding = StoredTurnIntent.INITIAL)
    private val previous = CommittedTurn("turn", intent, scope, text)
    private var owner: CommittedTurn? = previous
    private var input = ProjectInput(scope, 1, future, false, true, false, false)
    private val user = CorrectionRow("turn", "chat", "user", buildUserPartsJson(text, emptyList(), storedTurnIntent = intent), null)
    private val bot = CorrectionRow("answer", "chat", "assistant", "", null)
    private val tool = CorrectionRow("result", "chat", "user", """[{"type":"toolResult","value":"not a correction"}]""", null)
    private var rows = listOf(user, bot)
    private var calls = 0
    private var onCheck: () -> Unit = {}
    private var project: String? = "project"
    private fun memory() = ProjectMemorySpace.access(root, "A") { MemoryRepository(it) }
    private fun book() = ProjectLessons.read(root, "A")
    private fun seed(n: Int = 1) = File(memory().memoryDirectory(), "2024-01-0$n.md").apply {
        writeText("<!-- 2024-01-0$n 10:00:00 -->\n同名方案，实际内容编号$n。\n\n")
    }
    private val actions = ProjectActions({ root }, { input }, { project },
        bindingRecords = { memory().listMemoryRecords() },
        correctionOwner = { captured -> owner.takeIf { captured == input } },
        correctionLookup = { p, session, id ->
            assertEquals("A", p); assertEquals("chat", session); assertEquals("turn", id)
            calls++
            onCheck()
            rows
        })
    private suspend fun preview() = actions.prepare(input, false)
    private suspend fun dialog() = (preview() as ProjectResult.Show).dialog as ProjectDialog.Lessons
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun originalExampleNeedsExplicitIdentityAndCommitIsLocalWithNoSecondSend() = runBlocking {
        seed(); seed(2)
        val d = dialog()
        assertEquals(2, d.records.size); assertEquals(text, d.correction!!.text)
        assertEquals(LessonProposal(topic, false), d.proposal)
        val target = d.records.single { it.record.file == "2024-01-01.md" }
        assertEquals(ProjectResult.Notice.EXPIRED, actions.once(d))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, add))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, add, target.record.id.take(8)))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d.copy(), add, target.record.id))
        assertTrue(book().history.isEmpty())
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(d, add, target.record.id))
        val after = book(); val receipt = after.approvals.single()!!
        assertEquals(source, receipt.source); assertEquals(d.confirmationId, receipt.confirmationId)
        assertEquals(LessonTrace(scope, false, d.confirmationId), receipt.trace)
        assertEquals(text, receipt.binding!!.correction)
        assertTrue(receipt.binding!!.matches(target))
        assertEquals(ProjectMemoryResolution.Bound(receipt.binding!!), ProjectRecordBindings.resolve(after, "设计思路"))
        assertNull(after.aliasFor("设计思路")); assertTrue(calls >= 2)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, add, target.record.id))
        assertEquals(ProjectResult.Notice.NO_CORRECTION, preview())
        assertTrue(ProjectLessons.read(root, "B").history.isEmpty())
    }

    @Test fun neverAutoPickTheOnlyRecordAndNeverDowngradeWhenNoneAreCurrent() = runBlocking {
        assertEquals(ProjectResult.Notice.NO_RECORD, preview())
        memory().writeMemory("pending document", MemoryWriteOptions(pending = true))
        assertEquals(ProjectResult.Notice.NO_RECORD, preview())
        val f = seed(); val d = dialog(); val id = d.records.single().record.id
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, add))
        f.writeText("different content")
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, add, id))
        assertTrue(book().history.isEmpty())
    }

    @Test fun undoForgetAndClearTombstoneBothTheBindingAndItsOriginalSource() = runBlocking {
        seed()
        for ((i, change) in listOf(ProjectLessons.Change.Undo, ProjectLessons.Change.Forget(topic), ProjectLessons.Change.Clear).withIndex()) {
            val newId = "user-$i"
            owner = previous.copy(rowId = newId)
            rows = listOf(user.copy(messageId = newId), bot)
            val a = ProjectActions({ root }, { input }, { "A" }, bindingRecords = { memory().listMemoryRecords() },
                correctionOwner = { owner }, correctionLookup = { _, _, _ -> rows })
            val d = (a.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
            val target = d.records.single().record.id
            assertEquals(ProjectResult.Notice.LEARNED, a.learn(d, add, target))
            val original = LessonSource("chat", newId)
            val before = book(); val audit = before.approvals.single()!!
            assertEquals(original, audit.source)
            assertTrue(ProjectLessons.change(root, "A", before, change))
            val after = book()
            assertEquals(LessonState.REVOKED, after.state(original))
            assertTrue(ProjectRecordBindings.resolve(after, topic.topic) is ProjectMemoryResolution.Unavailable)
            assertTrue(LessonWithdrawalFilter(after).suppresses("unrelated", original))
            assertTrue(LessonWithdrawalFilter(after).suppresses("设计思路，就是上次那份方案"))
            assertNull(after.aliasFor(topic.topic))
            assertTrue(audit in after.revokedBindings.map { it.approval })
            assertFalse(ProjectLessons.linkSource(root, audit.trace!!, original))
            assertEquals(ProjectResult.Notice.NO_CORRECTION, a.prepare(input, false))
            assertFalse(ProjectLessons.change(root, "A", after, add, audit.copy(confirmationId = UUID.randomUUID().toString())))
        }
    }

    @Test fun rejectReboundCopiedRestoredSyntheticAndInterveningTurns() = runBlocking {
        seed()
        for (turn in listOf(null, previous.copy(semanticSource = null), previous.copy(semanticSource = "继续"),
            previous.copy(scope = scope.copy(sessionId = "other")), previous.copy(scope = scope.copy(projectId = "B")),
            previous.copy(scope = scope.copy(bindingRevision = 12)), previous.copy(intent = intent.copy(binding = null)),
            previous.copy(intent = intent.copy(projectId = "B")), previous.copy(intent = intent.copy(planSource = "plan")))) {
            owner = turn
            assertTrue(preview() is ProjectResult.Notice)
        }
        assertEquals(0, calls)
        owner = previous
        val d = dialog(); owner = previous.copy()
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, add, d.records.single().record.id))
        owner = previous
        rows = listOf(user, bot, tool, bot.copy(messageId = "final"))
        assertTrue(preview() is ProjectResult.Show)
        for (bad in listOf(emptyList(), listOf(bot), listOf(user, user), listOf(user.copy(sessionId = "other")),
            listOf(user.copy(messageId = "old")), listOf(user.copy(role = "assistant")), listOf(user.copy(partsJson = "")),
            listOf(user.copy(epoch = "a".repeat(32))), listOf(user.copy(partsJson = user.partsJson.replace(text, "我说的设计思路是上次那份方案"))),
            listOf(user.copy(partsJson = buildUserPartsJson(text, listOf("""{"type":"mediaRef"}"""), storedTurnIntent = intent))),
            listOf(user, bot, user.copy(messageId = "user2")), listOf(user, tool.copy(partsJson = "[]")),
            listOf(user, tool.copy(partsJson = """[{"type":"toolResult"},{"type":"text"}]""")),
            listOf(user, bot.copy(role = "system")), listOf(user) + List(25) { bot.copy(messageId = "bot$it") })) {
            rows = bad
            assertTrue(preview() is ProjectResult.Notice)
        }
        assertTrue(book().history.isEmpty())
    }

    @Test fun longChineseRetrievalIsNotAnInterveningUserButAMixedRowStillIs() = runBlocking {
        seed()
        val output = "汉".repeat(18000)
        val body = """[{"type":"toolResult","value":{"toolUseId":"r1","name":"file_read","output":"$output","success":true}}]"""
        rows = listOf(user, bot, tool.copy(partsJson = body))
        val d = dialog(); assertEquals(topic, d.proposal!!.lesson)
        rows = listOf(user, bot, tool.copy(partsJson = body.dropLast(1) + """,{"type":"text","value":"新话题"}]"""))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, add, d.records.single().record.id))
        assertTrue(book().history.isEmpty())
    }

    @Test fun directFutureReferenceAlsoRequiresARealRecord() = runBlocking {
        input = input.copy(text = "以后我说设计思路，默认就是上次那份方案")
        assertEquals(ProjectResult.Notice.NO_RECORD, preview())
        seed(); val d = dialog()
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, add))
        assertTrue(book().history.isEmpty())
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(d, add, d.records.single().record.id))
        assertEquals(input.text, book().approvals.single()!!.binding!!.correction)
    }

    @Test fun cancelNewerDraftSwitchesAndFinalLookupRacesAreNotConsent() = runBlocking {
        seed(); val original = input
        suspend fun denied(d: ProjectDialog.Lessons) {
            assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, add, d.records.single().record.id))
            assertTrue(book().history.isEmpty())
        }
        var d = dialog(); actions.dismiss(d); denied(d)
        d = dialog(); dialog(); denied(d)
        for (late in listOf(input.copy(revision = 7), input.copy(text = "以后都这样找"), input.copy(hasAttachments = true),
            input.copy(memoryOn = false), input.copy(scope = scope.copy(bindingRevision = 88)), input.copy(draft = true))) {
            d = dialog(); input = late; denied(d); input = original
        }
        d = dialog(); project = null; denied(d); project = "project"
        d = dialog(); rows = listOf(user, user.copy(messageId = "new")); denied(d); rows = listOf(user)
        d = dialog(); onCheck = { owner = null }; denied(d); owner = previous; onCheck = {}
        d = dialog(); onCheck = { input = original.copy(revision = 20) }; denied(d); input = original; onCheck = {}
        d = dialog(); assertTrue(ProjectLessons.change(root, "A", book(), ProjectLessons.Change.Clear)); denied(d)
    }

    @Test fun previousExplicitCorrectionCanStillBeSentOnceBeforeRequestingABinding() = runBlocking {
        seed()
        val explicit = "我说的设计思路是指双轨方案"
        input = input.copy(text = explicit)
        val first = dialog(); assertNull(first.correction)
        assertEquals(ProjectResult.Send(), actions.once(first)); assertTrue(book().history.isEmpty())
        owner = previous.copy(semanticSource = explicit)
        rows = listOf(user.copy(partsJson = buildUserPartsJson(explicit, emptyList(), storedTurnIntent = intent)))
        input = input.copy(text = "以后都这样找", revision = 4)
        val d = dialog(); assertEquals(explicit, d.correction!!.text)
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(d, ProjectLessons.Change.Add(d.proposal!!.lesson), d.records.single().record.id))
        assertEquals(source, book().approvals.single()!!.source)
    }

    @Test fun productionSqlNeverSkipsAnEditedOrNewerUserRowToFindAnOlderCandidate() {
        java.sql.DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            fun exec(sql: String) = db.createStatement().use { it.executeUpdate(sql) }
            exec("CREATE TABLE projects(id TEXT PRIMARY KEY, archived_at INTEGER, memory_enabled INTEGER)")
            exec("CREATE TABLE sessions(id TEXT PRIMARY KEY, project_id TEXT, parent_session_id TEXT, memory_enabled INTEGER, binding_epoch TEXT)")
            exec("CREATE TABLE messages(id TEXT PRIMARY KEY, session_id TEXT, role TEXT, parts_json TEXT, updated_at INTEGER, error_info TEXT, sort_order INTEGER)")
            exec("INSERT INTO projects VALUES('A',NULL,1)")
            exec("INSERT INTO sessions VALUES('chat','A',NULL,1,NULL)")
            db.prepareStatement("INSERT INTO messages VALUES('turn','chat','user',?,NULL,NULL,1)").use {
                it.setString(1, user.partsJson); it.executeUpdate()
            }
            exec("INSERT INTO messages VALUES('reply','chat','assistant','never read this assistant text',NULL,NULL,2)")
            val check = CorrectionLink.evidence(input, previous)!!
            val lookup: CorrectionLookup = { p, session, id ->
                val sql = CorrectionRow.QUERY.replace(":project", "?").replace(":session", "?").replace(":owner", "?")
                db.prepareStatement(sql).use { query ->
                    query.setString(1, id); query.setString(2, p); query.setString(3, session)
                    query.setString(4, session); query.setString(5, id)
                    query.executeQuery().use { c -> buildList {
                        while (c.next()) add(CorrectionRow(c.getString("messageId"), c.getString("sessionId"), c.getString("role"), c.getString("partsJson"), c.getString("epoch")))
                    } }
                }
            }
            assertEquals("", lookup("A", "chat", "turn").last().partsJson)
            fun toolOutput(text: String) {
                db.prepareStatement("INSERT OR REPLACE INTO messages VALUES('tool','chat','user',?,NULL,NULL,3)").use {
                    it.setString(1, text); it.executeUpdate()
                }
            }
            val long = """[{"type":"toolResult","value":{"output":"${"文".repeat(32_000)}"}}]"""
            toolOutput(long); assertTrue(check.live(lookup))
            toolOutput(long.replace("toolResult", "text")); assertFalse(check.live(lookup))
            toolOutput(long.replace("文", "文文文")); assertFalse(check.live(lookup))
            exec("DELETE FROM messages WHERE id='tool'")
            assertTrue(check.live(lookup))
            for (sql in listOf("UPDATE messages SET updated_at=123 WHERE id='turn'", "UPDATE messages SET error_info='e' WHERE id='turn'",
                "UPDATE projects SET archived_at=22", "UPDATE projects SET memory_enabled=0", "UPDATE sessions SET memory_enabled=0",
                "UPDATE sessions SET project_id='elsewhere'", "UPDATE sessions SET parent_session_id='parent'", "UPDATE sessions SET binding_epoch='old'",
                "DELETE FROM messages WHERE id='turn'", "UPDATE messages SET parts_json='[]' WHERE id='turn'",
                "INSERT INTO messages VALUES('new','chat','user','[]',12,NULL,3)", "INSERT INTO messages VALUES('new','chat','user','[]',NULL,NULL,3)")) {
                exec("SAVEPOINT mutation"); exec(sql); assertFalse(sql, check.live(lookup))
                exec("ROLLBACK TO mutation"); exec("RELEASE mutation"); assertTrue(check.live(lookup))
            }
        }
    }

    @Test fun realComposerOnlyAndExplicitRecordSelectionAreWiredIntoProduction() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val send = vm.substringAfter("internal fun sendMessage(text: String, lessonTrace:")
        assertTrue(send.indexOf("CorrectionLink.requested(trimmed)") in 0 until send.indexOf("enqueuePrompt(text, lessonTrace)"))
        assertTrue(send.indexOf("lastDirectCorrection = saved.turn") > send.indexOf("val saved = appendUserTurn("))
        assertEquals(1, Regex("lastDirectCorrection = saved.turn").findAll(vm).count())
        for (part in listOf("correctionOwner = ::correctionOwner", "correctionLookup = chatRepository.dao::correctionRows",
            "!hasActiveWriters()", "it === committedTurn", "reference == null && plan == null && lessonTrace == null",
            "submittedScope && editingId == null", "saved.turn?.semanticSource == trimmed")) assertTrue(part, part in vm)
        val dialog = ProductionSources.read("ui/chat/LessonsDialog.kt")
        assertTrue("!requiresRecord || selected != null" in dialog)
        assertTrue("learn_correction_source, prior.text" in dialog)
        assertTrue("@Query(com.openminis.app.conversation.CorrectionRow.QUERY)" in ProductionSources.read("data/db/ChatDao.kt"))
    }
}

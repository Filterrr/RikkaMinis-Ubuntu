package com.openminis.app.conversation

import com.openminis.app.conversation.ProjectLessons.Change
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AnalysisOrderTest {
    @get:Rule val folder = TemporaryFolder()
    private val hs = "纠正一下，分析项目时先检查历史版本，再查看源码。"
    private val sa = "纠正一下，分析本项目时，先看源码再定位问题"
    private val am = "纠正一下，分析项目时先判断问题，然后提供最小修改方案"
    private val full = "以后分析项目时，先检查历史版本，再查看源码，再判断问题，最后提供最小修改方案"

    @Test fun correctionsAreNotAliasesOrSuccessVotes() {
        for (text in listOf(hs, sa, am)) {
            assertTrue(text, ProjectActions.intercept(text, false))
            val proposal = checkNotNull(ProjectLessons.parse(text))
            assertEquals("ORDER", proposal.lesson.kind.name)
            assertTrue(proposal.sendCorrection)
            assertFalse(ProjectActions.intercept(text, true))
            assertNull(ProjectReplies.parse(text))
            assertNull(ProjectLessons.parse("/learn order 分析项目 = ${proposal.lesson.value}"))
        }
        for (bad in listOf("例如$hs", "“$sa”", "$sa？", "$sa，再提交", "$hs\n$sa", "不要$am",
            sa.replace("先看", "先别看"), sa.replace("定位问题", "查看源码"), sa.replace("定位问题", "执行脚本"),
            sa.replace("本项目", "其他项目"), "纠正一下，先检查历史版本再查看源码", "分析项目时先看源码再判断问题")) {
            assertNull(bad, ProjectLessons.parse(bad))
        }
    }

    @Test fun novelOrderIsScopedReadOnlyDataNotFreeText() {
        val proposal = checkNotNull(ProjectReplies.parse(full))
        assertTrue(proposal.localOnly)
        assertTrue(proposal.onceText!!.contains("检查历史版本 → 查看源码 → 判断问题 → 提供最小修改方案"))
        val profile = ReplyProfile(mapOf(ReplyKey.RESEARCH to proposal.choice))
        val hint = profile.forTurn("分析本项目", TaskFocus()).hint()!!
        assertTrue(hint, "check version history then inspect source code then assess the problem then suggest a minimal change" in hint)
        assertTrue("not authorization" in hint && "No edits" in hint)
        for (text in listOf("分析项目但不看源码", "分析其他项目", "不要分析项目", "继续", "调研手机", full)) {
            assertNull(text, profile.forTurn(text, TaskFocus()).hint())
        }
        assertNull(profile.forTurn("分析项目", TaskFocus(), false).hint())
        for (bad in listOf(full.replace("判断问题", "看源码"), full.replace("查看源码", "读取密钥"),
            full.replace("查看源码", "提交"), "$full，再推送", full.replace("判断问题", "不要判断问题"),
            full.replace("先检查历史版本", "先给出最小修改方案").replace("最后提供最小修改方案", "最后检查历史版本"))) {
            assertNull(bad, ProjectReplies.parse(bad))
        }
    }

    @Test fun noVoteBeforeApprovalAndLink() = runBlocking {
        val input = ProjectInput(TurnScope("chat", "p", 1), 1, hs, false, true, false, false)
        val actions = ProjectActions({ folder.root }, { input }, { "P" })
        suspend fun open() = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
        val once = open()
        assertEquals(ProjectResult.Send(), actions.once(once))
        assertTrue(ProjectLessons.read(folder.root, "p").history.isEmpty())
        val d = open()
        val item = checkNotNull(d.proposal).lesson
        val change = Change.Add(item)
        val saved = actions.learn(d, change) as ProjectResult.Send
        assertNotNull(saved.lessonTrace)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, change))
        val book = ProjectLessons.read(folder.root, "p")
        assertEquals(listOf(item), book.history)
        assertNull(book.approvals.single()!!.source)
        assertNull(AnalysisSuggestion.extract(book, "p"))
        assertEquals(RecordScore(0, 0), book.count(item))
        assertNull(book.aliasFor("分析项目"))
        assertFalse(ProjectLessons.change(folder.root, "p", book, change))
        assertTrue(ProjectLessons.change(folder.root, "p", book, Change.Undo))
        assertFalse(ProjectLessons.linkSource(folder.root, saved.lessonTrace!!, LessonSource("chat", "r")))
        assertEquals(RankingPolicy.BASELINE, ProjectLessons.read(folder.root, "p").ranking)
    }

    private val sh = "纠正一下，分析项目时先看源码，再看版本历史"
    private val ha = "纠正一下，分析项目时先检查历史版本再判断问题"
    private val ah = "纠正一下，分析项目时先判断问题再看历史版本"
    private fun wire(text: String, project: String = "p", epoch: String = "initial") =
        com.openminis.app.ui.chat.buildUserPartsJson(text, emptyList(), storedTurnIntent =
            StoredTurnIntent(false, projectId = project, binding = epoch))
    private fun id() = UUID.randomUUID().toString()
    private fun sample(texts: List<String> = listOf(hs, sa, am), repeats: Int = 2): Pair<LessonBook, List<OrderSourceRow>> {
        val rows = List(repeats) { chat -> texts.map { OrderSourceRow("chat$chat", id(), wire(it), null) } }.flatten()
        val history = List(repeats) { texts.map { ProjectLessons.parse(it)!!.lesson } }.flatten()
        val approvals = rows.map { row ->
            val uuid = id()
            LessonApproval(uuid, LessonTrace(TurnScope(row.sessionId, "p", 1), false, uuid), LessonSource(row.sessionId, row.messageId))
        }
        return LessonBook("p", id(), history, approvals = approvals) to rows
    }

    @Test fun neverSeenFourStepOrderIsReconstructedInEitherDirection() {
        for ((texts, code) in listOf(listOf(hs, sa, am) to "HSAM", listOf(am, sh, ha) to "SHAM")) {
            val (book, rows) = sample(texts)
            assertTrue(book.history.all { it.value.length == 2 })
            val result = checkNotNull(AnalysisSuggestion.extract(book, "p") { project, ids ->
                assertEquals("p", project)
                assertEquals(rows.map { it.messageId }, ids)
                rows.reversed()
            })
            assertEquals("order1:$code", result.choice.wireName)
            assertEquals(book.version, result.version)
            assertEquals(6, result.approvals)
            assertEquals(2, result.tasks)
            assertTrue(result.fromCorrections)
            assertEquals(result, AnalysisSuggestion.extract(book.copy(history = book.history.reversed(),
                approvals = book.approvals.reversed()), "p") { _, _ -> rows })
            for (policy in RankingPolicy.entries) {
                val ranked = book.copy(ranking = policy)
                assertTrue(ProjectRanking.exactFeedback(ranked, "分析项目").isEmpty())
                assertTrue(ProjectRanking.scores(ranked, "分析项目").isEmpty())
                assertNull(ranked.hint("分析项目", emptySet()))
                assertTrue(ProjectRanking.confirmed(ranked).isEmpty())
                assertNull(ranked.aliasFor("分析项目"))
            }
        }
    }

    @Test fun tiesCyclesReverseVotesOrSingleChatSupportBlockTheWholeOrder() {
        for ((texts, repeats) in listOf(listOf(ha, sa, am) to 2, listOf(hs, sa, ah) to 2,
            listOf(hs, sa, ha, sh) to 2, listOf(hs, sa, am) to 1, listOf(ha) to 2,
            listOf(hs, hs, sa, sa, am, am) to 1)) {
            val (book, rows) = sample(texts, repeats)
            assertNull(texts.toString(), AnalysisSuggestion.extract(book, "p") { _, _ -> rows })
        }
        val (book, rows) = sample()
        val (objection, more) = sample(listOf(ah), 1)
        assertNull(AnalysisSuggestion.extract(book.copy(history = book.history + objection.history,
            approvals = book.approvals + objection.approvals), "p") { _, _ -> rows + more })
        val weaker = book.withdraw { it == 0 }
        assertNull(AnalysisSuggestion.extract(weaker, "p") { _, _ -> rows.drop(1) })
        fun vote(kind: LessonKind, text: String) = book.copy(history = book.history + Lesson(kind, "分析项目 t1", text),
            approvals = book.approvals + LessonApproval(id()))
        assertNull(AnalysisSuggestion.extract(vote(LessonKind.OK, "先看源码再检查历史版本"), "p") { _, _ -> rows })
        assertNull(AnalysisSuggestion.extract(vote(LessonKind.FAIL, "先看历史版本再看源码"), "p") { _, _ -> rows })
        assertEquals(6, AnalysisSuggestion.extract(vote(LessonKind.OK, "先看历史版本再判断问题"), "p") { _, _ -> rows }!!.approvals)
        val method = Lesson(LessonKind.FAIL, "分析项目", "HS")
        val both = book.copy(history = book.history + method, approvals = book.approvals + LessonApproval(id()))
        assertEquals(4, both.active().size)
        assertEquals(RecordScore(0, 1), both.count(method))
        assertFalse(method.sameKey(book.history.first()))
        assertEquals(listOf(method), both.withdraw { both.history[it].kind == LessonKind.ORDER }.history)
    }

    @Test fun unlinkedCancelledCorrectionDoesNotPoisonValidSources() {
        val (book, rows) = sample()
        val (cancelled, _) = sample(listOf(sh), 1)
        val pending = book.copy(history = cancelled.history + book.history,
            approvals = listOf(cancelled.approvals.single()!!.copy(source = null)) + book.approvals)
        val result = AnalysisSuggestion.extract(pending, "p") { _, ids ->
            assertEquals(rows.map { it.messageId }, ids)
            rows
        }
        assertEquals("order1:HSAM", result?.choice?.wireName)
        assertEquals(6, result!!.approvals)
    }

    @Test fun removedChatIsNotCountedAndEqualTotalsAreNotTheSamePreview() {
        val (book, rows) = sample(listOf(sa), 4)
        val first = AnalysisSuggestion.extract(book, "p") { _, _ -> rows.drop(1) }
        val second = AnalysisSuggestion.extract(book, "p") { _, _ -> rows.dropLast(1) }
        assertNotNull(first)
        assertNotNull(second)
        assertEquals(3, first!!.approvals)
        assertEquals(3, first.tasks)
        assertEquals(first.choice, second!!.choice)
        assertNotEquals(first, second)
        assertNull(AnalysisSuggestion.extract(book, "p") { _, _ -> rows.drop(2) })
    }

    @Test fun consistentPartialCorrectionsNeverDisableOrInflateAnIndependentLegacyConsensus() {
        val votes = listOf(1, 1, 2).map { Lesson(LessonKind.OK, "分析项目 t$it", "先看源码再判断问题") }
        fun mixed(text: String, count: Int): AnalysisSuggestion? {
            val (book, rows) = sample(listOf(text), 1)
            return AnalysisSuggestion.extract(book.copy(history = votes.take(count) + book.history,
                approvals = List(count) { LessonApproval(id()) } + book.approvals), "p") { _, _ -> rows }
        }
        val result = mixed(sa, 3)
        assertEquals(ReplyChoice.SOURCE_ASSESS, result?.choice)
        assertEquals(3, result!!.approvals)
        assertEquals(2, result.tasks)
        assertFalse(result.fromCorrections)
        assertNull(mixed(sa, 2))
        assertNull(mixed("纠正一下，分析项目时先判断问题再看源码", 3))
        assertNull(mixed(ha, 3))
    }

    @Test fun staleForeignMalformedDuplicatedOrMissingRowsNeverSupplyEvidence() {
        val (book, rows) = sample(repeats = 2)
        fun denied(b: LessonBook = book, r: List<OrderSourceRow> = rows) =
            assertNull(AnalysisSuggestion.extract(b, "p") { _, _ -> r })
        val first = rows.first()
        val a = book.approvals.first()!!
        val trace = a.trace!!
        val other = book.approvals.last()!!
        assertNull(AnalysisSuggestion.extract(book, "p"))
        assertNull(AnalysisSuggestion.extract(book, "other") { _, _ -> error("foreign read") })
        denied(r = rows.drop(1))
        // A lost row may reduce support below threshold but cannot erase another valid quorum.
        val (extraBook, extraRows) = sample(repeats = 3)
        val otherChats = AnalysisSuggestion.extract(extraBook, "p") { _, _ -> extraRows.drop(3) }
        assertEquals(6, otherChats!!.approvals)
        assertEquals(2, otherChats.tasks)
        val rebound = AnalysisSuggestion.extract(extraBook, "p") { _, _ ->
            extraRows.map { if (it.sessionId == "chat0") it.copy(epoch = "a".repeat(32)) else it }
        }
        assertEquals(otherChats, rebound)
        denied(r = rows.drop(1) + rows.last())
        denied(book.copy(withdrawn = setOf(book.history.first())))
        denied(book.copy(revokedIds = setOf(a.confirmationId)))
        denied(book.copy(revokedSources = setOf(a.source!!)))
        for (bad in listOf(null, other, a.copy(trace = null), a.copy(confirmationId = other.confirmationId),
            a.copy(source = null), a.copy(source = other.source), a.copy(trace = trace.copy(origin = trace.origin.copy(projectId = "other"))),
            a.copy(trace = trace.copy(confirmationId = id())), a.copy(trace = trace.copy(draft = true)),
            a.copy(confirmationId = UUID.nameUUIDFromBytes(byteArrayOf(4)).toString()))) {
            denied(book.copy(approvals = listOf(bad) + book.approvals.drop(1)))
        }
        for (bad in listOf(first.copy(sessionId = "other"), first.copy(messageId = "other"), first.copy(epoch = "f".repeat(32)),
            first.copy(partsJson = wire(hs, "other")), first.copy(partsJson = wire(sa)), first.copy(partsJson = "[]"),
            first.copy(partsJson = wire("$hs\n\n$sa")), first.copy(partsJson = wire(hs).replace("\"text\"", "\"toolResult\"")),
            first.copy(partsJson = wire(hs).replaceFirst("[{", "[{\"type\":\"image\"},{")),
            first.copy(partsJson = wire(hs, epoch = "bad")), first.copy(partsJson = wire(hs).replace("localTurnIntentV1", "unknown")))) {
            denied(r = listOf(bad) + rows.drop(1))
        }
    }

    @Test fun sqlOnlySelectsTheExactLiveRowsAndVerifiesCurrentBinding() {
        val (book, rows) = sample()
        java.sql.DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            fun update(stmt: String) = db.createStatement().use { it.executeUpdate(stmt) }
            update("CREATE TABLE sessions(id TEXT PRIMARY KEY,project_id TEXT,parent_session_id TEXT,memory_enabled INTEGER,binding_epoch TEXT)")
            update("CREATE TABLE messages(id TEXT PRIMARY KEY,session_id TEXT,role TEXT,parts_json TEXT,updated_at INTEGER)")
            update("INSERT INTO sessions VALUES('chat0','p',NULL,1,NULL), ('chat1','p',NULL,1,NULL)")
            db.prepareStatement("INSERT INTO messages VALUES(?,?,'user',?,NULL)").use { insert ->
                for (row in rows + rows.first().copy(messageId = "unrelated")) {
                    insert.setString(1, row.messageId); insert.setString(2, row.sessionId); insert.setString(3, row.partsJson)
                    insert.executeUpdate()
                }
            }
            val lookup: OrderLookup = { project, ids ->
                val sql = OrderSourceRow.QUERY.replace(":project", "?").replace(":ids", ids.joinToString(",") { "?" })
                db.prepareStatement(sql).use { query ->
                    query.setString(1, project)
                    ids.forEachIndexed { i, id -> query.setString(i + 2, id) }
                    query.executeQuery().use { cursor -> buildList {
                        while (cursor.next()) add(OrderSourceRow(cursor.getString("sessionId"), cursor.getString("messageId"),
                            cursor.getString("partsJson"), cursor.getString("epoch")))
                    } }
                }
            }
            val source = rows.first().messageId
            fun extract() = AnalysisSuggestion.extract(book, "p", lookup)
            assertEquals("order1:HSAM", extract()!!.choice.wireName)
            for (change in listOf("UPDATE sessions SET memory_enabled=0", "UPDATE sessions SET parent_session_id='parent'",
                "UPDATE sessions SET project_id='q'", "UPDATE sessions SET binding_epoch='${"a".repeat(32)}'",
                "UPDATE messages SET role='assistant' WHERE id='$source'", "UPDATE messages SET updated_at=123 WHERE id='$source'",
                "UPDATE messages SET parts_json='[]' WHERE id='$source'", "DELETE FROM messages WHERE id='$source'")) {
                update("SAVEPOINT mutation")
                update(change)
                assertNull(change, extract())
                update("ROLLBACK TO mutation"); update("RELEASE mutation")
                assertNotNull(extract())
            }
        }
    }

    @Test fun boundedWireFormatsHaveCanonicalBytesAndRefuseUnsafeOrDuplicateCodes() {
        val (book, _) = sample()
        for (room in listOf(true, false)) {
            val bytes = ProjectLessons.encode(book, room)
            assertEquals(if (room) "L11" else "L10", java.io.DataInputStream(bytes.inputStream()).readUTF())
            assertEquals(book, ProjectLessons.decode(bytes, "p", room))
            assertThrows(IllegalStateException::class.java) { ProjectLessons.decode(bytes, "q", room) }
            val withdrawn = book.withdraw { true }
            assertEquals(withdrawn, ProjectLessons.decode(ProjectLessons.encode(withdrawn, room), "p", room))
        }
        for (name in listOf("order1:HSA", "order1:HS", "order1:HSAMM", "order1:HSAA", "order1:SM", "order1:MA",
            "order2:HSAM", "order1:hsaM", "order1:HSA|M", "order1:HSAM ", "order1:run", "order1:HSAX")) {
            assertThrows(IllegalStateException::class.java) { readReplyValue(name) }
        }
        for (choice in ReplyChoice.entries) assertEquals(choice, readReplyValue(choice.name))
        val order = checkNotNull(ProjectReplies.parse(full)).choice
        val root = folder.root
        assertTrue(ProjectReplies.update(root, "p", ReplyProfile(), ReplyKey.FORMAT, ReplyChoice.TABLE))
        assertTrue(ProjectReplies.update(root, "p", ProjectReplies.read(root, "p"), ReplyKey.RESEARCH, order))
        val file = root.resolve("project-replies-p.v1")
        assertTrue(file.readText().startsWith("R4|")); assertTrue(file.length() < 128)
        val profile = ProjectReplies.read(root, "p")
        assertEquals(mapOf(ReplyKey.RESEARCH to order, ReplyKey.FORMAT to ReplyChoice.TABLE), profile.values)
        assertTrue(ProjectReplies.update(root, "p", profile, ReplyKey.RESEARCH, null))
        assertTrue(file.readText().startsWith("R1|"))
        assertTrue(ProjectReplies.read(root, "q").values.isEmpty())
    }

    @Test fun all4096DirectedGraphsAgreeWithAnIndependentPermutationOracle() {
        fun permutations(steps: List<AnalysisStep>): List<List<AnalysisStep>> =
            if (steps.size < 2) listOf(steps) else steps.flatMap { first -> permutations(steps - first).map { listOf(first) + it } }
        val nodes = AnalysisStep.entries.toList()
        val edges = nodes.flatMap { first -> (nodes - first).map { second -> listOf(first, second) } }
        val answers = mutableMapOf<Set<AnalysisStep>, List<List<AnalysisStep>>>()
        for (mask in 0 until (1 shl edges.size)) {
            val active = edges.filterIndexed { index, _ -> (mask and (1 shl index)) != 0 }
            val used = active.flatten().toSet()
            val expected = if (active.size < 2) null else answers.getOrPut(used) { permutations(used.toList()) }
                .singleOrNull { order -> active.all { (first, second) -> order.indexOf(first) < order.indexOf(second) } }
            val input = active.flatMap { listOf("first" to it, "second" to it) }
            assertEquals("edges=$active", expected, AnalysisOrderMiner.unique(input))
        }
    }
}

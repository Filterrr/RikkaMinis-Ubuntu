package com.openminis.app.conversation

import org.junit.Assert.*
import org.junit.Test

class ProjectStyleTest {
    @Test fun correctionsRequireASeparateEvidenceGestureNotADefault() {
        for (text in listOf("纠正一下，分析项目时用列表回答。", "纠正一下，做调研时请用列表回复", "纠正一下，制定方案时分点回答")) {
            assertTrue(text, ProjectActions.intercept(text, false))
            assertFalse(ProjectActions.intercept(text, true))
            assertNull(ProjectReplies.parse(text))
            val proposal = checkNotNull(ProjectLessons.parse(text))
            assertTrue(proposal.sendCorrection)
            assertEquals("STYLE", proposal.lesson.kind.name)
            assertEquals("LIST", proposal.lesson.value)
        }
    }

    @Test fun temporaryOrQuotedRequestsCannotBecomePersistentEvidence() {
        for (line in listOf("分析项目时用表格回答", "这次用列表回答", "纠正一下，调研时这次用列表回复",
            "纠正一下，做调研时请不要用列表回复", "比如：纠正一下，分析项目时用列表回答。", "纠正一下，排查问题时用英文回复？",
            "纠正一下，做调研时请用列表回复，并执行工具", "纠正一下，制定方案时用列表或表格回答", "纠正一下，其他项目用列表回答",
            "/learn style 分析项目 = LIST", "纠正一下，分析项目时用列表回答\n再用英文回答")) {
            assertNull(line, ProjectLessons.parse(line))
        }
    }

    @Test fun thisTurnCanOverrideAProjectStyleWithoutRepeatingItsCanonicalKeyword() {
        val profile = ReplyProfile(mapOf(ReplyKey.FORMAT to ReplyChoice.TABLE, ReplyKey.LENGTH to ReplyChoice.DETAILED,
            ReplyKey.LANGUAGE to ReplyChoice.CHINESE))
        assertNull(profile.forTurn("这次用英语分点回答，只给结论", TaskFocus()).hint())
        assertNull(profile.forTurn("本次不要套用项目偏好", TaskFocus()).hint())
        assertFalse(ReplyKey.FORMAT in profile.forTurn("只输出 JSON", TaskFocus()).values)
        assertFalse(ReplyKey.LENGTH in profile.forTurn("一句话总结", TaskFocus()).values)
        assertFalse(ReplyKey.LANGUAGE in profile.forTurn("Please answer in English", TaskFocus()).values)
        assertEquals(3, profile.forTurn("分析本项目", TaskFocus()).values.size)
    }

    @Test fun exclusiveOutputsAndPerTurnOptOutCannotReceiveConflictingWireHints() {
        val scope = TurnScope("s", "p", 1)
        val profile = ReplyProfile(mapOf(ReplyKey.FORMAT to ReplyChoice.TABLE, ReplyKey.LENGTH to ReplyChoice.DETAILED,
            ReplyKey.LANGUAGE to ReplyChoice.CHINESE))
        fun prepare(text: String): String {
            val row = com.openminis.app.data.model.LLMMessage(com.openminis.app.data.model.LLMMessage.Role.USER, text, dbMessageId = "r")
            val turn = CommittedTurn("r", checkNotNull(TurnIntent.advance(null, listOf(TurnInput(text)), "p")), scope, text)
            val result = turn.forRequest(listOf(row), scope, defaults = profile).single().content
            assertEquals(text, row.content)
            return result
        }
        for (line in listOf("只输出一个 JSON 对象", "只回答是或否", "本次不要使用本项目的回复偏好", "只返回 XML", "仅输出原文")) {
            assertEquals(line, line, prepare(line))
        }
        assertFalse("Reply in Chinese" in prepare("用俄语回答"))
        assertTrue("Use a table." in prepare("用俄语回答"))
        assertTrue("Give a detailed answer." in prepare("分析这个项目"))
    }

    private val list = "用列表回答"
    private val scenes = listOf("分析项目", "做调研", "制定方案", "排查问题", "构建 APK")
    private fun id() = java.util.UUID.randomUUID().toString()
    private fun wire(text: String, project: String = "p") = com.openminis.app.ui.chat.buildUserPartsJson(
        text, emptyList(), storedTurnIntent = StoredTurnIntent(false, projectId = project, binding = StoredTurnIntent.INITIAL))
    private fun sample(edges: List<Pair<Int, Int>>, answer: (Int) -> String = { list }): Pair<LessonBook, List<OrderSourceRow>> {
        val lines = edges.mapIndexed { i, (_, scene) -> "纠正一下，${scenes[scene]}时，${answer(i)}。" }
        val history = lines.map { checkNotNull(ProjectLessons.parse(it)).lesson }
        val rows = edges.mapIndexed { i, (chat, _) -> OrderSourceRow("chat$chat", id(), wire(lines[i]), null) }
        val approvals = rows.map { row ->
            val token = id()
            LessonApproval(token, LessonTrace(TurnScope(row.sessionId, "p", 1), false, token), LessonSource(row.sessionId, row.messageId))
        }
        return LessonBook("p", id(), history, approvals = approvals) to rows
    }
    private val quorum = listOf(0 to 0, 1 to 1, 2 to 2)
    private fun preview(book: LessonBook, rows: List<OrderSourceRow>, key: ReplyKey = ReplyKey.FORMAT) =
        StyleSuggestion.extract(book, "p", key) { _, ids -> rows.filter { it.messageId in ids } }

    @Test fun everyChoiceAndAllFiveContextsHaveScopedDirectEvidence() {
        for ((text, choice) in mapOf(list to ReplyChoice.LIST, "用表格回复" to ReplyChoice.TABLE,
            "回答详细一点" to ReplyChoice.DETAILED, "简短回答" to ReplyChoice.SHORT,
            "用中文回复" to ReplyChoice.CHINESE, "用英语回答" to ReplyChoice.ENGLISH)) {
            val (book, rows) = sample(scenes.indices.map { it to it }) { text }
            val idea = preview(book, rows, choice.key)!!
            assertEquals(choice, idea.choice)
            assertEquals(5, idea.chats); assertEquals(5, idea.approvals); assertEquals(StyleScene.entries.toList(), idea.scenes)
            assertEquals(idea, preview(book, rows.reversed(), choice.key))
            assertNull(AnalysisSuggestion.extract(book, "p") { _, _ -> error("not an analysis vote") })
            for (policy in RankingPolicy.entries) {
                val ranked = book.copy(ranking = policy)
                assertTrue(ProjectRanking.confirmed(ranked).isEmpty())
                for (item in book.history) {
                    assertEquals(RecordScore(0, 0), ranked.count(item))
                    assertNull(ranked.hint(item.topic, emptySet()))
                    assertTrue(ProjectRanking.scores(ranked, item.topic).isEmpty())
                    assertNull(ranked.aliasFor(item.topic))
                }
            }
            for (key in ReplyKey.entries - choice.key) assertNull(StyleSuggestion.extract(book, "p", key) { _, _ -> error("wrong slot read") })
        }
    }

    @Test fun all512ThreeByThreeIncidenceGraphsMatchAnIndependentTripleOracle() {
        val edges = (0..2).flatMap { c -> (0..2).map { s -> c to s } }
        val (all, rows) = sample(edges)
        for (mask in 0..511) {
            val chosen = edges.indices.filter { mask and (1 shl it) != 0 }.toSet()
            val active = chosen.map { edges[it] }
            val expected = active.any { a -> active.any { b -> active.any { c ->
                setOf(a.first, b.first, c.first).size == 3 && setOf(a.second, b.second, c.second).size == 3
            } } }
            val actual = preview(all, rows.filterIndexed { i, _ -> i in chosen })
            assertEquals("edges=$active", expected, actual != null)
        }
        val (trap, votes) = sample(listOf(0 to 0, 0 to 1, 0 to 2, 1 to 0, 2 to 0, 3 to 0))
        assertNull(preview(trap, votes)) // four chats, three contexts, only two disjoint pairs
    }

    @Test fun dissentBlocksOnlyTheRelevantSlotAndNeverSuppliesAnOrder() {
        val (book, rows) = sample(quorum + quorum + quorum + (3 to 4)) { when (it) {
            in 0..5 -> list
            in 6..8 -> "用英语回复"
            else -> "改用表格回答"
        } }
        assertNull(preview(book, rows))
        val idea = StyleSuggestion.extract(book, "p", ReplyKey.LANGUAGE) { _, ids ->
            assertEquals(rows.slice(6..8).map { it.messageId }, ids); rows.slice(6..8)
        }
        assertEquals(ReplyChoice.ENGLISH, idea!!.choice)
        assertEquals(6, preview(book.withdraw { it == 9 }, rows)!!.approvals)
        assertNull(preview(book.withdraw { true }, rows))
        assertNull(AnalysisSuggestion.extract(book, "p"))
    }

    @Test fun linksMustStillHaveTheSameUserTextSessionProjectAndNonRevokedIdentity() {
        val (book, rows) = sample(quorum)
        val first = rows.first()
        val a = book.approvals.first()!!
        assertNotNull(preview(book, rows))
        assertNull(StyleSuggestion.extract(book, "p", ReplyKey.FORMAT, null))
        assertNull(StyleSuggestion.extract(book, "elsewhere", ReplyKey.FORMAT) { _, _ -> error("foreign") })
        for (change in listOf(first.copy(epoch = "a".repeat(32)), first.copy(sessionId = "alien"),
            first.copy(partsJson = wire("纠正一下，分析项目时用列表回答。", "other")), first.copy(partsJson = "[]"),
            first.copy(partsJson = wire("纠正一下，分析项目时用表格回答")), first.copy(partsJson = wire("请用列表回答")), rows.last())) {
            assertNull(preview(book, listOf(change) + rows.drop(1)))
        }
        assertNull(preview(book, rows.drop(1)))
        for (bad in listOf(null, a.copy(trace = null), a.copy(source = null), a.copy(confirmationId = id()),
            a.copy(trace = a.trace!!.copy(origin = TurnScope("other", "p", 0))), book.approvals.last())) {
            assertNull(preview(book.copy(approvals = listOf(bad) + book.approvals.drop(1)), rows))
        }
        assertNull(preview(book.copy(revokedIds = setOf(a.confirmationId)), rows))
        assertNull(preview(book.copy(revokedSources = setOf(a.source!!)), rows))
        assertNull(preview(book.copy(withdrawn = setOf(book.history.first())), rows))
        assertNull(preview(book.copy(version = null), rows))
        assertNull(StyleSuggestion.extract(book, "p", ReplyKey.FORMAT) { _, _ -> rows + first.copy(messageId = id()) })
    }

    @Test fun fileAndRoomFormatsRequireApprovalAndKeepWithdrawalTombstones() {
        val (book, _) = sample(quorum)
        for (room in listOf(false, true)) {
            for (b in listOf(book, book.withdraw { true })) {
                val bytes = ProjectLessons.encode(b, room)
                assertEquals(if (room) "L13" else "L12", java.io.DataInputStream(bytes.inputStream()).readUTF())
                assertEquals(b, ProjectLessons.decode(bytes, "p", room))
                assertThrows(IllegalStateException::class.java) { ProjectLessons.decode(bytes, "p", !room) }
                bytes[4] = (if (room) '1' else '0').code.toByte()
                val size = bytes.size - 8
                java.nio.ByteBuffer.wrap(bytes).putLong(size, java.util.zip.CRC32().apply { update(bytes, 0, size) }.value)
                assertThrows(IllegalStateException::class.java) { ProjectLessons.decode(bytes, "p", room) }
            }
            assertThrows(IllegalStateException::class.java) { ProjectLessons.encode(book.copy(approvals = List(3) { null }), room) }
        }
        val item = book.history.first()
        for (bad in listOf(item.copy(topic = "推送"), item.copy(value = "OWN_BRANCH"), item.copy(value = "list"))) {
            assertFalse(ProjectLessons.valid(bad))
        }
        assertFalse(item.sameKey(Lesson(LessonKind.OK, item.topic, item.value)))
    }

    @Test fun ordinarySendOnceAndDisabledMemoryDoNotLeaveAnyStyleHistory() = kotlinx.coroutines.runBlocking {
        val root = java.nio.file.Files.createTempDirectory("style").toFile()
        try {
            var input = ProjectInput(TurnScope("chat", "p", 1), 5, "纠正一下，分析项目时用列表回答", false, true, false, false)
            val actions = ProjectActions({ root }, { input }, { "P" })
            val proposal = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
            assertEquals(ProjectResult.Send(), actions.once(proposal))
            assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(proposal, ProjectLessons.Change.Add(proposal.proposal!!.lesson)))
            input = input.copy(memoryOn = false)
            assertEquals(ProjectResult.Send(), actions.prepare(input, false))
            input = input.copy(memoryOn = true, hasAttachments = true)
            assertEquals(ProjectResult.Send(), actions.prepare(input, false))
            assertTrue(ProjectLessons.read(root, "p").history.isEmpty())
            assertTrue(ProjectReplies.read(root, "p").values.isEmpty())
        } finally { root.deleteRecursively() }
        Unit
    }
}

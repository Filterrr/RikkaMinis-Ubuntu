package com.openminis.app.conversation

import com.openminis.app.conversation.ProjectResult.Notice.*
import com.openminis.app.conversation.ReplyChoice.*
import com.openminis.app.conversation.ReplyKey.RESEARCH
import com.openminis.app.data.model.LLMMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectAnalysisWorkflowTest {
    @get:Rule val folder = TemporaryFolder()
    private val example = "以后分析项目时，先检查历史版本，再判断问题，最后提供最小修改方案"
    private val scope = TurnScope("chat", "p", 2)
    private var input = ProjectInput(scope, 1, example, false, true, false, false)
    private val books = mutableMapOf<String, PreferenceBook>()
    private val store = object : ReplyStorage {
        override fun snapshot(projectId: String, legacy: () -> PreferenceBook,
                              update: (PreferenceBook) -> PreferenceBook?): PreferenceBook {
            val current = books[projectId] ?: legacy()
            books[projectId] = update(current) ?: current
            return current
        }
    }
    private val actions = ProjectActions({ folder.root }, { input }, { "project" }, replyStorage = store)
    private suspend fun show() = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Preferences
    private fun profile() = ProjectReplies.read(folder.root, "p", store)

    @Test fun explicitSuggestionsNeedConsensusAndDoNotTreatRetriesOrDuplicateSourcesAsEvidence() {
        fun vote(id: Int, label: String) = Lesson(LessonKind.OK, "分析项目 t$id", label)
        val first = "先检查历史版本再判断问题最后提供最小修改方案"
        val equivalent = "先看版本历史然后定位问题最后给出最小改动方案"
        val votes = listOf(vote(1, first), vote(1, equivalent), vote(2, first))
        fun approval() = LessonApproval(java.util.UUID.randomUUID().toString())
        val book = LessonBook("p", version = "v1", history = votes, approvals = votes.indices.map { approval() })
        assertEquals(AnalysisSuggestion(HISTORY_ASSESS_MINIMAL, "v1", 3, 2), AnalysisSuggestion.extract(book, "p"))
        assertNull(AnalysisSuggestion.extract(book, "other"))
        assertNull(AnalysisSuggestion.extract(book.copy(approvals = List(3) { book.approvals.first() }), "p"))
        assertNull(AnalysisSuggestion.extract(book.copy(revokedIds = setOf(book.approvals.first()!!.confirmationId)), "p"))
        val imported = LessonApproval(java.util.UUID.nameUUIDFromBytes("legacy".toByteArray()).toString())
        assertNull(AnalysisSuggestion.extract(book.copy(approvals = listOf(imported) + book.approvals.drop(1)), "p"))
        val duplicate = LessonSource("s", "r")
        assertNull(AnalysisSuggestion.extract(book.copy(approvals = book.approvals.map { it!!.copy(source = duplicate) }), "p"))
        assertNull(AnalysisSuggestion.extract(book.copy(history = List(3) { votes.first() }), "p"))
        for (bad in listOf(votes.first().copy(kind = LessonKind.FAIL),
            Lesson(LessonKind.FAIL, "分析项目", first), Lesson(LessonKind.FAIL, "分析项目 Ｔ１", first), vote(1, "先查看源码再分析问题"), vote(1, "先提交再推送"))) {
            assertNull(AnalysisSuggestion.extract(book.copy(history = votes + bad, approvals = book.approvals + approval()), "p"))
        }
    }

    @Test fun composesOnlyAllowedSequencesInDeclaredOrder() {
        val variants = mapOf(
            "先检查历史版本，再判断问题" to HISTORY_ASSESS,
            "先查看源码再定位问题" to SOURCE_ASSESS,
            "先查看版本历史，然后检查源代码" to HISTORY_SOURCE,
            "先看源码，再核对版本记录" to SOURCE_HISTORY,
            "先检查历史版本，再判断问题，最后提供最小修改方案" to HISTORY_ASSESS_MINIMAL,
            "先查看源码再分析问题最后给出最小改动方案" to SOURCE_ASSESS_MINIMAL,
            "先检查历史版本，再查看源码，最后判断问题" to HISTORY_SOURCE_ASSESS,
            "先查看源码, 再检查历史版本, 最后判断问题" to SOURCE_HISTORY_ASSESS,
        )
        val tokens = mapOf("HISTORY" to "check version history", "SOURCE" to "inspect source code",
            "ASSESS" to "assess the problem", "MINIMAL" to "suggest a minimal change")
        for ((steps, choice) in variants) {
            val candidate = ProjectReplies.parse("在本项目中，今后分析当前项目的时候，$steps。")
            assertEquals(steps, ReplyProposal(choice, true), candidate)
            assertEquals(choice, ReplyChoice.valueOf(choice.name))
            val profile = ReplyProfile(mapOf(RESEARCH to choice))
            val hint = profile.forTurn("请帮我分析一下这个项目", TaskFocus()).hint()!!
            assertTrue(hint, choice.name.split('_').joinToString(" then ") { tokens.getValue(it) } in hint)
            assertTrue("not authorization" in hint && "No edits" in hint && "already authorized" in hint)
        }
    }

    @Test fun wholeUtteranceOnlyNoMixedTasksNegationOrSideEffects() {
        for (text in listOf("例如$example", "“$example”", "如果$example", "请实现：$example", "$example？",
            "$example，自动提交", "$example\n以后用列表", "$example 并执行命令", "`$example`",
            example.replace("先", "先不要"), example.replace("再判断问题", "再删除文件"),
            example.replace("以后", "这次"), example.replace("以后", ""), example.replace("历史版本", "聊天记录"),
            example.replace("判断问题", "检查历史版本"), example.replace("判断问题", "读取密钥"),
            example.replace("判断问题", "推送到main"), example.replace("判断问题", "修改源码"),
            "以后分析项目时先查看源码，再检查历史版本，最后判断问题，最后修改代码")) {
            assertNull(text, ProjectReplies.parse(text))
            assertFalse(text, ProjectActions.intercept(text, false))
        }
        assertFalse(ProjectActions.intercept(example, true))
    }

    @Test fun onceIsPreviewedAndConsumedWithoutSavingOrReplaying() = runBlocking {
        val d = show()
        val preview = d.proposal!!.onceText!!
        assertTrue(preview.startsWith("仅本次只读分析当前项目：检查历史版本 → 判断问题 → 提供最小修改方案"))
        assertFalse("以后" in preview)
        val before = profile()
        assertEquals(EXPIRED, actions.sendOnce(d.copy()))
        assertEquals(ProjectResult.Send(), actions.sendOnce(d))
        assertEquals(EXPIRED, actions.sendOnce(d))
        assertEquals(EXPIRED, actions.apply(d))
        assertEquals(before, profile())
        val pending = show()
        input = input.copy(revision = 2)
        assertEquals(EXPIRED, actions.sendOnce(pending))
        input = input.copy(memoryOn = false)
        assertEquals(UNAVAILABLE, actions.prepare(input, false))
        input = input.copy(memoryOn = true, scope = scope.copy(projectId = null))
        assertEquals(UNAVAILABLE, actions.prepare(input, false))
    }

    @Test fun explicitReplacementLocalApprovalIsolationAndRemoval() = runBlocking {
        input = input.copy(text = "以后调研时先核对一手来源")
        assertEquals(SAVED, actions.apply(show()))
        input = input.copy(text = example)
        val candidate = show()
        assertEquals(PRIMARY_SOURCES, candidate.profile.values[RESEARCH])
        actions.dismiss(candidate)
        assertEquals(EXPIRED, actions.apply(candidate))
        assertEquals(PRIMARY_SOURCES, profile().values[RESEARCH])
        val confirmed = show()
        assertEquals(SAVED, actions.apply(confirmed))
        assertEquals(EXPIRED, actions.apply(confirmed))
        assertEquals(confirmed.confirmationId, profile().provenance.getValue(RESEARCH).approval!!.confirmationId)
        assertEquals(HISTORY_ASSESS_MINIMAL, profile().values[RESEARCH])
        assertTrue(ProjectReplies.read(folder.root, "other", store).values.isEmpty())
        input = input.copy(text = "/prefs")
        val manage = show()
        assertNull(manage.proposal)
        assertEquals(profile(), manage.profile)
        assertEquals(REMOVED, actions.apply(manage, RESEARCH))
        assertTrue(profile().values.isEmpty())
        assertEquals(PreferenceAction.REMOVE, books.getValue("p").events.last().action)
    }

    @Test fun onlyBoundDirectUserRequestCopyGetsData() {
        val profile = ReplyProfile(mapOf(RESEARCH to HISTORY_ASSESS_MINIMAL))
        val turn = CommittedTurn("r", StoredTurnIntent(false, projectId = "p"), scope)
        val basic = LLMMessage(LLMMessage.Role.USER, "分析项目", dbMessageId = "r")
        val rows = listOf(LLMMessage(LLMMessage.Role.ASSISTANT, "prior answer"), basic)
        val result = turn.forRequest(rows, scope, profile)
        assertSame(rows.first(), result.first())
        assertTrue("check version history" in result.last().content)
        assertEquals("分析项目", rows.last().content)
        assertSame(rows, turn.forRequest(rows, scope.copy(projectId = "q"), profile))
        assertNull(profile.forTurn("分析项目", TaskFocus(), false).hint())
        assertNull(ReplyProfile(mapOf(RESEARCH to PRIMARY_SOURCES)).forTurn("分析项目", TaskFocus()).hint())
        for (text in listOf(example, "继续", "调研新能源", "分析股票", "分析项目但不查历史版本", "分析其他项目",
            "假设分析项目", "不要分析项目", "只分析项目", "分析项目并修改文件", "分析项目吗", "`分析项目`")) {
            val other = listOf(basic.copy(content = text))
            assertSame(text, other, turn.forRequest(other, scope, profile))
        }
    }
}

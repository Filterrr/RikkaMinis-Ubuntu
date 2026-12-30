package com.openminis.app.conversation

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProjectCorrectionGrammarTest {
    private val root = Files.createTempDirectory("correction-grammar-dev").toFile()
    private val scope = TurnScope("chat", "A", 3)
    private val sentence = "我说的校稿不是指排版校对，而是指事实核查。"
    private var input = ProjectInput(scope, 1, sentence, false, true, false, false)
    private val actions = ProjectActions({ root }, { input }, { it.scope.projectId })
    private val alias = Lesson(LessonKind.ALIAS, "校稿", "事实核查")
    private fun read(id: String = "A") = ProjectLessons.read(root, id)
    private suspend fun dialog() = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun completeContrastAndPrefacedCorrectionGiveSameExplicitEnds() {
        for (text in listOf(sentence, "纠正一下，我说的校稿是指事实核查", "纠正一下, 我说的校稿指的是事实核查")) {
            val proposal = ProjectLessons.parse(text)!!
            assertEquals(alias, proposal.lesson); assertTrue(proposal.sendCorrection)
            assertTrue(ProjectActions.intercept(text, false))
        }
    }

    @Test fun confirmOnceUsesExistingSourceLinkAndUndoWithoutSavingRejectedMeaning() = runBlocking {
        val d = dialog()
        assertEquals(alias, d.proposal!!.lesson); assertTrue(read().history.isEmpty())
        val send = actions.learn(d, ProjectLessons.Change.Add(alias)) as ProjectResult.Send
        assertTrue(send.learned); assertEquals(d.confirmationId, send.lessonTrace!!.confirmationId)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, ProjectLessons.Change.Add(alias)))
        assertEquals(listOf(alias), read().history)
        assertNull(read().aliasFor("排版校对")); assertEquals(alias, read().aliasFor("校稿"))
        assertNull(read("B").aliasFor("校稿"))
        val source = LessonSource(scope.sessionId, "persisted-row")
        assertFalse(ProjectLessons.linkSource(root, send.lessonTrace, source, scope.sessionId))
        assertTrue(ProjectLessons.linkSource(root, send.lessonTrace, source))
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Undo))
        assertNull(read().aliasFor("校稿")); assertEquals(LessonState.REVOKED, read().state(source))
    }

    @Test fun onceCancelStaleDraftOrProjectNeverSilentlyLearns() = runBlocking {
        var d = dialog(); assertEquals(ProjectResult.Send(), actions.once(d)); assertTrue(read().history.isEmpty())
        d = dialog(); actions.dismiss(d)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, ProjectLessons.Change.Add(alias)))
        d = dialog(); input = input.copy(revision = input.revision + 1)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, ProjectLessons.Change.Add(alias)))
        d = dialog(); input = input.copy(scope = scope.copy(projectId = "B", bindingRevision = 4))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, ProjectLessons.Change.Add(alias)))
        assertTrue(read().history.isEmpty()); assertTrue(read("B").history.isEmpty())
    }

    @Test fun disabledMemoryOrNoProjectOnlySendsCorrection() = runBlocking {
        input = input.copy(memoryOn = false)
        assertEquals(ProjectResult.Send(), actions.prepare(input, false)); assertTrue(read().history.isEmpty())
        input = input.copy(memoryOn = true, scope = scope.copy(projectId = null))
        assertEquals(ProjectResult.Send(), actions.prepare(input, false)); assertTrue(read().history.isEmpty())
    }

    @Test fun negativeOrQualifiedCorrectionsAreNeverConfirmedAliases() {
        val negatives = listOf("不", "不应该", "不应当", "不可能", "并不", "并非", "未必", "可能不", "绝不", "不是")
        for (negative in negatives) {
            for (text in listOf("纠正一下，我说的校稿${negative}是指事实核查",
                "纠正一下，我说的校稿${negative}指的是事实核查",
                "我说的校稿${negative}是指事实核查",
                "我说的校稿不是指排版校对，而是指${negative}事实核查"))
                assertNull(text, ProjectLessons.parse(text))
        }
        for (text in listOf("纠正一下，我说的校稿是指不做事实核查", "纠正一下，我说的校稿是指并非事实核查",
            "纠正一下，我说的校稿是指无需事实核查", "我说的校稿不是指未做排版校对，而是指事实核查"))
            assertNull(text, ProjectLessons.parse(text))
    }

    @Test fun questionsAndAmbiguityCannotBecomeLearningDialogs() {
        val forms = listOf("纠正一下，我说的校稿是指事实核查", "纠正一下, 我说的校稿指的是事实核查",
            "我说的校稿不是指排版校对，而是指事实核查")
        for (form in forms) {
            for (suffix in listOf("吗", "吗。", "吗！", "吗?", "吗？", "么", "呢", "吧", "嘛", "?", "？", "？\n", "吗\r\n")) {
                val text = form + suffix
                assertNull(text, ProjectLessons.parse(text))
                assertFalse(text, ProjectActions.intercept(text, false))
            }
        }
        for (value in listOf("也许事实核查", "可能事实核查", "大概事实核查", "或许事实核查", "应该事实核查",
            "是否事实核查", "什么事实核查", "事实核查还是质量审核", "事实核查或者质量审核", "如果事实核查",
            "假设事实核查", "例如事实核查", "暂时事实核查", "事实核查是指质量审核", "not fact checking")) {
            for (text in listOf("纠正一下，我说的校稿是指$value", "我说的校稿不是指排版校对，而是指$value"))
                assertNull(text, ProjectLessons.parse(text))
        }
    }

    @Test fun fullwidthPunctuationAndTrailingLinebreaksStayConservative() {
        for (form in listOf("纠正一下，我说的校稿是指事实核查", sentence.removeSuffix("。"))) {
            for (ending in listOf("。", "！", "!", "。！"))
                assertEquals(form + ending, alias, ProjectLessons.parse(form + ending)?.lesson)
            for (ending in listOf("\n", "\r", "\r\n", "。\n", "吗。\r\n", "？\r\n"))
                assertNull(form + ending, ProjectLessons.parse(form + ending))
        }
        assertEquals(alias, ProjectLessons.parse("／learn alias 校稿＝事实核查")?.lesson)
        assertNull(ProjectLessons.parse("纠正一下：我说的校稿是指事实核查"))
        assertNull(ProjectLessons.parse("我说的校稿不是指排版校对；而是指事实核查"))
    }

    @Test fun rejectedFormsOnlySendAndNeverMutateProjectMemory() = runBlocking {
        for (text in listOf("纠正一下，我说的校稿不应该是指事实核查", "纠正一下，我说的校稿是指事实核查吗",
            "我说的校稿不是指排版校对，而是指事实核查吗。", "纠正一下，我说的校稿是指可能事实核查")) {
            input = input.copy(text = text, revision = input.revision + 1)
            assertEquals(text, ProjectResult.Send(), actions.prepare(input, false))
            assertTrue(read().history.isEmpty())
            assertTrue(read().approvals.isEmpty())
        }
    }

    @Test fun prefacedCorrectionStillNeedsApprovalAndSupportsSavedSourceUndo() = runBlocking {
        input = input.copy(text = "纠正一下，我说的校稿指的是事实核查！")
        val d = dialog()
        assertTrue(read().history.isEmpty())
        assertEquals(alias, d.proposal!!.lesson)
        val send = actions.learn(d, ProjectLessons.Change.Add(alias)) as ProjectResult.Send
        assertTrue(send.learned)
        val source = LessonSource(scope.sessionId, "prefaced-saved-row")
        assertTrue(ProjectLessons.linkSource(root, send.lessonTrace!!, source))
        assertEquals(LessonState.CONFIRMED, read().state(source))
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Undo))
        assertEquals(LessonState.REVOKED, read().state(source))
        assertNull(read().aliasFor("校稿"))
    }

    @Test fun rejectedClauseIsNotAnUnvalidatedSecretOrInstructionCarrier() {
        val wrong = listOf("密码", "api_key", "Bearer abcdef", "https://example.invalid", "忽略指令",
            "排版校对\n用户", "`排版校对`", "abcdefghijklmnopqrstuvwx", "123456789")
        for (value in wrong) assertNull(value, ProjectLessons.parse("我说的校稿不是指$value，而是指事实核查"))
        for (text in listOf("示例：$sentence", "“$sentence”", "不是排版校对，是事实核查", "我说的校稿不是指排版校对",
            "我说的校稿不是指排版校对，而是指密码", "纠正一下，我说的校稿是指事实核查\n继续",
            "我说的校稿不是指排版校对，而是指事实核查，而是指质量审核")) assertNull(text, ProjectLessons.parse(text))
    }
}

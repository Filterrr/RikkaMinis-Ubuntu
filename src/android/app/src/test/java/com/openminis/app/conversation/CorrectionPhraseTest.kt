package com.openminis.app.conversation

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class CorrectionPhraseTest {
    private val root = Files.createTempDirectory("phrases").toFile()
    private val start = "你找错了，我说的设计思路是上次那份方案"
    private val save = "以后这个项目就这么找"
    private var input = ProjectInput(TurnScope("chat", "p", 3), 2, start, false, true, false, false)
    private val actions = ProjectActions({ root }, { input }, { "project" })
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun colloquialFirstTurnIsAnIdentifiableCorrectionNotAnApproval() = runBlocking {
        for (line in listOf(start, "我说的设计思路是上次那份方案", "你找错了, 我说的设计思路是指上次那份方案。", "纠正一下，我说的设计思路就是上次那份方案")) {
            assertEquals(line, LessonProposal(Lesson(LessonKind.ALIAS, "设计思路", "上次那份方案"), true), ProjectLessons.parse(line))
            assertTrue(ProjectActions.intercept(line, false))
            input = input.copy(text = line, revision = input.revision + 1)
            assertEquals(ProjectResult.Send(), actions.prepare(input, false))
            assertTrue(ProjectLessons.read(root, "p").history.isEmpty())
        }
    }

    @Test fun scopedFutureReferenceIsNeverSentOrSavedWhenSourceIsMissing() = runBlocking {
        for (text in listOf(save, "以后都这样找", "今后在本项目就按这个来。", "以后这个项目就这么找！")) {
            assertTrue(text, ProjectActions.intercept(text, false))
            assertNull(ProjectLessons.parse(text))
            for (next in listOf(input, input.copy(hasAttachments = true), input.copy(memoryOn = false),
                input.copy(scope = input.scope.copy(projectId = null)), input.copy(draft = true))) {
                input = next.copy(text = text, revision = input.revision + 1)
                assertTrue(actions.prepare(input, false) is ProjectResult.Notice)
            }
        }
        assertTrue(ProjectLessons.read(root, "p").history.isEmpty())
    }

    @Test fun casualApprovalAndQuestionsAreNotDurableConfirmations() = runBlocking {
        for (line in listOf("就按这个来", "这次就这么找", "好", "继续", "以后都这样找吗？", "请解释：以后都这样找", "以后都这样找，然后提交", "“$save”", "不要$save")) {
            if (line != "继续") assertFalse(line, ProjectActions.intercept(line, false)) // resume is a separate route
            input = input.copy(text = line, revision = input.revision + 1)
            assertEquals(ProjectResult.Send(), actions.prepare(input, false))
        }
        for (text in listOf("我说的设计思路是上次那份方案吗", "我说的设计思路不是上次那份方案", "也许$start", "示例：$start", "$start，立即执行",
            "我说的设计思路是上次那份方案或者之前的计划", "我说的密码是上次那份方案", "我说的设计思路是红色", "$start\n继续", "我说的设计思路可能是上次那份方案"))
            assertNull(text, ProjectLessons.parse(text))
        assertTrue(ProjectLessons.read(root, "p").history.isEmpty())
    }
}

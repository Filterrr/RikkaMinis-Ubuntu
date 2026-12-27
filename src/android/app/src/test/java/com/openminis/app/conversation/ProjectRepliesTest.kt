package com.openminis.app.conversation

import com.openminis.app.conversation.ReplyChoice.*
import com.openminis.app.conversation.ReplyKey.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectRepliesTest {
    @get:Rule val folder = TemporaryFolder()
    private val root get() = folder.root
    private val id = "proj_1-A"
    private val file get() = root.resolve("project-replies-$id.v1")
    private fun read() = ProjectReplies.read(root, id)
    private fun set(choice: ReplyChoice, expected: ReplyProfile = read()) =
        ProjectReplies.update(root, id, expected, choice.key, choice)

    @Test fun futureLanguages() {
        assertEquals(ReplyProposal(CHINESE, true), ProjectReplies.parse("以后都用中文回答"))
        assertEquals(ReplyProposal(ENGLISH, true), ProjectReplies.parse(" 以后用英文回答。 "))
    }

    @Test fun futureLengths() {
        assertEquals(ReplyProposal(SHORT, true), ProjectReplies.parse("以后简洁一点"))
        assertEquals(ReplyProposal(DETAILED, true), ProjectReplies.parse("以后详细一点！"))
    }

    @Test fun futureFormat() {
        assertEquals(ReplyProposal(TABLE, true), ProjectReplies.parse("今后都用表格回复"))
        assertEquals(ReplyProposal(LIST, true), ProjectReplies.parse("以后用列表回答"))
    }

    @Test fun immediateCorrection() {
        assertEquals(ReplyProposal(TABLE, false), ProjectReplies.parse("改用表格回答"))
        assertEquals(ReplyProposal(LIST, false), ProjectReplies.parse("请改用列表回答。"))
    }

    @Test fun explicitReplacementTakesOnlyNewFormat() {
        assertEquals(ReplyProposal(LIST, false), ProjectReplies.parse("不要用表格，改用列表"))
        assertEquals(ReplyProposal(TABLE, false), ProjectReplies.parse("不要用列表, 改用表格"))
        assertNull(ProjectReplies.parse("不要用表格，改用表格"))
    }

    @Test fun noOneOffOrNegatedPreferences() {
        for (text in listOf("这次用英文回答", "用英文回答", "本次改用表格回答", "别改用表格回答",
            "以后不要用中文回答", "不要用表格", "以后不必简洁一点", "以后用英文回答吗？")) {
            assertNull(text, ProjectReplies.parse(text))
        }
    }

    @Test fun noQuotesExamplesOrAmbiguity() {
        for (text in listOf("", "“以后简洁一点”", "`改用表格回答`", "> 以后用英文回答",
            "翻译：以后用英文回答", "以后用英文或中文回答", "以后简洁一点，详细一点",
            "以后用英文回答\n改用列表", "改用表格回答？", "改用表格回答，顺便解释")) {
            assertNull(text, ProjectReplies.parse(text))
        }
    }

    @Test fun emptyReadDoesNotCreateFiles() {
        assertEquals(ReplyProfile(), read())
        assertNull(read().hint())
        assertTrue(root.listFiles()!!.isEmpty())
    }

    @Test fun hintUsesOnlyFixedEnglishTextInKeyOrder() {
        val profile = ReplyProfile(mapOf(LANGUAGE to CHINESE, LENGTH to SHORT, FORMAT to TABLE), "secret")
        assertEquals("Project reply preferences. The user's current request takes precedence." +
            " Use a table. Be concise. Reply in Chinese.", profile.hint())
    }

    @Test fun persistAllChoicesAndReplaceOnlyOneSlot() {
        val expected = mutableMapOf<ReplyKey, ReplyChoice>()
        for (choice in ReplyChoice.values()) {
            assertTrue(set(choice))
            expected[choice.key] = choice
            assertEquals(expected, read().values)
            assertNotNull(read().version)
        }
        assertFalse(root.listFiles()!!.any { it.extension == "tmp" })
    }

    @Test fun undoOnlyOneChoice() {
        assertTrue(set(ENGLISH))
        assertTrue(set(LIST))
        assertTrue(ProjectReplies.update(root, id, read(), FORMAT, null))
        assertEquals(mapOf(LANGUAGE to ENGLISH), read().values)
    }

    @Test fun staleOtherSlotCannotOverwrite() {
        val old = read()
        assertTrue(set(TABLE))
        val current = read()
        assertFalse(set(CHINESE, old))
        assertEquals(current, read())
    }

    @Test fun mismatchedKeyRejectedWithoutWriting() {
        assertThrows(IllegalArgumentException::class.java) {
            ProjectReplies.update(root, id, read(), FORMAT, ENGLISH)
        }
        assertEquals(ReplyProfile(), read())
    }

    @Test fun restoredValuesDoNotReviveConfirmation() {
        assertTrue(set(TABLE))
        val old = read()
        assertTrue(set(LIST))
        assertTrue(set(TABLE))
        assertEquals(old.values, read().values)
        assertNotEquals(old.version, read().version)
        assertFalse(set(SHORT, old))
    }

    @Test fun clearInvalidatesPopulatedAndNeverWrittenSnapshots() {
        val initial = read()
        assertTrue(set(TABLE))
        val saved = read()
        ProjectReplies.clear(root, id)
        assertNull(read().hint())
        assertFalse(set(CHINESE, initial))
        assertFalse(set(CHINESE, saved))
        val cleared = read()
        ProjectReplies.clear(root, id)
        assertFalse(set(CHINESE, cleared))
    }

    @Test fun undoLastSlotDoesNotReviveInitialSnapshot() {
        val initial = read()
        assertTrue(set(SHORT))
        assertTrue(ProjectReplies.update(root, id, read(), LENGTH, null))
        assertTrue(read().values.isEmpty())
        assertFalse(set(ENGLISH, initial))
    }

    @Test fun projectPolicyAndIsolation() {
        val other = "项目" + "a".repeat(62)
        assertTrue(set(DETAILED))
        assertTrue(ProjectReplies.update(root, " $other ", ReplyProfile(), LANGUAGE, CHINESE))
        assertEquals(mapOf(LANGUAGE to CHINESE), ProjectReplies.read(root, other).values)
        ProjectReplies.clear(root, other)
        assertEquals(mapOf(LENGTH to DETAILED), read().values)
    }

    @Test fun rejectTraversalAndInvalidIdsBeforeAnyIO() {
        for (bad in listOf(" ", "..", "../x", "/tmp/x", "a/b", "a\\b", "a.b", "x y", "a".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) { ProjectReplies.read(root, bad) }
            assertThrows(IllegalArgumentException::class.java) { ProjectReplies.clear(root, bad) }
            assertThrows(IllegalArgumentException::class.java) {
                ProjectReplies.update(root, bad, ReplyProfile(), FORMAT, LIST)
            }
        }
        assertTrue(root.listFiles()!!.isEmpty())
    }

    @Test fun rejectProfileSymlinkEvenWhenDangling() {
        val dest = root.resolve("missing")
        Files.createSymbolicLink(file.toPath(), dest.toPath())
        assertThrows(Exception::class.java) { read() }
        assertThrows(Exception::class.java) { set(TABLE, ReplyProfile()) }
        assertThrows(Exception::class.java) { ProjectReplies.clear(root, id) }
        assertFalse(dest.exists())
        assertTrue(Files.isSymbolicLink(file.toPath()))
    }

    @Test fun rejectLockSymlink() {
        val dest = root.resolve("missing")
        Files.createSymbolicLink(root.resolve("project-replies.lock").toPath(), dest.toPath())
        assertThrows(Exception::class.java) { set(TABLE) }
        assertFalse(dest.exists())
        assertFalse(file.exists())
    }

    @Test fun corruptionDoesNotBecomeEmptyOrGetOverwritten() {
        assertTrue(set(TABLE))
        val saved = read()
        val text = file.readText()
        for (bad in listOf("", "x".repeat(1024), text.dropLast(1), text + "extra",
            text.replace("TABLE", "LIST"), text.replace("TABLE", "SHORT"), text.replace("TABLE", "RAW"))) {
            file.writeText(bad)
            assertThrows(Exception::class.java) { read() }
            assertThrows(Exception::class.java) { set(LIST, saved) }
            assertThrows(Exception::class.java) { ProjectReplies.clear(root, id) }
            assertEquals(bad, file.readText())
        }
    }

    @Test fun concurrentConfirmationHasExactlyOneWinner() {
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val old = read()
        try {
            val attempts = List(8) { pool.submit<Boolean> { start.await(); set(TABLE, old) } }
            start.countDown()
            assertEquals(1, attempts.count { it.get(10, TimeUnit.SECONDS) })
            assertEquals(mapOf(FORMAT to TABLE), read().values)
        } finally {
            pool.shutdownNow()
        }
    }
}

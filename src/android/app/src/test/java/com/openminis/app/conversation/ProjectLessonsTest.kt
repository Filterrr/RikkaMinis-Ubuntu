package com.openminis.app.conversation

import com.openminis.app.conversation.ProjectLessons.Change
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProjectLessonsTest {
    private val root = Files.createTempDirectory("project-lesson-test").toFile()
    private val scope = TurnScope("chat", "A", 1)
    private var input = ProjectInput(scope, 1, "/learn alias 复盘 = 交易复盘", false, true, true, true)
    private val actions = ProjectActions({ root }, { input }, { if (it.memoryOn) "alpha" else null })
    private val alias = Lesson(LessonKind.ALIAS, "复盘", "交易复盘")
    private fun read() = ProjectLessons.read(root, "A")
    private fun update(change: Change) = assertTrue(ProjectLessons.change(root, "A", read(), change))
    private suspend fun dialog() = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
    @After fun cleanup() { root.deleteRecursively() }

    @Test fun manualProposalNeedsExactConfirmation() = runBlocking {
        val d = dialog()
        assertTrue(read().history.isEmpty())
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, Change.Add(alias.copy(value = "其他"))))
        assertEquals(ProjectResult.Notice.LEARNED, actions.learn(d, Change.Add(alias)))
        assertEquals(listOf(alias), read().history)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, Change.Add(alias)))
    }
    @Test fun justThisOnceDoesNotTeach() = runBlocking {
        input = input.copy(text = "我说的复盘是指交易复盘。")
        val d = dialog()
        assertEquals(ProjectResult.Send(), actions.once(d))
        assertTrue(read().history.isEmpty())
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, Change.Add(alias)))
        val fresh = dialog()
        val send = actions.learn(fresh, Change.Add(alias)) as ProjectResult.Send
        assertTrue(send.learned)
        val trace = send.lessonTrace!!
        assertEquals(fresh.confirmationId, trace.confirmationId)
        val source = LessonSource("saved", "message")
        assertFalse(ProjectLessons.linkSource(root, trace, source))
        assertTrue(ProjectLessons.linkSource(root, trace, source, scope.sessionId))
        assertTrue(ProjectLessons.linkSource(root, trace, source, scope.sessionId))
        assertEquals(LessonState.CONFIRMED, read().state(source))
        assertEquals(ProjectResult.Send(), actions.learn(dialog(), Change.Add(alias)))
        update(Change.Clear)
        assertEquals(LessonState.REVOKED, read().state(source))
        assertFalse(ProjectLessons.linkSource(root, trace, source, scope.sessionId))
        assertTrue(filter().suppresses("unrelated", source))
    }

    private fun filter(id: String = "A") = ProjectMemorySpace.access(root, id) { ProjectLessons.withdrawalFilter(it, id) }

    @Test fun latestApprovalOnlyAndIndependentSamples() = runBlocking {
        input = input.copy(text = "/learn ok 构建 = 分支构建")
        val item = Lesson(LessonKind.OK, "构建", "分支构建")
        val old = dialog()
        val current = dialog()
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(old, Change.Add(item)))
        actions.dismiss(current)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(current, Change.Add(item)))
        repeat(4) {
            input = input.copy(revision = input.revision + 1)
            val d = dialog()
            assertEquals(ProjectResult.Notice.LEARNED, actions.learn(d, Change.Add(item)))
            assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, Change.Add(item)))
        }
        assertEquals(4, read().approvals.map { it!!.confirmationId }.distinct().size)
        assertEquals(RecordScore(4, 0), read().count(item))
        update(Change.Undo)
        assertEquals(LessonState.CONFIRMED, read().state(item))
    }

    @Test fun withdrawalCoversWholeEntryNotRawDataOrOtherProjects() {
        val item = alias.copy(topic = "Alpha", value = "Beta")
        val text = "Alpha\n${"Other ".repeat(900)}ＢＥＴＡ"
        update(Change.Add(item)); update(Change.Forget(item))
        assertEquals(LessonState.REVOKED, read().state(item))
        assertEquals("", filter().redact(text))
        assertFalse(filter().suppresses("Alpha only"))
        assertFalse(filter("B").suppresses(text))
        update(Change.Rank(RankingPolicy.FEEDBACK)); update(Change.Clear)
        assertEquals(RankingPolicy.BASELINE, read().ranking)
        assertTrue(filter().suppresses(text))
        update(Change.Add(item))
        assertFalse(filter().suppresses(text))
    }

    @Test fun legacyReadOnlyUntilMutationAndCorruptionFailsClosed() {
        val file = ProjectMemorySpace.access(root, "A") { it.resolve("lessons.v1") }
        val bytes = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(bytes).use { out ->
            out.writeUTF("L1"); out.writeUTF("A"); out.writeUTF(java.util.UUID.randomUUID().toString())
            out.writeUTF(""); out.writeByte(1); out.writeByte(alias.kind.ordinal)
            out.writeUTF(alias.topic); out.writeUTF(alias.value); out.writeByte(0)
            out.writeLong(java.util.zip.CRC32().apply { update(bytes.toByteArray()) }.value)
        }
        file.writeBytes(bytes.toByteArray())
        assertNull(read().approvals.single())
        assertEquals(RankingPolicy.BASELINE, read().ranking)
        assertArrayEquals(bytes.toByteArray(), file.readBytes())
        update(Change.Rank(RankingPolicy.SHADOW))
        assertEquals(RankingPolicy.SHADOW, read().ranking)
        assertNull(read().approvals.single())
        update(Change.Undo)
        assertEquals(LessonState.REVOKED, read().state(alias))
        file.writeBytes(file.readBytes().dropLast(1).toByteArray())
        assertTrue(filter().suppresses("anything"))
    }
    @Test fun checksumValidUnknownRankingStillFailsClosed() {
        val file = ProjectMemorySpace.access(root, "A") { it.resolve("lessons.v1") }
        val bytes = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(bytes).use { out ->
            out.writeUTF("L2"); out.writeUTF("A"); out.writeUTF(java.util.UUID.randomUUID().toString())
            out.writeUTF(""); out.writeByte(0); out.writeByte(0)
            out.writeUTF("UNKNOWN"); out.writeShort(0); out.writeShort(0)
            out.writeLong(java.util.zip.CRC32().apply { update(bytes.toByteArray()) }.value)
        }
        file.writeBytes(bytes.toByteArray())
        assertThrows(IllegalStateException::class.java) { read() }
        assertTrue(filter().suppresses("hidden"))
        assertArrayEquals(bytes.toByteArray(), file.readBytes())
    }

    @Test fun naturalFutureRuleRemainsLocal() {
        val rule = ProjectLessons.parse("以后说复盘，默认就是按照之前那套交易策略复盘。")!!
        assertEquals("复盘", rule.lesson.topic)
        assertEquals("按照之前那套交易策略复盘", rule.lesson.value)
        assertFalse(rule.sendCorrection)
        assertNull(ProjectLessons.parse("示例：以后说复盘，默认就是交易复盘"))
    }
    @Test fun rejectSensitiveAndMultilineInput() = runBlocking {
        for (line in listOf("/learn ok 复盘 = 密码", "/learn alias 复盘 = https://example.org", "/learn fail aa = bb\ncc", "/learn ok api_key = xx", "/learn ok aa=bb=cc")) {
            input = input.copy(text = line)
            assertTrue(ProjectActions.intercept(line, false))
            assertEquals(ProjectResult.Notice.INVALID_LESSON, actions.prepare(input, false))
        }
    }
    @Test fun disabledOrAttachmentsDoNotTeach() = runBlocking {
        input = input.copy(memoryOn = false)
        assertEquals(ProjectResult.Notice.UNAVAILABLE, actions.prepare(input, false))
        input = input.copy(memoryOn = true, hasAttachments = true)
        assertEquals(ProjectResult.Notice.INVALID_LESSON, actions.prepare(input, false))
    }
    @Test fun staleDraftAndBindingCannotApprove() = runBlocking {
        val d = dialog()
        input = input.copy(revision = 2)
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, Change.Add(alias)))
        input = d.input.copy(scope = scope.copy(bindingRevision = 3))
        assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(d, Change.Add(alias)))
        assertTrue(read().history.isEmpty())
    }
    @Test fun rollbackAndForgetUseWholeAliasHistory() {
        val revised = alias.copy(value = "新含义")
        update(Change.Add(alias)); update(Change.Add(revised))
        assertEquals(listOf(revised), read().active())
        update(Change.Undo)
        assertEquals(alias, read().active().single())
        update(Change.Add(revised)); update(Change.Forget(revised))
        assertNull(read().hint("复盘", emptySet()))
    }
    @Test fun manualFeedbackOrdersMethodsAndForgetRemovesBothOutcomes() {
        val bad = Lesson(LessonKind.FAIL, "构建", "本机打包")
        repeat(3) { update(Change.Add(Lesson(LessonKind.OK, "构建", "分支构建"))) }
        update(Change.Add(bad.copy(kind = LessonKind.OK)))
        repeat(3) { update(Change.Add(bad)) }
        assertNull(read().hint("构建", emptySet()))
        update(Change.Rank(RankingPolicy.FEEDBACK))
        val hint = read().hint("构建", emptySet())!!
        assertTrue(hint.indexOf("分支构建") in 0 until hint.indexOf("本机打包"))
        assertEquals(RecordScore(1,3), read().count(bad))
        update(Change.Forget(bad)); assertEquals(3, read().history.size)
    }
    @Test fun noCrossProjectOrReplayedSnapshots() {
        val initial = read()
        assertFalse(ProjectLessons.change(root, "B", initial, Change.Add(alias)))
        update(Change.Add(alias)); assertTrue(ProjectLessons.read(root, "B").history.isEmpty())
        assertTrue(read().hint("复盘", emptySet())!!.contains(alias.value))
        assertNull(read().hint("不要复盘", emptySet()))
        update(Change.Clear)
        assertFalse(ProjectLessons.change(root, "A", initial, Change.Add(alias)))
    }
    @Test fun samplesRequireOptInAndNewConsentAfterReset() {
        assertNull(read().consent)
        assertFalse(ProjectLessons.observe(root, "A", "stale", "web_fetch", true))
        update(Change.Stats(true)); val stamp = read().consent!!
        assertTrue(ProjectLessons.observe(root, "A", stamp, "web_fetch", false))
        assertFalse(ProjectLessons.observe(root, "A", stamp, "other", true))
        update(Change.Stats(false)); assertTrue(read().samples.isEmpty())
        update(Change.Stats(true)); assertFalse(ProjectLessons.observe(root, "A", stamp, "web_fetch", true))
        update(Change.Clear); assertNull(read().consent)
    }
    @Test fun samplesDoNotOverwriteConcurrentManualEdits() {
        update(Change.Stats(true)); val old = read()
        val tools = ProjectLessons.services.toSet()
        repeat(3) { i ->
            if (i < 3) assertNull(read().hint("读取网页", tools))
            for (tool in tools) assertTrue(ProjectLessons.observe(root, "A", old.consent!!, tool, tool == "web_fetch"))
        }
        assertTrue(ProjectLessons.change(root, "A", old, Change.Add(alias)))
        assertEquals(6, read().samples.size)
        assertNull(read().hint("读取网页", setOf("web_fetch")))
        assertNull(read().hint("读取网页", tools))
        update(Change.Rank(RankingPolicy.FEEDBACK))
        assertTrue(read().hint("读取网页", tools)!!.contains("web_fetch has a better"))
        repeat(65) { ProjectLessons.observe(root, "A", old.consent!!, "web_fetch", false) }
        assertEquals(64, read().samples.size); assertEquals(listOf(alias), read().history)
    }
    @Test fun classifyPlainReadsOnly() {
        val page = "\"url\":\"https://example.org/path\""
        assertTrue(ProjectLessons.plainRead("web_fetch", "{$page}"))
        assertFalse(ProjectLessons.plainRead("http_request", "{$page,\"method\":\"POST\"}"))
        assertFalse(ProjectLessons.plainRead("http_request", "{$page,\"headers_json\":\"{}\"}"))
        assertFalse(ProjectLessons.plainRead("web_fetch", "not json"))
    }
    @Test fun fullBookNeverDropsAnOlderVersion() {
        val book = read().copy(history = List(96) { alias })
        assertTrue(ProjectLessons.isFull(book))
        assertFalse(ProjectLessons.isFull(book.copy(history = book.history.dropLast(1))))
    }
    @Test fun corruptStoreIsNotSilentlyReplaced() {
        val book = read(); update(Change.Add(alias))
        val file = ProjectMemorySpace.access(root, "A") { it.resolve("lessons.v1") }
        file.writeText("damaged")
        assertThrows(Exception::class.java) { ProjectLessons.change(root, "A", book, Change.Clear) }
        assertEquals("damaged", file.readText())
    }
}

package com.openminis.app.conversation

import com.openminis.app.data.model.LLMMessage
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Real local snapshots and request copies. No provider, device or user data. */
class LearningClosureTest {
    private val root = Files.createTempDirectory("learning-closure").toFile()
    private fun read() = ProjectLessons.read(root, "A")
    private fun add(topic: String, value: String, kind: LessonKind = LessonKind.ALIAS) =
        change(ProjectLessons.Change.Add(Lesson(kind, topic, value)))
    private fun change(edit: ProjectLessons.Change) = assertTrue(ProjectLessons.change(root, "A", read(), edit))
    private fun request(book: LessonBook, text: String = "设计思路"): String {
        val scope = TurnScope("chat", "A", 1)
        val row = LLMMessage(LLMMessage.Role.USER, text, dbMessageId = "request")
        return CommittedTurn("request", StoredTurnIntent(false, projectId = "A"), scope, text)
            .forRequest(listOf(row), scope, lessons = book).single().content
    }
    @After fun cleanup() { root.deleteRecursively() }

    private fun withdrawalDuringPreparation(mode: RankingPolicy) = runBlocking {
        add("设计思路", "双轨方案")
        change(ProjectLessons.Change.Rank(mode))
        val before = read()
        assertTrue("双轨方案" in request(before))
        assertTrue(ProjectRanking.stillCurrent(before, "A") { read() })
        val started = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val prepared = async {
            started.complete(Unit)
            released.await()
            if (ProjectRanking.stillCurrent(before, "A") { read() }) request(before) else null
        }
        started.await()
        change(ProjectLessons.Change.Forget(Lesson(LessonKind.ALIAS, "设计思路", "双轨方案")))
        released.complete(Unit)
        assertNull("$mode dispatched the withdrawn meaning", prepared.await())
        assertEquals("设计思路", request(read()))
        assertFalse(ProjectRanking.stillCurrent(before, "A") { null })
        assertFalse(ProjectRanking.stillCurrent(before, "B") { error("foreign snapshot must not be read") })
        assertFalse(ProjectRanking.stillCurrent(before, "A") { before.copy(version = read().version) })
        assertTrue(ProjectRanking.stillCurrent(read(), "A") { read() })
    }

    @Test fun baselineRechecksAnAliasWithdrawnDuringPreparation() { withdrawalDuringPreparation(RankingPolicy.BASELINE) }
    @Test fun shadowRechecksAnAliasWithdrawnDuringPreparation() { withdrawalDuringPreparation(RankingPolicy.SHADOW) }
    @Test fun feedbackStillRechecksAnAliasWithdrawnDuringPreparation() { withdrawalDuringPreparation(RankingPolicy.FEEDBACK) }

    @Test fun emptyBaselineIsStableButNotAReasonToSkipReload() = runBlocking {
        val virgin = read()
        assertNull(virgin.version)
        var reads = 0
        assertTrue(ProjectRanking.stillCurrent(virgin, "A") { reads++; read() })
        assertEquals(1, reads)
        add("设计思路", "双轨方案")
        assertFalse(ProjectRanking.stillCurrent(virgin, "A") { read() })
        assertTrue(ProjectRanking.stillCurrent(null, null) { error("disabled memory") })
        // Versionless snapshots may also be read from Room; equality, not a made-up
        // version requirement, decides whether a preparation is still current.
        assertTrue(ProjectRanking.stillCurrent(read().copy(version = null), "A") { read().copy(version = null) })
    }

    @Test fun failedInitialReadCannotAuthorizeAnIndependentlyRecalledThenWithdrawnFragment() = runBlocking {
        val target = seedAliasForRecall()
        var reads = 0
        val intermittent = object : LessonStorage {
            override fun snapshot(projectId: String, legacy: () -> LessonBook, update: (LessonBook) -> LessonBook?,
                                  onCommitted: () -> Unit): LessonBook {
                if (++reads == 1) throw java.io.IOException("transient project read failure")
                return legacy()
            }
        }
        val initial = try { ProjectLessons.read(root, "A", intermittent) } catch (_: java.io.IOException) { null }
        assertNull(initial)
        val independent = ProjectMemorySpace.access(root, "A") { dir ->
            val policy = ProjectLessons.recallPolicy(dir, "A", intermittent)
            com.openminis.app.data.repository.MemoryRepository(dir).loadTaskDailyMemoryFragment("设计思路",
                canonical = policy.canonical("设计思路"), excludeDaily = policy::excludes, resolution = policy.resolution("设计思路"))
        }
        assertEquals(2, reads)
        assertTrue(independent.orEmpty(), target in independent.orEmpty())
        val paused = CompletableDeferred<Unit>(); val resume = CompletableDeferred<Unit>()
        val pending = async {
            paused.complete(Unit); resume.await()
            if (ProjectRanking.stillCurrent(initial, "A") { read() }) independent else null
        }
        paused.await()
        change(ProjectLessons.Change.Clear)
        resume.complete(Unit)
        assertNull("an independently prepared project fragment must not outlive its authorization", pending.await())
        assertFalse(ProjectRanking.stillCurrent(null, "A") { null })
        assertTrue(ProjectRanking.stillCurrent(null, null) { error("unbound chat") })
    }

    @Test fun dailyRecallRequiresTheExactSameProjectSnapshotAsRanking() {
        seedAliasForRecall()
        val book = read()
        val policy = ProjectMemorySpace.access(root, "A") { ProjectLessons.recallPolicy(it, "A") }
        assertTrue(policy.matchesSnapshot(book, "A"))
        assertFalse(policy.matchesSnapshot(null, "A"))
        assertFalse(policy.matchesSnapshot(book, "B"))
        assertFalse(ProjectRecallPolicy(null).matchesSnapshot(book, "A"))
        assertFalse(policy.matchesSnapshot(book.copy(bindingTopics = setOf("other")), "A"))
        change(ProjectLessons.Change.Clear)
        assertFalse(policy.matchesSnapshot(read(), "A"))
    }

    @Test fun missingProjectSnapshotSkipsDailyRecallWithoutBlockingPlainChat() {
        val vm = com.openminis.app.ProductionSources.read("ui/chat/ChatViewModel.kt")
        val chain = vm.substringAfter("val book = hints?.lessons\n                    var recallChanged").substringBefore("streamChatTurnOffloaded(")
        val guard = chain.indexOf("val recallAllowed = memoryOn && (requestScope.projectId == null || book != null)")
        val recall = chain.indexOf("val recall = if (recallAllowed && task != null)")
        val match = chain.indexOf("policy?.matchesSnapshot(book, project) != true) return@withMemoryRead null")
        val load = chain.indexOf("repo.loadTaskDailyMemoryFragment(task,")
        assertTrue(guard >= 0 && recall > guard && match > recall && load > match)
        assertTrue(chain.indexOf("if ((book != null || recall != null) && !ProjectRanking.stillCurrent(") > load)
    }

    private fun seedAliasForRecall(): String {
        add("设计思路", "双轨方案")
        val body = "双轨方案定稿，仅此记录包含蓝色标记。"
        ProjectMemorySpace.access(root, "A") { dir ->
            val repo = com.openminis.app.data.repository.MemoryRepository(dir)
            repo.memoryDirectory().resolve("2020-01-01.md").writeText("<!-- 2020-01-01 10:00:00 -->\n$body\n\n")
        }
        return body
    }

    private fun feedback(topic: String, method: String) { repeat(3) { add(topic, method, LessonKind.OK) } }
    private fun score(book: LessonBook, text: String = "设计思路") = ProjectRanking.scores(book.copy(ranking = RankingPolicy.FEEDBACK), text)

    @Test fun feedbackInheritsOnlyTheFullyApprovedTerminalNotAnIntermediateLabel() {
        add("设计思路", "双轨方案"); add("双轨方案", "最终蓝图")
        feedback("双轨方案", "旧路线"); feedback("最终蓝图", "终点路线"); feedback("设计思路", "直接路线")
        val book = read().copy(ranking = RankingPolicy.FEEDBACK)
        assertEquals("最终蓝图", book.aliasFor("设计思路")!!.value)
        assertEquals(mapOf("终点路线" to 3, "直接路线" to 3), score(book))
        val prompt = request(book)
        assertTrue(prompt, "终点路线" in prompt && "直接路线" in prompt)
        assertFalse(prompt, "Prior feedback on “旧路线”" in prompt)
        assertEquals(mapOf("终点路线" to 3, "直接路线" to 3), score(book, "请帮我设计思路。"))
    }

    @Test fun withdrawingAnIntermediateEdgeCannotLeakItsFeedbackIntoTheRequest() {
        add("设计思路", "双轨方案"); add("双轨方案", "最终蓝图")
        feedback("双轨方案", "旧路线")
        val snapshot = read()
        assertTrue(snapshot.history.any { it.value == "旧路线" })
        change(ProjectLessons.Change.Forget(Lesson(LessonKind.ALIAS, "双轨方案", "最终蓝图")))
        val book = read().copy(ranking = RankingPolicy.FEEDBACK)
        assertNull(book.aliasFor("设计思路"))
        assertTrue(score(book).isEmpty())
        assertEquals("设计思路", request(book))
        feedback("设计思路", "直接路线")
        assertEquals(mapOf("直接路线" to 3), score(read()))
        assertFalse(request(read().copy(ranking = RankingPolicy.FEEDBACK)).contains("旧路线"))
    }

    @Test fun invalidNewestMeaningDoesNotBorrowAnOlderValidVoteOrIgnoreRevocation() {
        add("设计思路", "双轨方案"); add("设计思路", "双轨方案")
        feedback("双轨方案", "旧路线"); feedback("设计思路", "直接路线")
        val book = read()
        val second = book.approvals[1]!!
        val source = LessonSource("source-chat", "source-row")
        val variants = listOf(
            book.copy(revokedIds = setOf(second.confirmationId)),
            book.copy(approvals = book.approvals.toMutableList().apply { this[1] = null }),
            book.copy(approvals = book.approvals.toMutableList().apply { this[1] = this[0] }),
            book.copy(approvals = book.approvals.toMutableList().apply { this[1] = second.copy(source = source) },
                revokedSources = setOf(source)),
            book.copy(history = book.history.toMutableList().apply { this[1] = this[1].copy(value = "bad\nvalue") }),
        )
        for (variant in variants) {
            assertEquals(mapOf("直接路线" to 3), score(variant))
            assertFalse(request(variant.copy(ranking = RankingPolicy.FEEDBACK)).contains("旧路线"))
        }
    }

    @Test fun wholeLiteralTopicsWinBeforeCourtesyAndPunctuationArePeeled() {
        for ((topic, terminal) in listOf("请假流程" to "休假规则", "方案." to "带点标题", "Ａｌｐｈａ" to "终点说明")) {
            add(topic, terminal); feedback(topic, "字面路线"); feedback(terminal, "终点路线")
            assertEquals(topic, mapOf("字面路线" to 3, "终点路线" to 3), score(read(), topic))
            val wrapped = "请帮我$topic。"
            // Match the existing whole-name resolver, never invent extra wrapper
            // support merely in adaptive feedback (notably a doubled trailing dot).
            val path = ProjectMeanings.resolve(read(), wrapped)
            assertEquals(wrapped, if (path == null) emptyMap<String, Int>() else mapOf("字面路线" to 3, "终点路线" to 3), score(read(), wrapped))
        }
    }

    @Test fun aWeakDeclaredOrWithdrawnMeaningIsNotReplacedWithAnalogousFeedback() {
        val task = "ARM64 本地构建 APK 失败"
        feedback("aarch64 本机编译 APK 报错", "类比路线")
        assertEquals(mapOf("类比路线" to 3), score(read(), task))
        add(task, "本机方案")
        assertTrue(score(read(), task).isEmpty())
        change(ProjectLessons.Change.Forget(Lesson(LessonKind.ALIAS, task, "本机方案")))
        val withdrawn = read().copy(ranking = RankingPolicy.FEEDBACK)
        assertTrue(score(withdrawn, task).isEmpty())
        assertTrue(ProjectRanking.evidence(withdrawn, task).isEmpty())
        assertNull(withdrawn.hint(task, emptySet()))
        feedback(task, "直接路线")
        assertEquals(mapOf("直接路线" to 3), score(read(), task))
    }

    @Test fun currentSnapshotComparesAllFieldsAcrossEveryModeAndSameVersion() = runBlocking {
        add("设计思路", "双轨方案")
        val saved = read()
        for (mode in RankingPolicy.entries) {
            val book = saved.copy(ranking = mode)
            val id = book.approvals.single()!!.confirmationId
            for (changed in listOf(book.copy(withdrawn = book.history.toSet()), book.copy(revokedIds = setOf(id)),
                book.copy(bindingTopics = setOf("other")), book.copy(samples = listOf(WebSample("web_fetch", true))),
                book.copy(ranking = RankingPolicy.entries.first { it != mode }), book.copy(history = emptyList(), approvals = emptyList()))) {
                assertFalse("$mode accepted a changed snapshot", ProjectRanking.stillCurrent(book, "A") { changed })
            }
            assertTrue(ProjectRanking.stillCurrent(book, "A") { book })
            assertFalse(ProjectRanking.stillCurrent(book, null) { error("no project read") })
        }
    }

    @Test fun oldOneHopMeaningsRemainReadableButDoNotAcquireFreshFeedbackConsent() {
        add("设计思路", "双轨方案"); feedback("双轨方案", "旧路线")
        val book = read()
        for (legacy in listOf(null, LessonApproval(UUID.nameUUIDFromBytes("legacy".toByteArray()).toString()))) {
            val imported = book.copy(approvals = listOf(legacy) + book.approvals.drop(1))
            assertEquals("双轨方案", imported.aliasFor("设计思路")!!.value)
            assertTrue(score(imported).isEmpty())
        }
    }
}

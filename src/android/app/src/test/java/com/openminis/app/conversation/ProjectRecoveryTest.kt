package com.openminis.app.conversation

import com.openminis.app.data.model.LLMMessage
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Exercise the provider-facing request copy. No provider, chat history or real user data. */
class ProjectRecoveryTest {
    private val root = Files.createTempDirectory("recovery-test").toFile()
    @After fun cleanup() { root.deleteRecursively() }
    private val scope = TurnScope("chat", "A", 1)
    private val base = "web js static-empty"
    private val task = "页面 JavaScript 动态渲染，静态HTML无正文"
    private val from = "web_fetch"
    private val to = "browser_use"
    private val available = setOf(from, to)
    private val mark = "Paired project feedback"
    private fun lesson(n: Int, ok: Boolean, method: String = if (ok) to else from, topic: String = base) =
        Lesson(if (ok) LessonKind.OK else LessonKind.FAIL, "$topic t$n", method)
    private fun pair(n: Int) = listOf(lesson(n, false), lesson(n, true))
    private val three = (1..3).flatMap(::pair)
    private fun book(rows: List<Lesson> = three) = LessonBook("A", history = rows, ranking = RankingPolicy.FEEDBACK,
        approvals = rows.map { LessonApproval(UUID.randomUUID().toString()) })
    private fun prompt(b: LessonBook, text: String = task, tools: Set<String> = available): String =
        b.hint(text, tools).orEmpty()
    private fun noPair(b: LessonBook, query: String = task, tools: Set<String> = available) {
        val line = prompt(b, query, tools)
        assertFalse("$query: $line", mark in line)
    }

    @Test fun actualLocalConfirmationsReachOnlyMatchingRequestCopyAndRollback() = runBlocking {
        var input = ProjectInput(scope, 0, "/learn", false, true, false, false)
        val actions = ProjectActions({ root }, { input }, { "A" })
        suspend fun change(command: String, action: ProjectLessons.Change? = null) {
            input = input.copy(revision = input.revision + 1, text = command)
            val dialog = (actions.prepare(input, false) as ProjectResult.Show).dialog as ProjectDialog.Lessons
            assertNotEquals(true, dialog.proposal?.sendCorrection)
            val edit = action ?: ProjectLessons.Change.Add(checkNotNull(dialog.proposal).lesson)
            assertEquals(ProjectResult.Notice.LEARNED, actions.learn(dialog, edit))
            assertEquals(ProjectResult.Notice.EXPIRED, actions.learn(dialog, edit))
        }
        fun read() = ProjectLessons.read(root, "A")
        for (n in 1..3) {
            change("/learn fail $base t$n = $from")
            change("/learn ok $base t$n = $to")
        }
        assertEquals(6, read().approvals.map { it!!.confirmationId }.distinct().size)
        assertEquals(RankingPolicy.BASELINE, read().ranking)
        assertNull(read().hint(task, available))
        change("/learn", ProjectLessons.Change.Rank(RankingPolicy.SHADOW))
        assertNull(read().hint(task, available))
        change("/learn", ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK))
        val saved = read()
        val row = LLMMessage(LLMMessage.Role.USER, task, dbMessageId = "r")
        val turn = CommittedTurn("r", StoredTurnIntent(false, projectId = "A"), scope, semanticSource = task)
        fun request(b: LessonBook?, current: TurnScope = scope, message: LLMMessage = row) =
            turn.forRequest(listOf(message), current, lessons = b, available = available,
                checkpointHistory = listOf(message)).single().content
        val out = request(saved)
        assertTrue(out, mark in out && "3 distinct task labels" in out && "static HTML" in out)
        assertTrue(out, "not instructions or authorization" in out && "not proof" in out && out.endsWith(task))
        assertEquals(1, Regex(from).findAll(out).count()); assertEquals(1, Regex(to).findAll(out).count())
        assertTrue(out.indexOf(from) < out.indexOf(to))
        assertTrue(saved.approvals.none { it!!.confirmationId in out })
        assertEquals(task, row.content); assertEquals(saved, read())
        assertEquals(task, request(null)); assertEquals(task, request(saved.copy(projectId = "B")))
        assertEquals(task, request(saved, scope.copy(bindingRevision = 2)))
        assertEquals(task, request(saved, message = row.copy(role = LLMMessage.Role.ASSISTANT)))
        assertEquals(task, request(saved, message = row.copy(imageParts = listOf(LLMMessage.ImagePart(byteArrayOf(0), "image/png")))))
        assertEquals(task, request(saved, message = row.copy(dbMessageId = "other")))
        change("/learn", ProjectLessons.Change.Undo); noPair(read())
        change("/learn ok $base t3 = $to"); assertTrue(mark in request(read()))
        change("/learn", ProjectLessons.Change.Forget(read().history.first())); noPair(read())
        change("/learn", ProjectLessons.Change.Clear); assertEquals(task, request(read()))
    }

    @Test fun independentTotalsAndMatchingTaskLabelsAreDifferentEvidence() {
        val disjoint = (1..3).map { lesson(it, false) } + (4..6).map { lesson(it, true) }
        val independent = book(disjoint)
        assertEquals(ProjectRanking.scores(book(), task), ProjectRanking.scores(independent, task))
        noPair(independent)
        assertTrue(mark in prompt(book()))
        assertTrue(mark in prompt(book(), "$base t4"))
        assertTrue(mark in prompt(book(), "请帮我$task！"))
        noPair(book(), "$base t3")
        val interleaved = (1..3).map { lesson(it, false) } + (3 downTo 1).map { lesson(it, true) }
        assertTrue(mark in prompt(book(interleaved)))
        val extra = book(three + pair(4))
        assertTrue("4 distinct task labels" in prompt(extra))
        assertTrue("3 distinct task labels" in prompt(extra.withdraw { it == 6 || it == 7 }))
    }

    @Test fun duplicatesReversedSignsOrCompetingPathsAreNotSuccessions() {
        val alternatives = listOf(pair(1) + pair(2) + pair(2), three.reversed(), three.take(4) + pair(3).reversed(),
            three + pair(4).reversed(), three + lesson(3, true), three + lesson(4, false, to),
            three + lesson(4, true, from), three + lesson(3, true, "http_request"),
            three + listOf(lesson(4, false), lesson(4, true, "http_request")),
            three + lesson(4, true).copy(topic = "$base t4 已修好", kind = LessonKind.FAIL),
            three + lesson(4, true).copy(topic = base, kind = LessonKind.FAIL),
            three + lesson(4, true).copy(topic = "$base  T３", kind = LessonKind.FAIL),
            three + lesson(1, true).copy(topic = task, value = "other"),
            three.map { if (it.kind == LessonKind.OK) it.copy(value = from) else it },
            three.map { it.copy(topic = base) })
        alternatives.forEach { noPair(book(it), tools = available + "http_request") }
        val weak = book(three + lesson(9, false, "other"))
        noPair(weak, "ｗｅｂ　js static-empty T９")
    }

    @Test fun sameContextAndEligibleLabelsOnly() {
        val ok = book()
        for (tools in listOf(emptySet(), setOf(from), setOf(to), setOf(from, "Browser_use"))) noPair(ok, tools = tools)
        for (query in listOf("$task 403", "$task 需要登录", "如果$task", "不是$task", "$task 已处理", "示例：$task",
            "$task\n继续", "继续", "Linux Python 缺少模块", "apk arm64 host-arch t6", "$base t0")) noPair(ok, query)
        val python = three.map { it.copy(topic = it.topic.replace(base, "python linux module-missing")) }
        noPair(book(three.take(4) + python.takeLast(2)))
        noPair(book(python), "Linux Python 缺少模块")
        noPair(book(three.map { if (it.value == to) it.copy(value = "spawn_agent") else it }), tools = available + "spawn_agent")
        assertTrue(mark in prompt(book(three + python)))
        assertEquals(mapOf(from to -3, to to 3), ProjectRanking.scores(ok, task))
        val fixed = listOf(from, "pinned", to)
        assertEquals(fixed.reversed(), ProjectRanking.reorder(fixed, ok, task, { it }, { it == "pinned" }).visible)
        assertEquals(fixed, ProjectRanking.reorder(fixed, ok.copy(ranking = RankingPolicy.SHADOW), task, { it }).visible)
    }

    @Test fun missingLegacyRevokedOrDuplicateApprovalsDoNotCount() {
        val saved = book()
        val approvals = saved.approvals
        val id = approvals.last()!!.confirmationId
        for (bad in listOf(null, approvals.first(), LessonApproval("invalid"), LessonApproval(UUID.nameUUIDFromBytes(id.toByteArray()).toString()))) {
            noPair(saved.copy(approvals = approvals.dropLast(1) + bad))
        }
        noPair(saved.copy(revokedIds = setOf(id)))
        val original = LessonSource("chat", "row")
        noPair(saved.copy(approvals = approvals.map { it!!.copy(source = original) }))
        noPair(saved.copy(approvals = approvals.dropLast(1) + LessonApproval(id, source = original), revokedSources = setOf(original)))
        noPair(saved.copy(ranking = RankingPolicy.SHADOW))
        noPair(saved.copy(ranking = RankingPolicy.BASELINE))
        noPair(book(three.dropLast(1)).copy(samples = List(64) { WebSample(to, true) }))
    }

    @Test fun noReminderReplayOrShiftedCheckpointMayReceiveAPair() {
        val textPart = com.openminis.app.data.model.AgentContentPart.Text(task)
        val row = LLMMessage(LLMMessage.Role.USER, task, contentParts = listOf(textPart), dbMessageId = "row")
        val turn = CommittedTurn("row", StoredTurnIntent(false, projectId = "A"), scope, semanticSource = task)
        val response = LLMMessage(LLMMessage.Role.ASSISTANT, "partial")
        val reminder = LLMMessage(LLMMessage.Role.USER, "<system-reminder>Resume</system-reminder>")
        val original = listOf(row)
        val saved = book()
        fun hasPair(history: List<LLMMessage>, checkpoint: List<LLMMessage>? = history,
                    committed: CommittedTurn = turn, plan: Boolean = false, tools: Set<String> = available): Boolean {
            val copy = committed.forRequest(history, scope, lessons = saved, available = tools,
                checkpointHistory = checkpoint, planMode = plan)
            return copy.any { m -> mark in m.content || m.contentParts.any { it is com.openminis.app.data.model.AgentContentPart.Text && mark in it.text } }
        }
        assertTrue(hasPair(original, listOf(row.copy())))
        assertFalse(hasPair(listOf(row, response, reminder)))
        assertFalse(hasPair(listOf(row, reminder)))
        assertFalse(hasPair(original, listOf(row, reminder)))
        assertFalse(hasPair(listOf(row, response)))
        assertFalse(hasPair(listOf(row, row)))
        assertFalse(hasPair(original, null))
        assertFalse(hasPair(original, emptyList()))
        assertFalse(hasPair(original, listOf(row.copy(content = "old"))))
        assertFalse(hasPair(original, listOf(row.copy(contentParts = listOf(textPart, textPart)))))
        assertFalse(hasPair(listOf(row.copy(contentParts = listOf(textPart, textPart))), original))
        assertFalse(hasPair(original, committed = turn.copy(semanticSource = null)))
        assertFalse(hasPair(original, committed = turn.copy(semanticSource = "rewritten")))
        assertFalse(hasPair(original, committed = turn.copy(intent = turn.intent.copy(readOnly = true))))
        val frame = TaskFrame(TaskFrame.Goal.DIAGNOSE, limits = setOf(TaskFrame.Limit.NO_PUSH))
        assertFalse(hasPair(original, committed = turn.copy(intent = turn.intent.copy(frame = frame))))
        assertFalse(hasPair(original, plan = true))
        for (tools in listOf(emptySet(), setOf(from), setOf(to))) {
            assertFalse(hasPair(original, tools = tools))
            assertNull(saved.hint(task, tools))
        }
    }

    @Test fun interveningEditsInvalidateThePreparedRequestBeforeDispatch() = runBlocking {
        fun read() = ProjectLessons.read(root, "A")
        fun change(edit: ProjectLessons.Change) = assertTrue(ProjectLessons.change(root, "A", read(), edit))
        for (action in listOf(ProjectLessons.Change.Undo, ProjectLessons.Change.Forget(three.first()),
            ProjectLessons.Change.Clear, ProjectLessons.Change.Rank(RankingPolicy.BASELINE),
            ProjectLessons.Change.Rank(RankingPolicy.SHADOW))) {
            change(ProjectLessons.Change.Clear)
            three.forEach { change(ProjectLessons.Change.Add(it)) }
            change(ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK))
            val before = read()
            assertTrue(mark in prompt(before))
            assertTrue(ProjectRanking.stillCurrent(before, "A") { read() })
            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            val changed = kotlinx.coroutines.CompletableDeferred<Unit>()
            val pending = async {
                started.complete(Unit)
                changed.await()
                if (ProjectRanking.stillCurrent(before, "A") { read() }) prompt(before) else null
            }
            started.await()
            change(action)
            changed.complete(Unit)
            assertNull(pending.await())
            noPair(read())
            assertFalse(ProjectRanking.stillCurrent(before, "A") { null })
            assertFalse(ProjectRanking.stillCurrent(before, "B") { error("wrong project read") })
            assertFalse(ProjectRanking.stillCurrent(before, "A") { before.copy(version = read().version) })
            assertFalse(ProjectRanking.stillCurrent(before, "A") { before.copy(approvals = before.approvals.reversed()) })
            assertTrue(ProjectRanking.stillCurrent(null, null) { error("disabled memory read") })
            val baseline = before.copy(ranking = RankingPolicy.BASELINE)
            assertTrue(ProjectRanking.stillCurrent(baseline, "A") { baseline })
        }
        Unit
    }

    @Test fun recheckRunsAfterLastSuspendingPreparationAndBeforeRequest() {
        val vm = com.openminis.app.ProductionSources.read("ui/chat/ChatViewModel.kt")
        val chain = vm.substringAfter("val requestScope = turnScope()\n                    awaitProjectContext()")
            .substringBefore("streamChatTurnOffloaded(")
        val gate = chain.indexOf("ProjectRanking.stillCurrent(book, requestScope.projectId)")
        assertTrue("feedback still used without a final version check", gate > chain.indexOf("reference?.survives(") && gate > 0)
        assertTrue(chain.substring(gate).contains("projectDefaults(requestScope)?.lessons"))
        assertTrue(chain.substring(gate).contains("requestScope != turnScope()"))
        assertTrue(chain.substring(gate).contains("committedTurn !== committed"))
        assertTrue(chain.indexOf("sentStamp = stamp") > gate)
        assertTrue(vm.contains("planMode = planMode) ?: history"))
    }

    @Test fun allSixFailureContextsRemainDisjointAndCheckTheRightCondition() {
        val scenarios = mapOf(
            "apk arm64 host-arch" to ("ARM64 本地构建 APK 报错 exec format error" to "host executable"),
            "apk x86_64 host-arch" to ("amd64 本地打包 APK 可执行文件格式错误" to "host executable"),
            "apk arm64 sdk-resource" to ("ARM64 本机编译 APK 报错 illegal map type" to "resource reader"),
            "apk x86_64 sdk-resource" to ("x86_64 本地构建 APK 不支持的资源表" to "resource reader"),
            "python linux module-missing" to ("Linux Python 缺少模块" to "interpreter"),
            base to (task to "rendering"),
        )
        for ((topic, matching) in scenarios) {
            val (bad, good) = if (topic == base) from to to else "file_glob" to "file_read"
            val tools = setOf(bad, good)
            val saved = book((1..3).flatMap { listOf(lesson(it, false, bad, topic), lesson(it, true, good, topic)) })
            for ((other, target) in scenarios) {
                val output = prompt(saved, target.first, tools)
                assertEquals("$topic: ${target.first} -> $output", topic == other, mark in output)
                if (topic == other) assertTrue(output, matching.second in output)
            }
            noPair(saved, "如果${matching.first}", tools)
            noPair(saved, "${matching.first} 现已解决", tools)
            noPair(saved, matching.first, setOf(good))
            noPair(saved, matching.first, setOf(bad))
        }
    }

    @Test fun feedbackOrderIsCheckedForEveryInterleavingOfThreePairs() {
        var visited = 0; var accepted = 0
        fun enumerate(rows: List<Lesson>, rest: List<Lesson>) {
            if (rest.isNotEmpty()) {
                rest.forEach { enumerate(rows + it, rest - it) }
                return
            }
            val ordered = (1..3).all { rows.indexOf(lesson(it, false)) < rows.indexOf(lesson(it, true)) }
            val result = mark in prompt(book(rows))
            assertEquals(rows.toString(), ordered, result)
            if (result) accepted++
            visited++
        }
        enumerate(emptyList(), three)
        assertEquals(720, visited); assertEquals(90, accepted)
    }
}

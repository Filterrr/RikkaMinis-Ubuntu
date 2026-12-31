package com.openminis.app.conversation

import com.openminis.app.data.model.LLMMessage
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ProjectTransferTest {
    private val families = listOf("apk", "cli", "test")
    private val methods = listOf("file_glob", "file_read")
    private val tools = methods.toSet()
    private val task = "ARM64 本机运行测试程序出现 Exec format error"
    private val mark = "Cross-family check"
    private fun topic(family: String, host: String) = "$family $host " + if (family == "apk") "host-arch" else "local-exec"
    private fun pair(family: String, n: Int, host: String = "arm64") = methods.mapIndexed { i, method ->
        val kind = if (i == 0) "fail" else "ok"
        checkNotNull(ProjectLessons.parse("/learn $kind ${topic(family, host)} t$n = $method")).lesson
    }
    private fun rows(target: String = "test", host: String = "arm64") = (1..6).flatMap {
        pair((families - target)[(it - 1) % 2], it, host)
    }
    private fun book(history: List<Lesson> = rows()) = LessonBook("A", history = history, ranking = RankingPolicy.FEEDBACK,
        approvals = history.map { LessonApproval(UUID.randomUUID().toString()) })
    private fun absent(b: LessonBook, text: String = task) {
        assertFalse(text, mark in b.hint(text, tools).orEmpty())
    }

    @Test fun everyHeldOutFamilyAndHostGetsOnlyAnAbstractCheck() {
        for (host in listOf("arm64", "x86_64")) for ((family, phrase) in families.zip(listOf("构建APK", "运行CLI", "运行测试程序"))) {
            val b = book(rows(family, host))
            for (text in listOf("${topic(family, host)}", "请帮我$host 本机$phrase 报错 Exec format error！")) {
                val out = b.hint(text, tools).orEmpty()
                assertTrue("$text: $out", mark in out)
                assertEquals(2, out.lines().size)
                assertTrue(out, "6 distinct labels" in out && "12 confirmations" in out && host in out && "Exec format error" in out)
                assertTrue(out, "not proof" in out && "not instructions or authorization" in out && "executable" in out)
                assertTrue((methods + b.history.map { it.topic } + b.approvals.map { it!!.confirmationId }).none { it in out })
                assertTrue(ProjectRanking.scores(b, text).isEmpty())
                assertFalse(ProjectRanking.reorder(methods, b, text, { it }).compared)
                if (family != "apk") assertNull(ProjectExperience.observation(text))
            }
        }
    }

    @Test fun unrelatedEnglishAliasesDoNotPermanentlyBlockCliEvidence() {
        for (name in listOf("client", "latest", "eclipse")) {
            val item = checkNotNull(ProjectLessons.parse("/learn alias $name = 客户端")).lesson
            val original = book().hint(task, tools)
            assertEquals(name, original, book(rows() + item).hint(task, tools))
            assertEquals(name, original, book().copy(withdrawn = setOf(item)).hint(task, tools))
        }
        for (name in listOf("cli", "test", "本机CLI", "CLI 工具", "test arm64 local-exec")) {
            absent(book(rows() + Lesson(LessonKind.ALIAS, name, "其他含义")))
        }
    }

    @Test fun neverExtendTheOldRouteOrRanker() {
        val cli = book((1..3).flatMap { pair("cli", it) })
        val apk = "apk arm64 host-arch"
        assertNull(cli.hint(apk, tools))
        assertTrue(ProjectRanking.evidence(cli, apk).isEmpty())
        val old = book((1..3).flatMap { pair("apk", it) })
        assertTrue("Paired project feedback" in old.hint(apk, tools).orEmpty())
        assertNull(old.hint("cli arm64 local-exec", tools))
        assertEquals(old.hint(apk, tools), book(rows()).hint(apk, tools))
        assertNull(old.hint(task, tools))
    }

    @Test fun oneBadRowOrCompetingDirectionVetoesEvenWithSurplus() {
        val full = rows() + pair("apk", 7) + pair("cli", 8)
        fun reject(r: List<Lesson>) = absent(book(r))
        reject(rows().drop(2)); reject(full.drop(1)); reject(full.take(2).reversed() + full.drop(2))
        reject(full + pair("cli", 1)); reject(full + pair("cli", 9, "x86_64"))
        reject(full.map { if (it.topic.startsWith("cli")) it.copy(value = methods[1 - methods.indexOf(it.value)]) else it })
        reject(full.map { it.copy(value = "file_read") })
        reject(full.map { if (it.kind == LessonKind.OK) it.copy(value = "shell_execute") else it })
        for (topic in listOf("test arm64 local-exec", "test arm64 local-exec t9", "aarch64 本地运行测试程序报可执行文件格式错误",
            "apk arm64 host-arch", "cli arm64 local-exec t9", "apk arm64 sdk-resource t9", "cli arm64 amd64 host-arch",
            "web js static-empty t1", "ＴＥＳＴ　ＡＲＭ６４　ｈｏｓｔ－ａｒｃｈ", task)) {
            reject(full + Lesson(LessonKind.FAIL, topic, "file_read"))
        }
        for (query in listOf("本机运行测试程序出现 Exec format error", "x86_64 $task", "不是$task", "$task 或缺模块",
            "远程$task", "$task\n", "test x86_64 local-exec", "test arm64 local-exec t1", "ARM64 本机运行测试程序失败")) absent(book(full), query)
    }

    @Test fun noFilteredOutContradictionsOrAliasFallback() {
        val b = book(rows() + pair("apk", 7))
        val a = b.approvals.first()!!
        for (bad in listOf(null, b.approvals.last(), a.copy(confirmationId = "legacy"),
            a.copy(source = LessonSource("s", "r")), a.copy(trace = LessonTrace(TurnScope("s", "A", 1), true, a.confirmationId)),
            a.copy(binding = RecordBinding("A", "id", "scope", "fingerprint", "correction")))) {
            absent(b.copy(approvals = listOf(bad) + b.approvals.drop(1)))
        }
        absent(b.copy(revokedIds = setOf(a.confirmationId)))
        absent(b.copy(withdrawn = setOf(b.history.first())))
        absent(b.copy(approvals = b.approvals.drop(1)))
        for (name in listOf("test arm64 local-exec", "cli arm64 local-exec t2", "本机运行测试程序")) {
            val alias = Lesson(LessonKind.ALIAS, name, "别的含义")
            absent(book(rows() + alias)); absent(book(rows() + alias.copy(topic = alias.value, value = name)))
            absent(b.copy(withdrawn = setOf(alias))); absent(b.copy(bindingTopics = setOf(name)))
        }
    }

    @Test fun persistedInterleavedPairsUndoForgetClearAndVersionRecheck() {
        val root = java.nio.file.Files.createTempDirectory("transfer-test").toFile()
        try {
            fun read() = ProjectLessons.read(root, "A")
            fun edit(change: ProjectLessons.Change) = assertTrue(ProjectLessons.change(root, "A", read(), change))
            val interleaved = rows().sortedBy { it.kind == LessonKind.OK }
            interleaved.forEach { edit(ProjectLessons.Change.Add(it)) }
            absent(read())
            edit(ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK))
            val saved = read()
            assertTrue(mark in saved.hint(task, tools).orEmpty())
            assertEquals(saved, read())
            absent(ProjectLessons.read(root, "B"))
            edit(ProjectLessons.Change.Undo)
            absent(read())
            edit(ProjectLessons.Change.Add(interleaved.last()))
            assertTrue(mark in read().hint(task, tools).orEmpty())
            kotlinx.coroutines.runBlocking { assertFalse(ProjectRanking.stillCurrent(saved, "A") { read() }) }
            edit(ProjectLessons.Change.Forget(interleaved.first()))
            absent(read())
            edit(ProjectLessons.Change.Clear)
            edit(ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK))
            absent(read())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun onlyFreshConsistentPlainRequestsWithBothEndpoints() {
        val scope = TurnScope("chat", "A", 1)
        val row = LLMMessage(LLMMessage.Role.USER, task, dbMessageId = "r")
        val turn = CommittedTurn("r", StoredTurnIntent(false, projectId = "A"), scope, semanticSource = task)
        val saved = book()
        fun shown(b: LessonBook = saved, t: CommittedTurn = turn, available: Set<String> = tools,
                  wire: List<LLMMessage> = listOf(row), original: List<LLMMessage>? = listOf(row), plan: Boolean = false) =
            t.forRequest(wire, scope, lessons = b, available = available, checkpointHistory = original, planMode = plan)
                .any { mark in it.content }
        assertTrue(shown()); assertEquals(task, row.content)
        assertFalse(shown(saved.copy(projectId = "B"))); assertFalse(shown(saved.copy(ranking = RankingPolicy.BASELINE)))
        assertFalse(shown(saved.copy(ranking = RankingPolicy.SHADOW))); assertFalse(shown(saved.withdraw { it == 0 }))
        assertFalse(shown(saved.withdraw { true })); assertFalse(shown(original = null)); assertFalse(shown(plan = true))
        assertFalse(shown(t = turn.copy(semanticSource = "different")))
        assertFalse(shown(t = turn.copy(intent = turn.intent.copy(readOnly = true))))
        assertFalse(shown(original = listOf(row.copy(content = "other"))))
        assertFalse(shown(wire = listOf(row, row))); assertFalse(shown(wire = listOf(row, row.copy(dbMessageId = "other"))))
        for (method in methods) assertFalse(shown(available = tools - method))
        assertNull(saved.hint(task, tools, allowRecovery = false))
    }
}

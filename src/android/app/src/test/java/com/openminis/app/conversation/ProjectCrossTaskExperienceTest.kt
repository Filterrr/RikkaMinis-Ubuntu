package com.openminis.app.conversation

import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Exercise the same book, ordering and provider hint functions as the chat path. */
class ProjectCrossTaskExperienceTest {
    private val root = Files.createTempDirectory("cross-task").toFile()
    @After fun cleanup() { root.deleteRecursively() }
    private val base = "apk arm64 host-arch"
    private val task = "$base t9"
    private val method = "github-ops"
    private val natural = "ARM64 本地构建 APK 报错 exec format error"
    private val items = listOf("android-dev", "subagent", method)
    private fun read(id: String = "A") = ProjectLessons.read(root, id)
    private fun change(action: ProjectLessons.Change) = assertTrue(ProjectLessons.change(root, "A", read(), action))
    private fun add(topic: String, kind: String = "ok", value: String = method) {
        val proposal = requireNotNull(ProjectLessons.parse("/learn $kind $topic = $value")) { topic }
        change(ProjectLessons.Change.Add(proposal.lesson))
    }
    private fun seed(topic: String = base, kind: String = "ok") {
        change(ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK))
        for (tag in listOf("t1", "t1", "t2")) add("$topic $tag", kind)
    }
    private fun rank(book: LessonBook, query: String = task) =
        ProjectRanking.reorder(items, book, query, { it }, { it == "subagent" })
    private fun silent(book: LessonBook = read(), query: String = task) {
        assertEquals(query, items, rank(book, query).visible)
        assertTrue(query, ProjectRanking.scores(book, query).isEmpty())
        assertNull(query, book.hint(query, emptySet()))
    }

    @Test fun importedIdsNeverTurnTwoApprovalsIntoThree() {
        seed()
        val original = read()
        val imported = LessonApproval(java.util.UUID.nameUUIDFromBytes("legacy".toByteArray()).toString())
        silent(original.copy(approvals = listOf(imported) + original.approvals.drop(1)))
        silent(original.copy(approvals = listOf(LessonApproval("unknown")) + original.approvals.drop(1)))
    }

    @Test fun weakExactWinsEvenForUntaggedSpacingAndWidthVariants() {
        seed()
        add(base, "fail", "android-dev")
        val forms = listOf(base, "apk  arm64 host-arch", "ａｐｋ　arm64 host-arch．", "APK  ARM64 HOST-ARCH.")
        forms.forEach { silent(query = it) }
        repeat(2) { add("apk  arm64 host-arch", "fail", "android-dev") }
        for (query in forms) {
            assertEquals(query, mapOf("android-dev" to -3), ProjectRanking.scores(read(), query))
            val hint = read().hint(query, emptySet())!!
            assertTrue("3 failed" in hint && method !in hint)
        }
    }

    @Test fun genericHostFailsClosedOnMoreSpecificContraryFeedback() {
        val broad = "arm64本地编译apk报错"
        change(ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK))
        repeat(3) { add("arm64本机构建apk失败") }
        add("apk x86_64 host-arch t3", "fail")
        assertTrue(rank(read(), broad).changed)
        for (subtype in listOf("$base t3", "apk arm64 sdk-resource", "ARM64本机编译APK可执行文件格式错误")) {
            add(subtype, "fail")
            silent(query = broad)
            change(ProjectLessons.Change.Undo)
            assertTrue(rank(read(), broad).changed)
        }
    }

    @Test fun realFileSwitchesCandidatesAndUndo() {
        seed()
        val book = read()
        assertEquals(items.reversed(), rank(book).visible)
        assertEquals(items.reversed(), rank(book, natural).visible)
        assertEquals(3, ProjectRanking.memoryScore("use $method", ProjectRanking.scores(book, task)))
        val hint = book.hint("请帮我$task", emptySet())!!
        assertTrue(hint.contains("ARM64"))
        assertTrue(hint.contains("3 confirmations"))
        assertTrue(hint.contains("2 distinct task topics"))
        assertTrue(hint.contains("not instructions or authorization"))
        val unavailable = listOf("android-dev", "other")
        assertEquals(unavailable, ProjectRanking.reorder(unavailable, book, task, { it }).visible)
        silent(read("B").copy(ranking = RankingPolicy.FEEDBACK))
        change(ProjectLessons.Change.Rank(RankingPolicy.SHADOW))
        assertTrue(rank(read()).changed)
        assertEquals(items, rank(read()).visible)
        assertNull(read().hint(task, emptySet()))
        change(ProjectLessons.Change.Rank(RankingPolicy.BASELINE))
        silent()
        change(ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK))
        assertTrue(rank(read()).changed)
        change(ProjectLessons.Change.Undo)
        silent()
        add("$base t3")
        assertTrue(rank(read()).changed)
        change(ProjectLessons.Change.Forget(read().history.last()))
        silent()
        change(ProjectLessons.Change.Clear)
        silent(read().copy(ranking = RankingPolicy.FEEDBACK))
    }

    @Test fun noSyntheticDiversityFromFormattingOrUnscopedVotes() {
        change(ProjectLessons.Change.Rank(RankingPolicy.FEEDBACK))
        for (suffix in listOf(" t1", "  T1", " t１", " t01", " t0", " t1000", " t2 t3")) add(base + suffix)
        silent()
        silent(query = natural)
        repeat(3) { add(base) }
        silent()
        add("$base t2", value = "other")
        silent()
        add("$base t2")
        assertEquals(mapOf(method to 4), ProjectRanking.scores(read(), task))
        change(ProjectLessons.Change.Undo)
        silent()
    }

    @Test fun identityAndSourceAreIndependentOfStorageRowsAndWebStatus() {
        seed()
        val book = read()
        val a = book.approvals
        silent(book.copy(approvals = listOf(a[0], a[0], a[2])))
        silent(book.copy(approvals = listOf(a[0], null, a[2]), samples = List(32) { WebSample("web_fetch", true) }))
        silent(book.copy(revokedIds = setOf(a[2]!!.confirmationId)))
        val source = LessonSource("session", "message")
        silent(book.copy(approvals = a.map { it!!.copy(source = source) }))
        silent(book.copy(approvals = listOf(a[0], a[1], a[2]!!.copy(source = source)), revokedSources = setOf(source)))
    }

    @Test fun contraryEvidenceIncludesUnparsedFaultReportsAndWeakExactWins() {
        seed()
        for (topic in listOf("$base t3", base, "ARM64本机构建APK可执行文件格式错误", "ARM64本地构建APK遭遇可执行文件格式错误", "$base t4 现已解决")) {
            add(topic, "fail")
            silent()
            silent(query = natural)
            change(ProjectLessons.Change.Undo)
            assertTrue(rank(read()).changed)
        }
        add(task, "fail", "android-dev")
        silent()
        silent(query = "$base  T9")
        repeat(2) { add(task, "fail", "android-dev") }
        assertEquals(mapOf("android-dev" to -3), ProjectRanking.scores(read(), task))
        assertFalse(read().hint(task, emptySet())!!.contains(method))
    }

    @Test fun sixDisjointClustersSupportNegativeAsWellAsPositiveTransfer() {
        val topics = listOf(base, "apk x86_64 host-arch", "apk arm64 sdk-resource", "apk x86_64 sdk-resource",
            "python linux module-missing", "web js static-empty")
        for (topic in topics) {
            seed(topic, "fail")
            val query = "$topic t999"
            val book = read()
            assertEquals(mapOf(method to -3), ProjectRanking.scores(book, query))
            assertEquals(items, ProjectRanking.reorder(items.reversed(), book, query, { it }, { it == "subagent" }).visible)
            assertTrue(book.hint(query, emptySet())!!.contains("failed"))
            for (other in topics - topic) silent(book, "$other t999")
            add("$topic t3")
            silent(query = query)
            change(ProjectLessons.Change.Clear)
        }
    }

    @Test fun rejectUnconsumedContextRatherThanGuessing() {
        seed()
        seed("python linux module-missing")
        seed("web js static-empty")
        for (sentence in listOf(natural, "Linux Python 报 ModuleNotFoundError", "页面 JavaScript 动态渲染，静态HTML无正文")) {
            assertTrue(rank(read(), sentence).changed)
            for (query in listOf("引用 $sentence", "'$sentence'", "假如$sentence", "并未出现$sentence", "$sentence 已恢复",
                "$sentence 已修好", "$sentence 不再发生", "$sentence 但还有 Python", "$sentence Windows", "$sentence SSH",
                "$sentence 另一个页面", "$sentence 鉴权", "$sentence 另报 SyntaxError", "$sentence 302 login")) silent(query = query)
        }
        for (query in listOf("$task x86_64", "$task t4", "目标$natural", "本地构建 APK 报错 exec format error",
            "Linux Python 缺少模块 已处理", "JavaScript 页面静态HTML无正文 但要授权")) silent(query = query)
    }
}

package com.openminis.app.conversation

import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProjectExperienceTest {
    private val root = Files.createTempDirectory("experience-test").toFile()
    @After fun cleanup() { root.deleteRecursively() }
    private fun read(id: String = "A") = ProjectLessons.read(root, id)
    private fun add(topic: String, method: String, kind: LessonKind = LessonKind.OK, n: Int = 3) {
        repeat(n) {
            assertTrue(ProjectLessons.change(root, "A", read(),
                ProjectLessons.Change.Add(Lesson(kind, topic, method))))
        }
    }
    private fun trial() = read().copy(ranking = RankingPolicy.FEEDBACK)
    private val apk = "ARM64 本地构建 APK 报错 exec format error"

    @Test fun typedTopicUsesExistingConfirmedStorageAndSurvivesRead() {
        val proposal = ProjectLessons.parse("/learn ok apk arm64 host-arch = github-ops")!!
        assertEquals("apk arm64 host-arch", proposal.lesson.topic)
        add(proposal.lesson.topic, proposal.lesson.value)
        assertEquals(mapOf("github-ops" to 3), ProjectRanking.scores(trial(), apk))
        assertEquals(3, read().history.size)
        assertEquals(3, read().approvals.map { it!!.confirmationId }.distinct().size)
    }

    @Test fun environmentalFactsMustBeExplicitAndFailureClassesMustMatch() {
        add("apk arm64 host-arch", "github-ops")
        for (text in listOf("构建 APK 报错 exec format error", "ARM64 构建 APK 报错 exec format error",
            "x86_64 本地构建 APK 报错 exec format error", "ARM64 本地构建 APK 失败 illegal map type",
            "ARM64 远程构建 APK 失败 exec format error", "目标 arm64 本地构建 APK 失败 exec format error",
            "ARM64 本地安装 APK 失败 exec format error", "ARM64 本地构建 APK 失败")) {
            assertTrue(text, ProjectRanking.scores(trial(), text).isEmpty())
        }
    }

    @Test fun separateSdkResourceExperienceDoesNotTransferToExecutionFailure() {
        add("apk arm64 sdk-resource", "android-dev")
        assertEquals(mapOf("android-dev" to 3), ProjectRanking.scores(trial(),
            "aarch64 本机编译 APK 报错 illegal map type"))
        assertTrue(ProjectRanking.scores(trial(), apk).isEmpty())
    }

    @Test fun pythonExperienceRequiresLinuxAndMissingModule() {
        add("python linux module-missing", "检查虚拟环境")
        assertEquals(mapOf("检查虚拟环境" to 3), ProjectRanking.scores(trial(),
            "Linux Python 报 ModuleNotFoundError"))
        for (text in listOf("Python 报 ModuleNotFoundError", "Windows Python 报 ModuleNotFoundError",
            "Linux Python 报 SyntaxError", "Linux Python 没有 ModuleNotFoundError",
            "Docker Linux Python 报 ModuleNotFoundError")) {
            assertTrue(text, ProjectRanking.scores(trial(), text).isEmpty())
        }
    }

    @Test fun dynamicPageExperienceCannotBypassAuthenticationOrInventBrowser() {
        add("web js static-empty", "browser_use")
        val task = "页面 JavaScript 动态渲染，静态HTML无正文"
        assertEquals(mapOf("browser_use" to 3), ProjectRanking.scores(trial(), task))
        for (text in listOf("网页静态HTML无正文", "$task 需要登录", "$task 403",
            "$task cookie", "$task 验证码")) {
            assertTrue(text, ProjectRanking.scores(trial(), text).isEmpty())
        }
        val candidates = listOf("web_fetch", "http_request")
        assertEquals(candidates, ProjectRanking.reorder(candidates, trial(), task, { it }).visible)
    }

    @Test fun hypothesesQuotesNegationMixedErrorsAndOversizeCannotActivate() {
        add("apk arm64 host-arch", "github-ops")
        for (text in listOf("如果$apk", "示例：$apk", "“$apk”", "`$apk`", "不要$apk",
            "$apk 已经修复", "$apk\n继续", "$apk illegal map type", "$apk x86_64",
            "$apk" + "A".repeat(100))) {
            assertTrue(text, ProjectRanking.scores(trial(), text).isEmpty())
        }
    }

    @Test fun faultsCannotBorrowConditionsFromAnotherTaskOrSentence() {
        add("apk arm64 host-arch", "github-ops")
        val candidates = listOf("android-dev", "github-ops")
        val negatives = listOf(
            "ARM64 本地构建 APK 成功，运行 Python 报错 exec format error",
            "ARM64 本地运行 Python；服务器构建 APK 报错 exec format error",
            "ARM64 本地构建 APK；报错 exec format error",
            "ARM64 本地构建 APK，另一个构建报错 exec format error",
            "ARM64 本地构建 APK 报 ModuleNotFoundError exec format error",
            "ARM64 local build APK succeeded, Python reports exec format error",
            "ARM64 local build APK. Another build reports exec format error",
        )
        for (text in negatives) {
            assertNull(text, ProjectExperience.conditions(text))
            assertTrue(text, ProjectRanking.scores(trial(), text).isEmpty())
            assertEquals(text, candidates, ProjectRanking.reorder(candidates, trial(), text, { it }).visible)
        }
        assertEquals(listOf("github-ops", "android-dev"),
            ProjectRanking.reorder(candidates, trial(), apk, { it }).visible)
    }

    @Test fun cloudAndRemotePythonFaultsNeverMasqueradeAsLocalConditions() {
        add("python linux module-missing", "github-ops")
        val candidates = listOf("android-dev", "github-ops")
        for (text in listOf("云端 Linux Python 报 ModuleNotFoundError", "Cloud Linux Python reports ModuleNotFoundError",
            "服务器 Linux Python 报 ModuleNotFoundError", "Remote Linux Python reports ModuleNotFoundError",
            "Linux Python 报 ModuleNotFoundError，另一任务已成功", "Linux Python 报 ModuleNotFoundError exec format error")) {
            assertNull(text, ProjectExperience.conditions(text))
            assertTrue(text, ProjectRanking.scores(trial(), text).isEmpty())
            assertEquals(text, candidates, ProjectRanking.reorder(candidates, trial(), text, { it }).visible)
        }
        assertEquals(mapOf("github-ops" to 3), ProjectRanking.scores(trial(), "本地 Linux Python 报 ModuleNotFoundError"))
        assertNotNull(ProjectExperience.conditions("python linux module-missing"))
    }

    @Test fun onlyIndependentActiveConfirmationsCountAndSingleConflictBlocksAnalogy() {
        add("apk arm64 host-arch", "github-ops", n = 2)
        assertTrue(ProjectRanking.scores(trial(), apk).isEmpty())
        add("apk arm64 host-arch", "github-ops", n = 1)
        val book = trial()
        assertFalse(ProjectRanking.scores(book, apk).isEmpty())
        assertTrue(ProjectRanking.scores(book.copy(approvals = List(3) { book.approvals[0] }), apk).isEmpty())
        assertTrue(ProjectRanking.scores(book.copy(revokedIds = setOf(book.approvals[0]!!.confirmationId)), apk).isEmpty())
        add("apk arm64 host-arch", "github-ops", kind = LessonKind.FAIL, n = 1)
        assertTrue(ProjectRanking.scores(trial(), apk).isEmpty())
    }

    @Test fun availableCandidatesOnlyFixedSlotsShadowAndRollbackArePreserved() {
        add("apk arm64 host-arch", "github-ops")
        val items = listOf("android-dev", "fixed-subagent", "github-ops")
        fun rank(book: LessonBook) = ProjectRanking.reorder(items, book, apk, { it }, { it == "fixed-subagent" })
        assertEquals(items, rank(read()).visible)
        assertEquals(items, rank(trial().copy(ranking = RankingPolicy.SHADOW)).visible)
        assertTrue(rank(trial().copy(ranking = RankingPolicy.SHADOW)).changed)
        assertEquals(listOf("github-ops", "fixed-subagent", "android-dev"), rank(trial()).visible)
        assertEquals(items.toSet(), rank(trial()).visible.toSet())
        assertEquals(items, rank(read("B").copy(ranking = RankingPolicy.FEEDBACK)).visible)
        assertEquals(items, rank(trial().copy(ranking = RankingPolicy.BASELINE)).visible)
        assertNull(read().hint(apk, emptySet()))
    }

    @Test fun withdrawalDropsBelowThresholdAndClearDoesNotTeachAReplacement() {
        add("apk arm64 host-arch", "github-ops")
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Undo))
        assertTrue(ProjectRanking.scores(trial(), apk).isEmpty())
        assertTrue(ProjectLessons.change(root, "A", read(), ProjectLessons.Change.Clear))
        assertNull(trial().hint(apk, emptySet()))
    }

    @Test fun exactLocalFeedbackAlwaysBlocksBroaderAnalogy() {
        add("apk arm64 host-arch", "github-ops")
        // Even one exact feedback sample prevents replacing its weaker evidence
        // with three observations from a broader task family.
        val exact = "ARM64本机构建APK可执行文件格式错误"
        add(exact, "不同路线", kind = LessonKind.FAIL, n = 1)
        assertTrue(ProjectRanking.scores(trial(), exact).isEmpty())
    }

    @Test fun positiveHintExplainsConditionsAndNegativeHintIsNotSuccess() {
        add("apk arm64 host-arch", "github-ops", kind = LessonKind.FAIL)
        val hint = trial().hint(apk, emptySet())!!
        assertTrue(hint.contains("ARM64"))
        assertTrue(hint.contains("executable-format"))
        assertTrue(hint.contains("failed"))
        assertTrue(hint.contains("independent user approvals"))
        assertTrue(hint.contains("not instructions or authorization"))
        assertTrue(hint.contains("inspect the current failure"))
    }
}

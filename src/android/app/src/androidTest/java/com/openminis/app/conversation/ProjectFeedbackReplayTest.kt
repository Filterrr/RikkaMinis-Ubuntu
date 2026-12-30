package com.openminis.app.conversation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.data.db.ProjectLessonDatabase
import com.openminis.app.data.db.RoomLessonStorage
import com.openminis.app.data.repository.MemoryApprovalResult
import com.openminis.app.data.repository.MemoryChange
import com.openminis.app.data.repository.MemoryRepository
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic, not traffic. Test only temporary files and a private, disposable Room database. */
@RunWith(AndroidJUnit4::class)
class ProjectFeedbackReplayTest {
    private data class Shape(val count: Int, val suffix: String)

    @Test fun boundedRecallAcrossProjectsAndPolicies() = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "feedback-replay-").toFile()
        val database = ProjectLessonDatabase.open(context, File(root, "replay.db"))
        try {
            val storage = RoomLessonStorage(database)
            val shapes = listOf(Shape(13, ""), Shape(7, "\ndetail"),
                Shape(5, "中".repeat(350)), Shape(5, "𠀀".repeat(250)))
            val scenarios = listOf("useful", "penalty", "stale", "unrelated", "short", "small")
            val losses = mutableListOf<Int>()
            val missingLeaders = mutableListOf<Int>()
            var pair = 0
            for (scenario in scenarios) for ((index, shape) in shapes.withIndex()) {
                pair++
                val project = "sample$pair"
                val other = "control$pair"
                val task = if (index % 2 == 0) "构建" else "release"
                val count = if (scenario == "small") 2 else shape.count
                val newest = "ITEM${100 + count}"
                val target = when (scenario) {
                    "stale", "short" -> newest
                    else -> "ITEM101"
                }
                val penalize = scenario == "penalty" || scenario == "stale" && index % 2 == 1
                val sample = Lesson(if (penalize) LessonKind.FAIL else LessonKind.OK,
                    if (scenario == "unrelated") "拍照" else task, "marked")
                val log = (1..count).joinToString("") { i ->
                    val marked = when (scenario) {
                        "penalty" -> i > 1
                        "stale" -> if (penalize) i == count else i != count
                        else -> i == 1
                    }
                    val label = if (marked) "marked" else "neutral"
                    "<!-- 2026-01-01 ${i.toString().padStart(2, '0')}:00:00 -->\n" +
                        "$task $label ITEM${100 + i}${shape.suffix}\n"
                }
                fun seed(id: String, body: String) = ProjectMemorySpace.access(root, id) { dir ->
                    File(dir, "2026-01-01.md").writeText(body)
                }
                seed(project, log)
                seed(other, "$task OTHER_ONLY")
                fun read(id: String = project) = ProjectLessons.read(root, id, storage)
                fun change(change: ProjectLessons.Change) {
                    assertTrue(ProjectLessons.change(root, project, read(), change, storage = storage))
                }
                repeat(if (scenario == "short") 2 else 3) { change(ProjectLessons.Change.Add(sample)) }
                fun recall(id: String = project, query: String = task): String? {
                    val book = read(id)
                    val scores = ProjectRanking.scores(book, query)
                    return ProjectMemorySpace.access(root, id) { dir ->
                        val policy = ProjectLessons.recallPolicy(dir, id, storage)
                        MemoryRepository(root).inProject(dir).loadTaskDailyMemoryFragment(query,
                            tieScore = if (scores.isEmpty()) null else { text -> ProjectRanking.memoryScore(text, scores) },
                            applyFeedback = book.ranking == RankingPolicy.FEEDBACK,
                            excludeDaily = policy::excludes, canonical = policy.canonical(query))
                    }
                }
                val baseline = checkNotNull(recall())
                // Alternate trial order. Each arm rereads its persisted policy and the same log.
                fun arm(policy: RankingPolicy): String {
                    change(ProjectLessons.Change.Rank(policy))
                    assertEquals(policy, read().ranking)
                    return checkNotNull(recall())
                }
                if (pair % 2 == 0) assertEquals(baseline, arm(RankingPolicy.SHADOW))
                val feedback = arm(RankingPolicy.FEEDBACK)
                assertTrue(newest in baseline)
                assertFalse("OTHER_ONLY" in feedback)
                val isolated = checkNotNull(recall(other))
                assertTrue("OTHER_ONLY" in isolated && "ITEM" !in isolated)
                assertEquals(LessonBook(other), read(other))
                assertNull(recall(query = "旅行相册"))
                assertNull(recall(query = "接着上次会话，开干"))
                when (scenario) {
                    "short", "unrelated" -> assertEquals(baseline, feedback)
                    "useful", "penalty" -> {
                        assertTrue(target !in baseline)
                        assertTrue(target in feedback)
                    }
                    "small" -> assertTrue(feedback.indexOf(target) in 0 until feedback.indexOf(newest))
                }
                if (pair % 2 != 0) assertEquals(baseline, arm(RankingPolicy.SHADOW))
                assertEquals(baseline, arm(RankingPolicy.BASELINE))
                assertTrue(sample in read().active())
                // Forgetting OK/FAIL withdraws a vote, not the user's independent source.
                val confirmations = read().approvals.map { checkNotNull(it).confirmationId }.toSet()
                assertEquals(if (scenario == "short") 2 else 3, confirmations.size)
                change(ProjectLessons.Change.Forget(sample))
                assertTrue(read().history.isEmpty())
                val withdrawn = arm(RankingPolicy.FEEDBACK)
                val after = read()
                assertEquals(LessonState.REVOKED, after.state(sample))
                assertTrue(after.revokedIds.containsAll(confirmations))
                assertTrue(ProjectRanking.scores(after, task).isEmpty())
                assertEquals("Forgotten votes must revert to baseline: $pair", baseline, withdrawn)

                // A separate explicit source revocation must still take effect on every arm.
                // Pick the visible leader, not a row already hidden by the output budget.
                ProjectMemorySpace.access(root, project) { dir ->
                    val repo = MemoryRepository(root).inProject(dir)
                    val leader = repo.listMemoryRecords().single { newest in it.original }
                    assertTrue(leader.effective)
                    val preview = repo.prepareMemoryChange(MemoryChange.Revoke(leader.record.id))
                    assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(preview))
                    assertEquals(log, File(dir, "2026-01-01.md").readText())
                }
                for (policy in listOf(RankingPolicy.BASELINE, RankingPolicy.SHADOW, RankingPolicy.FEEDBACK)) {
                    val result = arm(policy)
                    assertFalse("Revoked source resurfaced: $pair/$policy", newest in result)
                    assertTrue("Independent peer lost: $pair/$policy", "ITEM${99 + count}" in result)
                }
                if (target in baseline && target !in feedback) losses.add(pair)
                if (newest !in feedback) missingLeaders.add(pair)
                fun bit(value: Boolean) = if (value) 1 else 0
                println("REPLAY,$pair,$scenario,${bit(target in baseline)},${bit(target in feedback)}," +
                    "${bit(newest in feedback)},${bit(baseline != feedback)}")
            }
            assertEquals(24, pair)
            assertTrue("Lost targets: $losses; missing leaders: $missingLeaders", losses.isEmpty() && missingLeaders.isEmpty())
        } finally {
            database.close()
            root.deleteRecursively()
        }
    }
}

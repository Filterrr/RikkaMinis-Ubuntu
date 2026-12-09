package com.openminis.app.artifacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [P0-artifacts] 单文件回滚决策 —— 这是"不许假回滚"的最后一道闸。
 *
 * 所有 REJECT 分支都必须有测试：冲突、内容不可用、路径不安全、会话在写、
 * 未提供前置哈希。漏一条，UI 就会在某个罕见的时序里覆盖用户数据。
 */
class SelectiveRollbackTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val sha = "a".repeat(64)
    private val other = "b".repeat(64)

    private fun request(
        expected: String? = sha,
        target: String? = other,
        available: Boolean = true,
        safe: Boolean = true,
        busy: Boolean = false,
    ) = SelectiveRollback.Request(expected, target, available, safe, busy)

    @Test
    fun `normal rollback is allowed`() {
        assertEquals(SelectiveRollback.Verdict.ALLOW, SelectiveRollback.decide(request()).verdict)
    }

    @Test
    fun `missing current sha is refused instead of blind overwrite`() {
        val decision = SelectiveRollback.decide(request(expected = null))
        assertEquals(SelectiveRollback.Verdict.MISSING_PRECONDITION, decision.verdict)
    }

    @Test
    fun `expired target content is refused`() {
        val decision = SelectiveRollback.decide(request(available = false))
        assertEquals(SelectiveRollback.Verdict.CONTENT_UNAVAILABLE, decision.verdict)
    }

    @Test
    fun `unsafe path is refused before anything else`() {
        val decision = SelectiveRollback.decide(request(safe = false))
        assertEquals(SelectiveRollback.Verdict.UNSAFE_PATH, decision.verdict)
    }

    @Test
    fun `busy session is refused`() {
        val decision = SelectiveRollback.decide(request(busy = true))
        assertEquals(SelectiveRollback.Verdict.SESSION_BUSY, decision.verdict)
    }

    @Test
    fun `same sha is a no-op allow not conflict`() {
        val decision = SelectiveRollback.decide(request(expected = sha, target = sha))
        assertEquals(SelectiveRollback.Verdict.ALLOW, decision.verdict)
    }

    @Test
    fun `absent file is an explicit restore path`() {
        val decision = SelectiveRollback.decide(
            request(expected = SelectiveRollback.Request.ABSENT),
        )
        assertEquals(SelectiveRollback.Verdict.ALLOW_CREATE, decision.verdict)
    }

    @Test
    fun `malformed digests are refused`() {
        assertEquals(
            SelectiveRollback.Verdict.MISSING_PRECONDITION,
            SelectiveRollback.decide(request(expected = "xyz")).verdict,
        )
        assertEquals(
            SelectiveRollback.Verdict.CONTENT_UNAVAILABLE,
            SelectiveRollback.decide(request(target = "xyz")).verdict,
        )
    }

    @Test
    fun `verifyCurrent detects drift and absence`() {
        val file = tmp.newFile("a.txt")
        file.writeText("one")
        val real = ArtifactTreeScan.hashOf(file)!!
        assertTrue(SelectiveRollback.verifyCurrent(file, real))
        file.writeText("two")
        assertFalse(SelectiveRollback.verifyCurrent(file, real))
        assertTrue(SelectiveRollback.verifyCurrent(file, SelectiveRollback.Request.ABSENT) == false)
        file.delete()
        assertTrue(SelectiveRollback.verifyCurrent(file, SelectiveRollback.Request.ABSENT))
    }
}

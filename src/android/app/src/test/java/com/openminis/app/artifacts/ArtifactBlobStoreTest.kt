package com.openminis.app.artifacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * [P0-artifacts] Blob 存储 + 版本链规划。
 *
 * 重点不是"能存能读"，而是**不许假成功**：超限不存、重复不重写、
 * 版本链不跳号、父版本不符直接冲突。
 */
class ArtifactBlobStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    @Test
    fun `store deduplicates identical content`() {
        val store = ArtifactBlobStore(tmp.newFolder("blobs"))
        val bytes = "hello".toByteArray()
        val first = store.store(bytes)
        val second = store.store(bytes)
        assertTrue(first is ArtifactBlobStore.Outcome.Stored)
        assertTrue(second is ArtifactBlobStore.Outcome.Duplicate)
        assertEquals(sha(bytes), (second as ArtifactBlobStore.Outcome.Duplicate).sha256)
        assertTrue(store.read(sha(bytes))!!.contentEquals(bytes))
    }

    @Test
    fun `store refuses over-limit content and does not write it`() {
        val store = ArtifactBlobStore(tmp.newFolder("blobs"), maxBlobBytes = 4)
        val outcome = store.store("12345".toByteArray())
        assertTrue(outcome is ArtifactBlobStore.Outcome.TooLarge)
        assertFalse(store.has((outcome as ArtifactBlobStore.Outcome.TooLarge).sha256))
        assertNull(store.read(outcome.sha256))
    }

    @Test
    fun `refFor uses two-level fanout and rejects bad digest`() {
        val store = ArtifactBlobStore(tmp.newFolder("blobs"))
        val digest = sha("x".toByteArray())
        assertEquals("${digest.substring(0, 2)}/$digest", store.refFor(digest))
        try {
            store.refFor("zz")
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun `storeFile copies content and reads back`() {
        val store = ArtifactBlobStore(tmp.newFolder("blobs"))
        val src = tmp.newFile("a.txt")
        src.writeText("content-内容")
        val outcome = store.storeFile(src)
        assertTrue(outcome is ArtifactBlobStore.Outcome.Stored)
        val digest = (outcome as ArtifactBlobStore.Outcome.Stored).sha256
        assertEquals("content-内容", String(store.read(digest)!!, Charsets.UTF_8))
    }

    @Test
    fun `planner appends first version and sequential versions`() {
        val first = ArtifactVersionPlanner.plan(null, null, sha("a".toByteArray()))
        assertTrue(first is ArtifactVersionPlanner.Decision.Append)
        assertEquals(1, (first as ArtifactVersionPlanner.Decision.Append).seq)

        val head = ArtifactVersionPlanner.Head("v1", 1, sha("a".toByteArray()))
        val second = ArtifactVersionPlanner.plan(head, head.id, sha("b".toByteArray()))
        assertTrue(second is ArtifactVersionPlanner.Decision.Append)
        assertEquals(2, (second as ArtifactVersionPlanner.Decision.Append).seq)
        assertEquals("v1", second.parentId)
    }

    @Test
    fun `planner reuses head on identical content`() {
        val digest = sha("same".toByteArray())
        val head = ArtifactVersionPlanner.Head("v2", 2, digest)
        val decision = ArtifactVersionPlanner.plan(head, "v2", digest.uppercase())
        assertTrue(decision is ArtifactVersionPlanner.Decision.Reuse)
        assertEquals("v2", (decision as ArtifactVersionPlanner.Decision.Reuse).head.id)
    }

    @Test
    fun `planner refuses when parent does not match head`() {
        val head = ArtifactVersionPlanner.Head("v2", 2, sha("a".toByteArray()))
        val decision = ArtifactVersionPlanner.plan(head, "v1", sha("b".toByteArray()))
        assertTrue(decision is ArtifactVersionPlanner.Decision.Conflict)
    }

    @Test
    fun `planner refuses parent on a brand new artifact`() {
        val decision = ArtifactVersionPlanner.plan(null, "ghost", sha("a".toByteArray()))
        assertTrue(decision is ArtifactVersionPlanner.Decision.Conflict)
    }
}

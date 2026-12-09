package com.openminis.app.artifacts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [P0-artifacts-fix] 空文件是合法内容。
 *
 * 原来的 `has()` 要求 `length() > 0`，于是 0 字节文件的 blob 永远被判成
 * "内容不可用"：不能预览、不能回滚，而且 `store()` 每次当没存过重写一遍。
 * 新建的空日志/空占位符在成果中心里会显示成 EXPIRED —— 用户点回滚会被告知
 * "内容不可用"，而磁盘上那个文件明明就是空的。
 */
class ArtifactBlobStoreEmptyFileTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `an empty file round trips through the blob store`() {
        val store = ArtifactBlobStore(tmp.newFolder("artifacts"))
        val empty = ByteArray(0)

        val stored = store.store(empty)
        assertTrue("storing an empty file must succeed", stored is ArtifactBlobStore.Outcome.Stored)

        val sha = store.sha256(empty)
        assertTrue("an empty blob must count as present", store.has(sha))

        val readBack = store.read(sha)
        assertTrue("an empty blob must be readable", readBack != null)
        assertTrue("and it must still be empty", readBack!!.isEmpty())
    }

    @Test
    fun `a zero byte file on disk is readable back as zero bytes`() {
        val store = ArtifactBlobStore(tmp.newFolder("artifacts"))
        val src = File(tmp.newFolder("src"), "empty.md").also { it.writeText("") }
        val stored = store.storeFile(src)
        assertTrue(stored is ArtifactBlobStore.Outcome.Stored)
        val sha = store.sha256(src)
        assertTrue(store.has(sha))
        assertTrue(store.read(sha)!!.isEmpty())
    }

    @Test
    fun `a sha with no blob is still reported missing`() {
        val store = ArtifactBlobStore(tmp.newFolder("artifacts"))
        // 合法格式但从未写入的 sha。
        val absent = "0".repeat(64)
        assertFalse(store.has(absent))
    }
}

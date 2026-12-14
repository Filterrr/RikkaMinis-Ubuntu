package com.openminis.app.artifacts

import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * [P0-artifacts] 内容寻址的 Blob 存储：`<root>/<sha 前2位>/<sha>`。
 *
 * 为什么不用文件路径当主键：同一个文件在两个会话、三次运行里内容一样，
 * 存三份就是三倍空间；按 SHA-256 存一份，版本表只引用摘要。这套思路和
 * `backup/BackupBlobStore` 一致，但那个是备份暂存区（整包导出后要打包），
 * 这里是应用私有、长期驻留的成果库，两者生命周期不同，不能共用目录。
 *
 * 三条硬规则：
 *  1. 写 blob 永远先写临时文件再原子改名 —— 进程被杀不会留下"看起来存在
 *     但内容截断"的 blob；
 *  2. 超过 [maxBlobBytes] 的文件**不写**，抛 [TooLarge]，调用方把版本标
 *     EXPIRED。不允许"存了元数据就假装内容在"；
 *  3. 重复内容直接复用，不重写。
 */
class ArtifactBlobStore(
    root: File,
    private val maxBlobBytes: Long = DEFAULT_MAX_BLOB_BYTES,
) {
    private val blobsRoot = File(root, "blobs")

    /** Serialize publication of a version with GC, even for dedup hits and remote tool processes. */
    internal suspend fun <T> withPublicationLock(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        publicationMutex.withLock {
            val root = checkNotNull(blobsRoot.parentFile)
            check(root.isDirectory || root.mkdirs())
            check(!java.nio.file.Files.isSymbolicLink(root.toPath()))
            RandomAccessFile(File(root, ".publication.lock"), "rw").use { lockFile ->
                lockFile.channel.lock().use { block() }
            }
        }
    }

    sealed interface Outcome {
        data class Stored(val sha256: String, val size: Long) : Outcome
        /** 内容已经在库里，没重写。 */
        data class Duplicate(val sha256: String, val size: Long) : Outcome
        /** 超限不存；调用方必须标 EXPIRED/UNVERIFIED，不能当内容可取。 */
        data class TooLarge(val sha256: String, val size: Long) : Outcome
    }

    class TooLarge(val size: Long, val limit: Long) :
        IOException("artifact blob too large: $size bytes (limit $limit)")

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).let { digest ->
            buildString(digest.size * 2) {
                for (b in digest) append("%02x".format(b.toInt() and 0xFF))
            }
        }

    fun sha256(file: File): String = file.inputStream().use { sha256(it) }

    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
        return buildString(digest.digestLength * 2) {
            for (b in digest.digest()) append("%02x".format(b.toInt() and 0xFF))
        }
    }

    /** blob 的相对引用（存进 DB 的 `blob_ref`），不是绝对路径。 */
    fun refFor(sha: String): String {
        val normalized = normalizeSha(sha) ?: throw IllegalArgumentException("bad sha256: $sha")
        return "${normalized.substring(0, 2)}/$normalized"
    }

    fun fileFor(sha: String): File {
        val normalized = normalizeSha(sha) ?: throw IllegalArgumentException("bad sha256: $sha")
        return File(File(blobsRoot, normalized.substring(0, 2)), normalized)
    }

    /**
     * blob 是否在库里。
     *
     * [P0-artifacts-fix] 判据是 `isFile`，**不是** `length() > 0`。
     * 原来要求长度大于 0，于是空文件（0 字节）永远被判成"内容不可用"：
     * 空文件版本不能回滚、不能预览，而且 `store()` 每次都当没存过重写一遍。
     * 空文件是合法内容（新建的空日志、空占位符），SHA-256 也照常算得出。
     */
    fun has(sha: String): Boolean {
        val normalized = normalizeSha(sha) ?: return false
        // Another store instance or process may have collected an orphan since last access.
        return fileFor(normalized).isFile
    }

    /**
     * 以 [bytes] 的内容入库。内容相同直接复用（返回 Duplicate）。
     * 超限抛 [TooLarge] —— 调用点必须捕获并降级，不许吞掉当成功。
     */
    fun store(bytes: ByteArray): Outcome {
        val sha = sha256(bytes)
        if (bytes.size.toLong() > maxBlobBytes) return Outcome.TooLarge(sha, bytes.size.toLong())
        if (has(sha)) return Outcome.Duplicate(sha, bytes.size.toLong())
        val target = fileFor(sha)
        val parent = target.parentFile ?: throw IOException("no blob parent for $sha")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("cannot create $parent")
        val tmp = File.createTempFile(".minis-blob-", ".tmp", parent)
        try {
            tmp.outputStream().use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            // 原子改名：同一目录内的 rename 在 Linux 上原子；目标已存在时
            // 说明另一个线程刚写完同样内容，直接接受。
            if (!tmp.renameTo(target)) {
                if (!target.isFile) throw IOException("cannot publish blob $sha")
            }
            return Outcome.Stored(sha, bytes.size.toLong())
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** 从文件入库，边读边算摘要，不把整个文件读进内存。 */
    fun storeFile(file: File): Outcome {
        if (!file.isFile) throw IOException("not a file: ${file.path}")
        val size = file.length()
        val sha = sha256(file)
        if (size > maxBlobBytes) return Outcome.TooLarge(sha, size)
        if (has(sha)) return Outcome.Duplicate(sha, size)
        val target = fileFor(sha)
        val parent = target.parentFile ?: throw IOException("no blob parent for $sha")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("cannot create $parent")
        val tmp = File.createTempFile(".minis-blob-", ".tmp", parent)
        try {
            file.inputStream().use { input ->
                tmp.outputStream().use { out -> input.copyTo(out, 64 * 1024); out.fd.sync() }
            }
            if (!tmp.renameTo(target)) {
                if (!target.isFile) throw IOException("cannot publish blob $sha")
            }
            return Outcome.Stored(sha, size)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** 读回 blob 内容；不在库里返回 null（**不**回退去读原文件）。 */
    fun read(sha: String): ByteArray? {
        val f = fileFor(sha)
        if (!f.isFile) return null
        return try {
            f.readBytes()
        } catch (e: IOException) {
            null
        }
    }

    private fun normalizeSha(raw: String): String? {
        val trimmed = raw.trim().lowercase()
        if (trimmed.length != 64) return null
        if (!trimmed.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return trimmed
    }

    companion object {
        private val publicationMutex = Mutex()
        /** 单文件 256MB 上限：超过只记元数据，内容标 EXPIRED。和备份包同量级。 */
        const val DEFAULT_MAX_BLOB_BYTES = 256L * 1024L * 1024L
    }
}

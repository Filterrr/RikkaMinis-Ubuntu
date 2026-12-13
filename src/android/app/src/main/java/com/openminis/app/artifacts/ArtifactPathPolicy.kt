package com.openminis.app.artifacts

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * [P0-artifacts] 受管路径策略 —— 纯 JVM，可单测。
 *
 * 这套东西守的是"成果/回滚只能碰会话 workspace 或项目根里的普通文件"。
 * 光看字符串里有没有 `..` 不够：符号链接能把 `workspace/a/b` 指到
 * `/data/data/.../shared_prefs`；硬链接能让"回滚"写到另一个文件的 inode 上。
 * 所以策略分两层：
 *  1. [normalizeRelative]：纯字符串层，拒绝绝对路径、`..`、NUL、反斜杠；
 *  2. [resolveWithin]：文件系统层，逐段检查**不允许任何符号链接**，
 *     再做 canonical 包含校验（双保险，防 canonical 缓存/竞态）。
 *
 * 为什么直接禁符号链接而不是"解析后判断是否在根内"：会话 workspace 里出现
 * 符号链接本身就不是正常产物（shell 能建，但 App 自己的文件工具从不建），
 * 允许它等于把"边界判断"变成一场和攻击者的竞速。禁掉最省事也最硬。
 */
object ArtifactPathPolicy {

    const val MAX_REL_PATH_CHARS = 1024
    const val MAX_SEGMENT_CHARS = 255

    /** 纯字符串归一化：返回 `a/b/c` 这种相对路径；非法返回 null。 */
    fun normalizeRelative(raw: String): String? {
        if (raw.isEmpty() || raw.length > MAX_REL_PATH_CHARS) return null
        if (raw.startsWith("/") || raw.startsWith("\\")) return null
        if (raw.contains('\u0000')) return null
        // 反斜杠在 Linux 是合法文件名字符，但在跨端分享/预览里会被当成
        // 目录分隔符，两边理解不一致就是越界的起点。统一拒绝。
        if (raw.contains('\\')) return null
        // Windows 盘符 / UNC 形式，一律不认。
        if (raw.length >= 2 && raw[1] == ':') return null

        val out = ArrayList<String>(8)
        for (segment in raw.split('/')) {
            when (segment) {
                "", "." -> continue
                ".." -> {
                    // 不允许"先下去再爬回来"这种写法：即使归一化后仍在根内，
                    // 它也意味着调用方在做路径运算，这正是最容易出错的地方。
                    return null
                }
                else -> {
                    if (segment.length > MAX_SEGMENT_CHARS) return null
                    if (segment.isBlank()) return null
                    out += segment
                }
            }
        }
        if (out.isEmpty()) return null
        return out.joinToString("/")
    }

    /**
     * 把 [relative] 解析成 [base] 之下的真实文件。
     *
     * 返回 null 表示：路径非法、有任何一段是符号链接、或 canonical 结果
     * 不在 base 之内。**不会**因为"文件还不存在"而失败 —— 新建文件的第一段
     * 写之前它当然不存在；父目录必须存在且合法。
     */
    fun resolveWithin(base: File, relative: String): File? {
        val normalized = normalizeRelative(relative) ?: return null
        val baseCanonical = try {
            base.canonicalFile
        } catch (e: IOException) {
            return null
        }
        if (!baseCanonical.isDirectory) return null

        var current = baseCanonical
        val segments = normalized.split('/')
        for ((index, segment) in segments.withIndex()) {
            val next = File(current, segment)
            if (Files.isSymbolicLink(next.toPath())) return null
            val isLast = index == segments.lastIndex
            if (isLast) {
                // 最后一段允许不存在；但若存在，必须是普通文件（不跟随链接）。
                if (java.nio.file.Files.exists(next.toPath(), LinkOption.NOFOLLOW_LINKS) && !next.isFile) return null
            } else {
                if (!next.isDirectory) return null
                if (Files.isSymbolicLink(next.toPath())) return null
            }
            current = next
        }

        val resolvedCanonical = try {
            current.canonicalFile
        } catch (e: IOException) {
            return null
        }
        if (resolvedCanonical == baseCanonical) return null
        val prefix = baseCanonical.path + File.separator
        if (!resolvedCanonical.path.startsWith(prefix)) return null
        return resolvedCanonical
    }

    /**
     * 相对路径的"根段"检查。
     *
     * [P2-project-space-fix] 项目根的相对路径以**项目 id 开头**
     * （`<projectId>/a/b.md`），不再是 `projects/<id>/...` —— 全局项目根目录
     * 本身就是 `/var/minis/projects`，再套一层 `projects/` 会让 PRoot 挂载
     * 点变成 `/var/minis/projects/projects`。
     */
    fun matchesRootKind(rootKind: ArtifactRootKind, relative: String): Boolean {
        val normalized = normalizeRelative(relative) ?: return false
        return when (rootKind) {
            ArtifactRootKind.SESSION_WORKSPACE -> true
            // 项目根：必须至少两段（<id>/<file>），单段说明调用方只给了 id。
            ArtifactRootKind.PROJECT_ROOT -> normalized.contains('/')
        }
    }

    /**
     * [P2-project-space] 解析一个**目录**（项目根）。和 [resolveWithin] 的区别
     * 只有一条：最后一段允许且必须是目录。
     *
     * 为什么单独开一个函数而不是放宽 [resolveWithin]：那个函数的"最后一段
     * 必须是普通文件"是回滚/编辑的安全条款（拿一个目录当文件写就是数据
     * 事故）。把两种语义塞进一个函数，迟早有人靠改参数把回滚也变成"可以
     * 写目录"。这里名字不同、语义不同，调用点一眼能看出意图。
     *
     * 同样逐段禁符号链接，并要求最终 canonical 结果在 base 之内。
     */
    fun resolveDirectoryWithin(base: File, relative: String): File? {
        val normalized = normalizeRelative(relative) ?: return null
        val baseCanonical = try {
            base.canonicalFile
        } catch (e: IOException) {
            return null
        }
        if (!baseCanonical.isDirectory) return null

        var current = baseCanonical
        for (segment in normalized.split('/')) {
            val next = File(current, segment)
            if (Files.isSymbolicLink(next.toPath())) return null
            if (!next.isDirectory) return null
            current = next
        }
        if (current == baseCanonical) return null
        val resolved = try {
            current.canonicalFile
        } catch (e: IOException) {
            return null
        }
        val prefix = baseCanonical.path + File.separator
        if (!resolved.path.startsWith(prefix)) return null
        return resolved
    }

    /** 预览/编辑画布共用的文本上限：512KB，和现有 FilePreviewScreen 一致。 */
    const val MAX_EDITABLE_TEXT_BYTES = 512L * 1024L

    /**
     * 二进制判定：含 NUL 或非法 UTF-8 解码就按二进制处理，只读不编辑。
     *
     * [P2-artifact-utf8] 只取前 8KB 采样时，边界可能正好切在一个多字节字符
     * 中间（"中" 是 3 字节，8192 不是 3 的倍数）。那是**采样截断**，不是
     * 文件有问题：原来把它判成二进制，9000 字节的纯中文文本直接不能编辑。
     * 现在允许样本末尾残留一个不完整但前缀合法的序列，只在"确实是非法
     * 编码"时返回 false。
     */
    fun looksTextual(bytes: ByteArray, sampleLimit: Int = 8 * 1024): Boolean {
        val n = minOf(bytes.size, sampleLimit)
        for (i in 0 until n) {
            if (bytes[i] == 0.toByte()) return false
        }
        val decoder = Charsets.UTF_8.newDecoder()
        val input = java.nio.ByteBuffer.wrap(bytes, 0, n)
        val output = java.nio.CharBuffer.allocate(n)
        val result = try {
            decoder.decode(input, output, false)
        } catch (e: Exception) {
            return false
        }
        if (result.isError) return false
        val remaining = input.remaining()
        if (remaining == 0) return true
        // 完整文件末尾还有残字节 = 真·非法编码；只有"样本被截断"才放行，
        // 并且残字节必须是合法多字节序列的前缀。
        if (n >= bytes.size) return false
        return remaining <= 3 && isUtf8SequencePrefix(bytes, n - remaining, n)
    }

    /** [P2-artifact-utf8] 判断 [from, to) 是否是某个 UTF-8 字符的合法前缀。 */
    private fun isUtf8SequencePrefix(bytes: ByteArray, from: Int, to: Int): Boolean {
        if (from >= to) return false
        val lead = bytes[from].toInt() and 0xFF
        val expected = when {
            lead in 0xC2..0xDF -> 2
            lead in 0xE0..0xEF -> 3
            lead in 0xF0..0xF4 -> 4
            else -> return false
        }
        val available = to - from
        if (available >= expected) return false
        for (i in from + 1 until to) {
            if (bytes[i].toInt() and 0xC0 != 0x80) return false
        }
        return true
    }
}

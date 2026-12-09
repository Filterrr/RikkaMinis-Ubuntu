package com.openminis.app.artifacts

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * [P0-artifacts] 受管树清单与 diff —— 纯 JVM，无 Android/无 Room。
 *
 * 这是 C 级来源（`SCAN_DIFF`）的核心：shell/终端/后台 job 写文件时，文件
 * 工具的事务层完全不知情。唯一能说"这次运行产生了什么"的办法就是运行前后
 * 各扫一次清单，用内容哈希比对。
 *
 * 三条不许松的口子：
 *  1. **不按 mtime 猜**。同长度、同秒修改的 mtime 比较会漏（历史教训），
 *     必须算 SHA-256；
 *  2. **扫描必须有预算**。大 workspace 扫不完就返回 [Completeness.PARTIAL]，
 *     并且写清楚哪部分没扫到 —— 不许把"没扫到"当"没变化"；
 *  3. **不许跟随符号链接**。链接指到哪就是读到哪，那是越界。
 */
object ArtifactTreeScan {

    const val DEFAULT_MAX_FILES = 5_000
    const val DEFAULT_MAX_BYTES = 256L * 1024L * 1024L
    const val DEFAULT_MAX_DEPTH = 24

    /** 明确排除的目录：缓存/版本库元数据，扫了也没意义，还拖慢。 */
    private val EXCLUDED_DIR_NAMES = setOf(
        ".git", "node_modules", "__pycache__", ".gradle", ".idea",
        ".traces", ".minis-trash", "venv", ".venv", "target", "build",
    )

    enum class Completeness { COMPLETE, PARTIAL }

    data class Entry(
        val relPath: String,
        val sha256: String,
        val size: Long,
        val mode: Int,
    )

    data class Snapshot(
        val root: File,
        val entries: Map<String, Entry>,
        val completeness: Completeness,
        /** 为什么是 PARTIAL：超预算/读失败，原样给人看。 */
        val notes: List<String>,
    )

    fun scan(
        root: File,
        maxFiles: Int = DEFAULT_MAX_FILES,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        hasher: (File) -> String? = { file -> hashOf(file) },
    ): Snapshot {
        val notes = mutableListOf<String>()
        val entries = LinkedHashMap<String, Entry>()
        if (!root.isDirectory) {
            return Snapshot(root, entries, Completeness.PARTIAL, listOf("root is not a directory: ${root.path}"))
        }
        var files = 0
        var bytes = 0L
        var truncated = false

        fun walk(dir: File, prefix: String, depth: Int) {
            if (truncated) return
            if (depth > maxDepth) {
                truncated = true
                notes += "max depth $maxDepth reached under ${prefix.ifEmpty { "." }}"
                return
            }
            val children = try {
                dir.listFiles()
            } catch (e: SecurityException) {
                notes += "unreadable directory ${prefix.ifEmpty { "." }}: ${e.message}"
                truncated = true
                return
            } ?: run {
                notes += "cannot list directory ${prefix.ifEmpty { "." }}"
                truncated = true
                return
            }
            for (child in children.sortedBy { it.name }) {
                if (truncated) return
                // 任何符号链接都不跟随：链接目标可能在受管根之外。
                if (Files.isSymbolicLink(child.toPath())) {
                    notes += "skipped symbolic link ${prefix}${child.name}"
                    continue
                }
                if (child.isDirectory) {
                    if (child.name in EXCLUDED_DIR_NAMES) continue
                    walk(child, "$prefix${child.name}/", depth + 1)
                    continue
                }
                if (!child.isFile) {
                    notes += "skipped non-regular file ${prefix}${child.name}"
                    continue
                }
                if (files >= maxFiles) {
                    truncated = true
                    notes += "file budget $maxFiles exhausted"
                    return
                }
                val size = child.length()
                if (bytes + size > maxBytes) {
                    truncated = true
                    notes += "byte budget $maxBytes exhausted at ${prefix}${child.name}"
                    return
                }
                val sha = try {
                    hasher(child)
                } catch (e: IOException) {
                    notes += "read failed ${prefix}${child.name}: ${e.message}"
                    truncated = true
                    null
                }
                if (sha == null) continue
                files += 1
                bytes += size
                entries["$prefix${child.name}"] = Entry(
                    relPath = "$prefix${child.name}",
                    sha256 = sha,
                    size = size,
                    mode = if (Files.isExecutable(child.toPath())) 0b001 else 0,
                )
            }
        }

        walk(root, "", 0)
        return Snapshot(
            root = root,
            entries = entries,
            completeness = if (truncated) Completeness.PARTIAL else Completeness.COMPLETE,
            notes = notes,
        )
    }

    fun hashOf(file: File): String? = try {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    } catch (e: IOException) {
        null
    }

    /**
     * 前后清单 diff。只产出 ADD / MODIFY / DELETE；**不猜重命名**——
     * 同内容两路径就是"删一个加一个"，让用户自己判断，比自动配错强。
     */
    data class Diff(
        val added: List<Entry>,
        val modified: List<Pair<Entry, Entry>>, // (before, after)
        val deleted: List<Entry>,
        val completeness: Completeness,
        val notes: List<String>,
    ) {
        val changeCount: Int get() = added.size + modified.size + deleted.size
        val isEmpty: Boolean get() = changeCount == 0
    }

    fun diff(before: Snapshot, after: Snapshot): Diff {
        val added = ArrayList<Entry>()
        val modified = ArrayList<Pair<Entry, Entry>>()
        val deleted = ArrayList<Entry>()
        for ((path, entry) in after.entries) {
            val old = before.entries[path]
            if (old == null) {
                added += entry
            } else if (!old.sha256.equals(entry.sha256, ignoreCase = true)) {
                modified += old to entry
            }
        }
        for ((path, entry) in before.entries) {
            if (path !in after.entries) deleted += entry
        }
        val complete =
            before.completeness == Completeness.COMPLETE && after.completeness == Completeness.COMPLETE
        val notes = before.notes + after.notes
        return Diff(
            added = added.sortedBy { it.relPath },
            modified = modified.sortedBy { it.first.relPath },
            deleted = deleted.sortedBy { it.relPath },
            completeness = if (complete) Completeness.COMPLETE else Completeness.PARTIAL,
            notes = notes,
        )
    }

    /** 普通文件、不跟随链接、在根内 —— 回滚/编辑前的最后一次物理校验。 */
    fun isSafeRegularFile(root: File, relPath: String): Boolean {
        val resolved = ArtifactPathPolicy.resolveWithin(root, relPath) ?: return false
        return resolved.isFile && !Files.isSymbolicLink(resolved.toPath())
    }

    /**
     * [P0-artifacts-fix] 「本次清单里没有」能不能当「文件被删了」的证据。
     *
     * 只有**完整**扫描才有资格说"这个路径真的不在了"。预算用尽、深度超限、
     * 目录读失败都会把结果标成 PARTIAL —— 那种情况下没扫到只是没扫到。
     * 这个判定单独抽成函数，是为了让"扫描不完整时不许删"这条规则能被
     * 单元测试直接钉住，而不是埋在 UI 编排里靠人读代码。
     */
    fun missingMeansDeleted(completeness: Completeness): Boolean =
        completeness == Completeness.COMPLETE

    fun existsNoFollow(root: File, relPath: String): Boolean {
        val resolved = ArtifactPathPolicy.resolveWithin(root, relPath) ?: return false
        return Files.exists(resolved.toPath(), LinkOption.NOFOLLOW_LINKS)
    }
}

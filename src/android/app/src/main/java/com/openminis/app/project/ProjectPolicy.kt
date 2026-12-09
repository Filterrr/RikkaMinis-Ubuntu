package com.openminis.app.project

import java.io.File

/**
 * [P2-project-space] 项目的纯逻辑：校验、工作目录解析、提示词片段。
 *
 * 为什么单独一个文件而不是塞进 ProjectStore（那个要碰 Room）：
 * 这些规则是"不许假报"的那一半 —— 名字多长、目录能不能逃出 workspace、
 * 片段超没超预算。它们必须能在裸 JVM 上穷举，和 DB 一点关系都没有。
 */
object ProjectPolicy {

    const val MAX_NAME_CHARS = 80
    const val MAX_DESCRIPTION_CHARS = 8_000

    /**
     * 项目说明注入提示词的字节上限。8KB ≈ 2.6K 中文字符，比 memory rollup
     * 的 12KB 更紧：项目说明是用户手写的一次性上下文，写成 20KB 说明这个
     * 项目本身就失控了。超出**截断并显式说明截了多少**，不许静默丢。
     */
    const val MAX_PROMPT_BYTES = 8 * 1024

    /** 项目名：非空、去首尾空白后不超过上限、不含换行。 */
    fun normalizeName(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.length > MAX_NAME_CHARS) return null
        if (trimmed.any { it == '\n' || it == '\r' || it == '\u0000' }) return null
        return trimmed
    }

    fun normalizeDescription(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        return if (trimmed.length > MAX_DESCRIPTION_CHARS) {
            trimmed.substring(0, MAX_DESCRIPTION_CHARS)
        } else {
            trimmed
        }
    }

    /**
     * 工作目录子路径。v1 只允许 `projects/<id>` 这种单层名字，**不接受**
     * 调用方传任意路径：方案已定 v1 不新增 bind mount，项目根就是会话
     * workspace 下的一个子目录，路径由 id 推导而不是由用户输入。
     *
     * 返回值是相对路径（`projects/<id>`），交给
     * [com.openminis.app.artifacts.ArtifactPathPolicy] 复核。
     */
    fun workspaceSubdir(projectId: String): String? {
        val cleaned = projectId.trim()
        if (cleaned.isEmpty()) return null
        // id 只接受字母数字和短横线/下划线：它是目录名的一部分，出现点号或
        // 斜杠就意味着调用方在拼路径 —— 这正是越界的起点。
        if (!cleaned.all { it.isLetterOrDigit() || it == '-' || it == '_' }) return null
        if (cleaned.length > 64) return null
        return "projects/$cleaned"
    }

    /** 项目根解析：会话 workspace 之内的 `projects/<id>`。 */
    fun resolveProjectRoot(sessionWorkspace: File, projectId: String): File? {
        val subdir = workspaceSubdir(projectId) ?: return null
        val base = try {
            sessionWorkspace.canonicalFile
        } catch (e: Exception) {
            return null
        }
        if (!base.isDirectory) return null
        // 项目根是**目录**，用目录语义的解析器：文件语义的 resolveWithin
        // 会把"最后一段是目录"判成不安全（那条判断是给回滚用的，不能放宽）。
        return com.openminis.app.artifacts.ArtifactPathPolicy.resolveDirectoryWithin(base, subdir)
    }

    /**
     * 生成提示词片段。
     *
     * 关键决定：**这个片段不受 memory 开关门控**。项目说明是会话配置（用户
     * 明确指定"这个会话属于什么项目"），不是记忆内容；memory 关掉就把项目
     * 上下文一起丢掉，会让模型完全不知道自己在哪个项目里干活。这与
     * `planMode` 片段的处理一致（配置类片段不走 memory 门）。
     *
     * 超预算时截断并写明截断量 —— 模型知道"还有内容没给你"，比它以为
     * 这就是全部要好。
     */
    fun promptFragment(
        name: String,
        description: String?,
        memoryEnabled: Boolean,
    ): String? {
        val desc = description?.trim()
        val header = buildString {
            append("# Project: ")
            append(name)
            if (!memoryEnabled) {
                // 项目本身有记忆开关。关掉要说清：用户可以理解"为什么模型不记得
                // 上次讨论"，而不是以为记忆坏了。
                append("（本会话记忆已关闭）")
            }
            append("\n")
        }
        if (desc.isNullOrEmpty()) return header.trimEnd()

        val budget = MAX_PROMPT_BYTES - header.toByteArray(Charsets.UTF_8).size
        if (budget <= 0) {
            return "$header\n(project description omitted: no budget left after the header)"
        }
        val bytes = desc.toByteArray(Charsets.UTF_8)
        if (bytes.size <= budget) return header + "\n" + desc

        // 按 UTF-8 字节截断且不切坏字符：先粗切，再回退到合法边界。
        var cut = budget.coerceAtMost(bytes.size)
        while (cut > 0 && (bytes[cut - 1].toInt() and 0xC0) == 0x80) cut -= 1
        // 回退到起始字节之前，避免把多字节序列的头部留下却没身体。
        if (cut > 0 && (bytes[cut - 1].toInt() and 0x80) != 0) cut -= 1
        val kept = String(bytes, 0, cut, Charsets.UTF_8)
        val dropped = bytes.size - kept.toByteArray(Charsets.UTF_8).size
        return "$header\n$kept\n\n(project description truncated: $dropped bytes of ${bytes.size} not included)"
    }
}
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

    /**
     * [P2-project-space-fix] 项目根是**全局**目录，不是会话 workspace 的子目录。
     *
     * 原来的设计把项目根放在 `<session workspace>/projects/<id>`，而每个会话
     * 的 workspace 是独立目录 —— 同一个项目在两个会话里指向两个不同物理目录，
     * "项目固定绑定工作目录"这条根本不成立，跨会话看不到任何东西。
     *
     * 现在项目根落在 `<filesDir>/minis-global/projects/<id>`，并在 PRoot 里
     * 挂成 `/var/minis/projects/<id>`，所有会话共享同一个物理目录。
     */
    const val GLOBAL_PROJECTS_SUBDIR = "minis-global/projects"

    /** PRoot 里的项目根前缀。 */
    const val PROJECT_LINUX_ROOT = "/var/minis/projects"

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
     * [P-project-defaults] 项目默认思考强度归一化。
     *
     * 存的是 `ThinkingLevel.name`（"HIGH"），读的时候大小写不敏感
     * （parseOrNull，iOS 的包是小写）—— 认不出来的值一律当"没配"返回
     * null，**绝不**抛异常，也绝不把脏字符串原样写进库里。
     */
    fun normalizeThinkingLevel(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        return com.openminis.app.data.model.ThinkingLevel.parseOrNull(trimmed)?.name
    }

    /**
     * 项目目录名（就是 id）。id 由 UUID 生成，这里再做一次白名单校验：
     * 它会被拼进路径，出现点号或斜杠就意味着调用方在拼路径 —— 那正是越界
     * 的起点。
     *
     * 返回值是**单段目录名**，不是 `projects/<id>`。跨会话共享的语义要求
     * 目录直接挂在全局根下，多一层 `projects/` 只会让 PRoot 挂载点变复杂。
     */
    fun workspaceSubdir(projectId: String): String? {
        val cleaned = projectId.trim()
        if (cleaned.isEmpty()) return null
        if (!cleaned.all { it.isLetterOrDigit() || it == '-' || it == '_' }) return null
        if (cleaned.length > 64) return null
        return cleaned
    }

    /** 全局项目根（host File），不创建目录 —— 创建是显式动作。 */
    fun projectRootDir(filesDir: File, projectId: String): File? {
        val subdir = workspaceSubdir(projectId) ?: return null
        return File(File(filesDir, GLOBAL_PROJECTS_SUBDIR), subdir)
    }

    /** PRoot 里看到的项目根路径，例如 `/var/minis/projects/<id>`。 */
    fun projectLinuxPath(projectId: String): String? {
        val subdir = workspaceSubdir(projectId) ?: return null
        return "$PROJECT_LINUX_ROOT/$subdir"
    }

    /**
     * 项目根解析：**必须已存在**才返回（路径策略逐段禁符号链接）。
     *
     * 和 [projectRootDir] 的区别：那个只拼路径，这个做安全复核。调用方
     * 要读/写项目里的文件，一律走这个。
     */
    fun resolveProjectRoot(filesDir: File, projectId: String): File? {
        val base = File(filesDir, GLOBAL_PROJECTS_SUBDIR)
        val subdir = workspaceSubdir(projectId) ?: return null
        return com.openminis.app.artifacts.ArtifactPathPolicy
            .resolveDirectoryWithin(base, subdir)
    }

    /**
     * 确保项目目录存在并返回它。**只**在明确需要落盘时调用
     * （新建项目、第一次往项目里写东西）—— 列表页不该顺手建空目录。
     */
    fun ensureProjectRoot(filesDir: File, projectId: String): File? {
        val dir = projectRootDir(filesDir, projectId) ?: return null
        val base = File(filesDir, GLOBAL_PROJECTS_SUBDIR).also { it.mkdirs() }
        if (!base.isDirectory) return null
        if (!dir.isDirectory && !dir.mkdirs()) return null
        // 建完再走一次安全复核：确认没有人在中间放了个符号链接。
        return resolveProjectRoot(filesDir, projectId)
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
        projectId: String? = null,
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
            // [P2-project-space-fix] 告诉模型项目根在哪。不写这一行，模型
            // 只会往当前会话 workspace 里写，同一项目的另一个会话看不见。
            projectId?.let { id -> projectLinuxPath(id)?.let { append("工作目录：$it\n") } }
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

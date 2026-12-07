package com.openminis.app.conversation

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage

/**
 * [P0-working-memory] 主 agent 的跨压缩工作记忆。
 *
 * 问题的本质：主链路的 compact 是「把历史交给 LLM 摘要一次，然后用摘要替换原文」。
 * 第一次压缩还能保住细节，第二次就是「摘要的摘要」，第三次再摘要 —— 信息按
 * 指数衰减。子 agent 早就有 [com.openminis.app.tools.SubagentWorkingMemory]
 * 解决这个问题（裁剪时把关键事实、死路、锚点重新注入），主 agent 却一直裸奔。
 *
 * 这里的做法与子 agent 一致，额外加一条主 agent 才需要的保证：**记忆跨多次
 * 压缩存活**。LLM 摘要会被下一次压缩再次摘要掉，所以工作记忆不能塞进摘要里，
 * 必须由代码确定性地产出、独立持久化，每轮当作独立片段重新注入。
 *
 * 原则（照抄子 agent 那条，很重要）：纯提取，不调模型、不猜。块里每一行都是
 * 对历史原文的引用，所以工作记忆永远不可能凭空造出一个事实。
 *
 * 记忆分两类：
 *  - 累积型（session memory）：用户明确要求、关键约束、已确认事实、文件锚点、
 *    死路。这些跨压缩、跨轮次一直有效，落到磁盘上。
 *  - 一次性（compaction notes）：本次压缩丢掉了什么，只影响当前上下文。
 */
object WorkingMemory {

    const val HEADER = "[working memory — 跨压缩保留，非猜测，均为原文引用]"

    /** 落盘文件名（会话 workspace 下）。 */
    const val FILE_NAME = "WORKING_MEMORY.md"

    const val LINUX_PATH = "/var/minis/workspace/.learnings/" + FILE_NAME

    // 硬上限：这一块每轮都要进 prompt，必须是常数级成本。
    private const val MAX_CONSTRAINTS = 8
    private const val MAX_FACTS = 8
    private const val MAX_FAILED = 5
    private const val MAX_ANCHORS = 10
    private const val MAX_OPEN = 6
    private const val MAX_LINE = 200
    private const val MAX_RENDERED_CHARS = 2_400

    /** 路径类锚点：能在磁盘上重开的引用，比任何描述都省 token。 */
    private val PATH_RE = Regex("""/(?:var/minis|root|tmp|data|sdcard)/[^\s"'<>)\]]{2,200}""")

    /**
     * 用户明确说「必须 / 不要 / always / never」这类约束的行。
     * 中英都覆盖 —— 用户用中文提要求时不能被漏掉。
     */
    private val CONSTRAINT_MARKERS = listOf(
        "必须", "务必", "一定要", "不要", "不能", "禁止", "别",
        "记住", "以后都", "下次", "默认",
        "must ", "always ", "never ", "do not ", "don't ", "required",
        "important:", "rule:",
    )

    private val FAILURE_PREFIXES = listOf(
        "error", "failed", "failure", "traceback", "exception",
        "no such file", "command not found", "permission denied", "timed out",
    )

    private val OPEN_MARKERS = listOf(
        "todo", "to do", "待办", "未完成", "next step", "next:", "remaining",
        "还需", "待处理", "尚未",
    )

    /** 一条持久化的记忆。全部字段都是原文引用。 */
    data class Memory(
        val constraints: List<String> = emptyList(),
        val facts: List<String> = emptyList(),
        val failedRoutes: List<String> = emptyList(),
        val anchors: List<String> = emptyList(),
        val openItems: List<String> = emptyList(),
    ) {
        val isEmpty: Boolean
            get() = constraints.isEmpty() && facts.isEmpty() &&
                failedRoutes.isEmpty() && anchors.isEmpty() && openItems.isEmpty()

        /** 与 [other] 合并，去重且保序（新的在前）。 */
        fun mergedWith(other: Memory): Memory = Memory(
            constraints = (other.constraints + constraints).distinct().take(MAX_CONSTRAINTS),
            facts = (other.facts + facts).distinct().take(MAX_FACTS),
            failedRoutes = (other.failedRoutes + failedRoutes).distinct().take(MAX_FAILED),
            anchors = (other.anchors + anchors).distinct().take(MAX_ANCHORS),
            openItems = (other.openItems + openItems).distinct().take(MAX_OPEN),
        )
    }

    /**
     * 从一段历史里提取记忆。[messages] 既可以是「即将被压缩掉的那一段」
     * （用于补齐本次压缩丢掉的细节），也可以是整段活跃历史（用于重建磁盘记忆）。
     */
    fun extract(messages: List<LLMMessage>): Memory {
        val constraints = mutableListOf<String>()
        val facts = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val anchors = linkedSetOf<String>()
        val open = mutableListOf<String>()

        for (msg in messages.asReversed()) {
            // 工具结果以 contentParts 挂在消息上（Role 只有 user/assistant），
            // 所以两个分支都要扫 contentParts，不能按 role 分流。
            if (msg.role == LLMMessage.Role.USER) {
                // 用户的话是约束与需求的唯一权威来源，逐行扫。
                for (line in meaningfulLines(msg.content)) {
                    if (constraints.size < MAX_CONSTRAINTS && looksLikeConstraint(line) &&
                        !constraints.contains(line)
                    ) {
                        constraints += clip(line)
                    }
                    for (m in PATH_RE.findAll(line)) {
                        if (anchors.size < MAX_ANCHORS) anchors += m.value
                    }
                }
            } else {
                val text = assistantText(msg)
                if (text.isNotBlank()) {
                    for (line in meaningfulLines(text)) {
                        if (facts.size < MAX_FACTS && !isNoise(line) && !facts.contains(line)) {
                            facts += clip(line)
                        }
                        if (open.size < MAX_OPEN && looksOpen(line) && !open.contains(line)) {
                            open += clip(line)
                        }
                    }
                    for (m in PATH_RE.findAll(text)) {
                        if (anchors.size < MAX_ANCHORS) anchors += m.value
                    }
                }
            }

            // 工具结果：错误是「死路」的证据，成功输出里的路径是锚点。
            for (part in msg.contentParts) {
                if (part is AgentContentPart.ToolResult) {
                    if (part.isError && failed.size < MAX_FAILED) {
                        failed += clip("${part.name}: ${firstLine(part.content)}")
                    }
                    for (m in PATH_RE.findAll(part.content)) {
                        if (anchors.size < MAX_ANCHORS) anchors += m.value
                    }
                } else {
                    collectPaths(part, anchors)
                }
            }
        }

        return Memory(
            constraints = constraints,
            facts = facts,
            failedRoutes = failed,
            anchors = anchors.toList(),
            openItems = open,
        )
    }

    /**
     * 渲染成注入 prompt 的块。空记忆返回空串 —— 一个只有标题的空块
     * 纯粹浪费 token，还会让模型以为「记忆是空的」这件事很重要。
     */
    fun render(memory: Memory): String {
        if (memory.isEmpty) return ""
        return buildString {
            appendLine(HEADER)
            if (memory.constraints.isNotEmpty()) {
                appendLine("用户约束（必须遵守）:")
                memory.constraints.forEach { appendLine("- ${clip(it)}") }
            }
            if (memory.facts.isNotEmpty()) {
                appendLine("已确认事实:")
                memory.facts.forEach { appendLine("- ${clip(it)}") }
            }
            if (memory.failedRoutes.isNotEmpty()) {
                appendLine("已失败的路子（不要盲目重试）:")
                memory.failedRoutes.forEach { appendLine("- ${clip(it)}") }
            }
            if (memory.anchors.isNotEmpty()) {
                appendLine("文件/锚点（重开比重新推导便宜）:")
                memory.anchors.forEach { appendLine("- ${clip(it)}") }
            }
            if (memory.openItems.isNotEmpty()) {
                appendLine("未完成:")
                memory.openItems.forEach { appendLine("- ${clip(it)}") }
            }
        }.trim().take(MAX_RENDERED_CHARS)
    }

    /**
     * 磁盘格式：纯 Markdown，人能读、agent 也能 `cat`。
     * 这里只负责序列化，IO 留给调用方（保持本对象纯 JVM 可测）。
     */
    fun serialize(memory: Memory): String = buildString {
        appendLine("# Working Memory")
        appendLine()
        appendLine("<!-- 由 WorkingMemory 自动维护，跨上下文压缩保留。手动编辑会被下次压缩覆盖。 -->")
        appendLine()
        if (memory.constraints.isNotEmpty()) {
            appendLine("## 用户约束")
            memory.constraints.forEach { appendLine("- $it") }
            appendLine()
        }
        if (memory.facts.isNotEmpty()) {
            appendLine("## 已确认事实")
            memory.facts.forEach { appendLine("- $it") }
            appendLine()
        }
        if (memory.failedRoutes.isNotEmpty()) {
            appendLine("## 已失败的路子")
            memory.failedRoutes.forEach { appendLine("- $it") }
            appendLine()
        }
        if (memory.anchors.isNotEmpty()) {
            appendLine("## 文件锚点")
            memory.anchors.forEach { appendLine("- $it") }
            appendLine()
        }
        if (memory.openItems.isNotEmpty()) {
            appendLine("## 未完成")
            memory.openItems.forEach { appendLine("- $it") }
            appendLine()
        }
    }.trimEnd() + "\n"

    /**
     * 解析 [serialize] 的产物。认不出来的行直接忽略 —— 手改过的文件
     * 不该让整块记忆失效。
     */
    fun parse(text: String?): Memory {
        if (text.isNullOrBlank()) return Memory()
        val constraints = mutableListOf<String>()
        val facts = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val anchors = mutableListOf<String>()
        val open = mutableListOf<String>()
        var section = ""

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("## ")) {
                section = line.removePrefix("## ").trim()
                continue
            }
            if (!line.startsWith("- ")) continue
            val item = line.removePrefix("- ").trim()
            if (item.isEmpty()) continue
            when (section) {
                "用户约束" -> if (constraints.size < MAX_CONSTRAINTS) constraints += item
                "已确认事实" -> if (facts.size < MAX_FACTS) facts += item
                "已失败的路子" -> if (failed.size < MAX_FAILED) failed += item
                "文件锚点" -> if (anchors.size < MAX_ANCHORS) anchors += item
                "未完成" -> if (open.size < MAX_OPEN) open += item
                else -> Unit
            }
        }
        return Memory(constraints, facts, failed, anchors, open)
    }

    // ── helpers ───────────────────────────────────────────────────────────

    private fun assistantText(msg: LLMMessage): String = buildString {
        if (msg.content.isNotBlank()) append(msg.content)
        for (part in msg.contentParts) {
            if (part is AgentContentPart.Text && part.text.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append(part.text)
            }
        }
    }

    private fun meaningfulLines(text: String): List<String> =
        text.lines()
            .map { it.trim().removePrefix("-").removePrefix("*").trim() }
            .filter { it.length in 8..MAX_LINE && !it.startsWith("```") }
            .distinct()

    private fun looksLikeConstraint(line: String): Boolean {
        val lower = line.lowercase()
        return CONSTRAINT_MARKERS.any { lower.contains(it) } && !isNoise(line)
    }

    private fun isNoise(line: String): Boolean {
        val lower = line.lowercase()
        return lower.startsWith("working") || lower.startsWith("thinking") ||
            lower.startsWith("[tool") || lower.startsWith("result of") ||
            lower.startsWith("error:") || FAILURE_PREFIXES.any { lower.startsWith(it) }
    }

    private fun looksOpen(line: String): Boolean {
        val lower = line.lowercase()
        return OPEN_MARKERS.any { lower.contains(it) }
    }

    private fun collectPaths(part: AgentContentPart, into: MutableSet<String>) {
        val text = when (part) {
            is AgentContentPart.Text -> part.text
            is AgentContentPart.ToolUse -> part.input.toString()
            is AgentContentPart.ToolResult -> part.content
            is AgentContentPart.ImageData -> ""
        }
        for (m in PATH_RE.findAll(text)) {
            if (into.size >= MAX_ANCHORS) return
            into += m.value
        }
    }

    private fun firstLine(text: String): String =
        text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()

    private fun clip(text: String, max: Int = MAX_LINE): String =
        if (text.length <= max) text else text.take(max - 1) + "…"
}

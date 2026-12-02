package com.openminis.app.tools

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage

/**
 * [batch3-working-memory] Structured memory carried across a context trim.
 *
 * [SubagentHistoryBudget] used to drop old rounds and replace them with a
 * one-line "N messages were trimmed" note. The model then had to RE-DERIVE
 * everything it had already found — the expensive, slow, and error-prone
 * behaviour the trim was supposed to make rare.
 *
 * This object extracts the durable knowledge from the rounds about to be
 * dropped, in the shape that survives a trim:
 *  - confirmed facts (the findings, not the chatter);
 *  - failed routes (so the model does not retry the same dead end);
 *  - file/reference anchors (paths it can re-open cheaply);
 *  - the last plan and the open items.
 *
 * Purely extractive: no model call, no guessing. Everything in the block is
 * a quote of something already in the transcript, so a trim can never
 * invent a finding. Bounded hard — the block replaces a much larger chunk.
 */
object SubagentWorkingMemory {

    const val HEADER = "[working memory — older rounds summarized, quotes preserved]"

    private const val MAX_FACTS = 6
    private const val MAX_FAILED = 4
    private const val MAX_ANCHORS = 8
    private const val MAX_OPEN = 4
    private const val MAX_LINE = 180
    private const val MAX_PLAN = 400

    /** Paths worth remembering even if they only appear in tool args. */
    private val PATH_RE = Regex("""/(?:var/minis|root|tmp|data|sdcard)/[^\s"'<>)\]]{2,200}""")

    private val FAILURE_PREFIXES = listOf(
        "error", "failed", "failure", "traceback", "exception", "no such file",
        "command not found", "permission denied", "timed out",
    )

    private val OPEN_MARKERS = listOf(
        "todo", "to do", "待办", "未完成", "next step", "next:", "remaining", "还需", "待处理",
    )

    data class Notes(
        val facts: List<String>,
        val failedRoutes: List<String>,
        val anchors: List<String>,
        val plan: String?,
        val openItems: List<String>,
    ) {
        val isEmpty: Boolean
            get() = facts.isEmpty() && failedRoutes.isEmpty() && anchors.isEmpty() &&
                plan.isNullOrBlank() && openItems.isEmpty()
    }

    /**
     * Extract the durable notes from [dropped] (the rounds a trim is about to
     * remove). [artifacts] are this run's registered files — they are
     * anchors by definition and outrank incidental paths.
     */
    fun extract(dropped: List<LLMMessage>, artifacts: List<String> = emptyList()): Notes {
        val facts = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val anchors = linkedSetOf<String>()
        var plan: String? = null
        val open = mutableListOf<String>()

        // Newest first: the freshest findings are the ones worth keeping.
        for (msg in dropped.asReversed()) {
            if (msg.role == LLMMessage.Role.ASSISTANT) {
                val text = assistantText(msg)
                if (text.isNotBlank()) {
                    plan = plan ?: taskPlan(text)
                    for (line in meaningfulLines(text)) {
                        if (facts.size < MAX_FACTS && !isNoise(line) && !facts.contains(line)) {
                            facts += clip(line)
                        }
                        if (open.size < MAX_OPEN && looksOpen(line) && !open.contains(line)) {
                            open += clip(line)
                        }
                    }
                    // The assistant's plain `content` carries paths just as
                    // often as its parts (and contentParts is usually empty).
                    for (m in PATH_RE.findAll(text)) {
                        if (anchors.size < MAX_ANCHORS) anchors += m.value
                    }
                }
                for (part in msg.contentParts) {
                    collectPaths(part, anchors)
                }
            } else {
                for (part in msg.contentParts) {
                    if (part is AgentContentPart.ToolResult) {
                        if (part.isError) {
                            if (failed.size < MAX_FAILED) {
                                failed += clip("${part.name}: ${firstLine(part.content)}")
                            }
                        }
                        // Even a SUCCESSFUL command can print a path worth
                        // re-opening; anchors are cheap to keep.
                        for (m in PATH_RE.findAll(part.content)) {
                            if (anchors.size < MAX_ANCHORS) anchors += m.value
                        }
                    }
                }
            }
        }

        // Registered artifacts outrank incidental paths.
        val orderedAnchors = (artifacts + anchors).distinct().take(MAX_ANCHORS)

        return Notes(
            facts = facts,
            failedRoutes = failed,
            anchors = orderedAnchors,
            plan = plan?.let { clip(it, MAX_PLAN) },
            openItems = open,
        )
    }

    /**
     * Render the notes as the compact block appended to the task message.
     * Empty when there is nothing durable — an empty header would just cost
     * tokens and tell the model nothing.
     */
    fun render(notes: Notes): String {
        if (notes.isEmpty) return ""
        return buildString {
            appendLine(HEADER)
            if (notes.facts.isNotEmpty()) {
                appendLine("confirmed facts:")
                notes.facts.forEach { appendLine("- ${clip(it)}") }
            }
            if (notes.failedRoutes.isNotEmpty()) {
                appendLine("failed routes — do NOT retry blindly:")
                notes.failedRoutes.forEach { appendLine("- ${clip(it)}") }
            }
            if (notes.anchors.isNotEmpty()) {
                appendLine("files/anchors (re-open instead of re-deriving):")
                notes.anchors.forEach { appendLine("- ${clip(it)}") }
            }
            notes.plan?.takeIf { it.isNotBlank() }?.let {
                appendLine("last plan:")
                appendLine(clip(it, MAX_PLAN))
            }
            if (notes.openItems.isNotEmpty()) {
                appendLine("open items:")
                notes.openItems.forEach { appendLine("- ${clip(it)}") }
            }
        }.trim()
    }

    // ── helpers ─────────────────────────────────────────────────────────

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
            .filter { it.length in 12..MAX_LINE && !it.startsWith("```") }
            .distinct()

    private fun isNoise(line: String): Boolean {
        val lower = line.lowercase()
        return lower.startsWith("working") || lower.startsWith("thinking") ||
            lower.startsWith("[tool") || lower.startsWith("result of")
    }

    private fun looksOpen(line: String): Boolean {
        val lower = line.lowercase()
        return OPEN_MARKERS.any { lower.contains(it) }
    }

    private fun taskPlan(text: String): String? {
        val m = Regex("""<task-plan>([\s\S]*?)</task-plan>""").findAll(text).lastOrNull()
            ?: return null
        return m.groupValues[1].trim().ifBlank { null }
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

    /** Test/ログ convenience: the exact on-wire block for a trimmed history. */
    fun note(notes: Notes): String {
        val rendered = render(notes)
        return if (rendered.isBlank()) "" else "\n\n$rendered"
    }
}

package com.openminis.app.tools

/** A shareable snapshot, not a transcript dump: no reasoning or raw tool output. */
object SubagentRunExport {
    data class Labels(
        val title: String,
        val task: String,
        val status: String,
        val result: String,
        val emptyResult: String,
        val activeSnapshot: String,
        val artifacts: String,
        val journal: String,
        val error: String,
        val model: String,
        val usage: String,
        val unknown: String,
    )

    fun fileName(runId: String): String {
        val safeId = runId.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }
            .take(64).ifBlank { "run" }
        return "subagent-$safeId.md"
    }

    /** [statusLabel] describes runtime state, never the model's self-declared verdict. */
    fun markdown(run: SubagentRunRegistry.Run, labels: Labels, statusLabel: String): String = buildString {
        append("# ").append(labels.title).append("\n\n")
        append("ID: ").append(inline(run.id)).append('\n')
        append(labels.status).append(": ").append(inline(statusLabel)).append('\n')
        if (run.modelLabel.isNotBlank()) {
            append(labels.model).append(": ").append(inline(run.modelLabel)).append('\n')
        }
        append(labels.usage).append(": ")
        append(if (run.tokensIn >= 0) run.tokensIn.toString() else labels.unknown)
        append(" → ")
        append(if (run.tokensOut >= 0) run.tokensOut.toString() else labels.unknown)
        append("\n\n")
        if (run.isActive) append(labels.activeSnapshot).append("\n\n")
        append("## ").append(labels.task).append("\n\n")
        append(fenced(run.query)).append("\n\n")
        append("## ").append(labels.result).append("\n\n")
        append(run.resultText.ifBlank { labels.emptyResult }).append("\n\n")
        run.error?.takeIf { it.isNotBlank() }?.let {
            append("## ").append(labels.error).append("\n\n")
            append(fenced(it)).append("\n\n")
        }
        if (run.artifacts.isNotEmpty()) {
            append("## ").append(labels.artifacts).append("\n\n")
            append(fenced(run.artifacts.distinct().joinToString("\n"))).append("\n\n")
        }
        run.journalPath?.takeIf { it.isNotBlank() }?.let {
            append("## ").append(labels.journal).append("\n\n")
            append(fenced(it)).append('\n')
        }
    }.trimEnd() + "\n"

    private fun inline(value: String): String = value.replace('\r', ' ').replace('\n', ' ')

    // A task containing triple backticks must not break out of its quote.
    private fun fenced(value: String): String {
        val longest = Regex("`+").findAll(value).maxOfOrNull { it.value.length } ?: 0
        val delimiter = "`".repeat(maxOf(3, longest + 1))
        return "$delimiter\n$value\n$delimiter"
    }
}

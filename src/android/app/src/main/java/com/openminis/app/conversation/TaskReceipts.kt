package com.openminis.app.conversation

import com.openminis.app.data.model.AgentContentPart.ToolResult
import com.openminis.app.data.model.AgentContentPart.ToolUse
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.tools.TodoStore

/** Local display only. A matching historical receipt is not proof of current disk state.
 * No file reads and no command execution. Never copy logs or command lines to the prompt. */
internal object TaskReceipts {
    private val revision = Regex("git +(rev-parse +(?:--short +)?HEAD|log +-1 +--format=%H)")
    private val commit = Regex("[0-9a-f]{7,12}|[0-9a-f]{40}|[0-9a-f]{64}")
    private val tests = Regex("(?:sh +scripts/test-turn-intent-jvm[.]sh|(?:[.]/)?gradlew +(?::app:)?test(?:DebugUnitTest|ReleaseUnitTest)?|python3 +-m +(?:unittest(?: +discover)?|pytest(?: +-q)?))")
    private val path = Regex("[a-zA-Z0-9_一-龥][a-zA-Z0-9_.一-龥-]{0,63}")
    private val hidden = Regex("token|key|secret|password|credential|bearer|cookie|密码|密钥|令牌|[0-9]{8,}|[A-Za-z0-9_-]{32,}", RegexOption.IGNORE_CASE)
    private val types = setOf("kt", "java", "py", "xml", "md", "sh", "js", "ts", "kts", "html", "pdf", "csv", "patch", "diff", "zip", "apk")

    private fun displayPath(raw: String, project: String): String? {
        if (raw.length > 210) return null
        val root = listOf("/var/minis/workspace/", "/var/minis/shared/", "/var/minis/projects/$project/")
            .firstOrNull { raw.startsWith(it) } ?: return null
        val relative = raw.removePrefix(root)
        if (relative.substringAfterLast('.', "") !in types || hidden.containsMatchIn(relative) ||
            relative.split('/').any { !path.matches(it) }) return null
        return (if (root.endsWith("shared/")) "shared/" else "workspace/") + relative
    }

    /** Only call this after validating the todo pair and binding. Start at the board,
     * stop at the next real user input. Do not infer results for chained shell commands. */
    fun read(rows: List<LLMMessage>, receipt: Int, end: Int, project: String): TodoStore.Receipts {
        var head: String? = null
        var test: TodoStore.TestResult? = null
        val paths = linkedSetOf<String>()
        for (i in receipt until end) {
            val row = rows[i]
            if (row.role != LLMMessage.Role.USER) continue
            if (row.content.isNotEmpty() || row.contentParts.isEmpty() || row.contentParts.any { it !is ToolResult }) break
            val a = rows[i - 1]
            if (row.dbMessageId.isNullOrBlank() || a.dbMessageId.isNullOrBlank() || a.role != LLMMessage.Role.ASSISTANT ||
                row.contentParts.size > 32 || a.contentParts.size > 64) continue
            val calls = a.contentParts.filterIsInstance<ToolUse>()
            val results = row.contentParts.filterIsInstance<ToolResult>()
            for (r in results) {
                if (r.id.isBlank() || results.count { it.id == r.id } != 1) continue
                val call = calls.singleOrNull { it.id == r.id } ?: continue
                if (call.name != r.name) continue
                when (r.name) {
                    "file_write", "file_edit" -> {
                        if (r.isError) continue
                        val file = call.input.opt("path") as? String ?: continue
                        val label = displayPath(file, project) ?: continue
                        val prefix = if (r.name == "file_edit") "Edited " else "Wrote to "
                        if (r.content.startsWith("$prefix$file (")) paths += label
                    }
                    "shell_execute" -> {
                        val raw = call.input.opt("command") as? String ?: continue
                        if (raw.length > 128) continue
                        val command = raw.trim()
                        if (revision.matches(command)) {
                            head = if (!r.isError && r.content.length <= 70) r.content.trim().takeIf(commit::matches)?.take(12) else null
                        } else if (tests.matches(command)) {
                            val tail = r.content.takeLast(512)
                            test = when {
                                !r.isError -> TodoStore.TestResult.EXIT_OK
                                tail.endsWith("(exit code 124)") -> TodoStore.TestResult.TIMEOUT
                                "BUILD FAILED" in tail -> TodoStore.TestResult.BUILD_ERROR
                                "FAILURES!!!" in tail || "FAILED (failures=" in tail -> TodoStore.TestResult.SUITE_ERROR
                                else -> TodoStore.TestResult.NOT_OK
                            }
                        }
                    }
                }
            }
        }
        return TodoStore.Receipts(head, paths.toList().takeLast(5), test)
    }
}

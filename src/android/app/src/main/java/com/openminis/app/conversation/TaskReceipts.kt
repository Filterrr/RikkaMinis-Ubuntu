package com.openminis.app.conversation

import com.openminis.app.data.model.AgentContentPart.Text
import com.openminis.app.data.model.AgentContentPart.ToolResult
import com.openminis.app.data.model.AgentContentPart.ToolUse
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.tools.TodoStore

/** Local historical display only. Never execute history, read disk, or send these fields to a model.
 * Paths denote a past successful write, NOT existence, current content, or a safe-to-open link. */
internal object TaskReceipts {
    // Bound the whole original session, not a tail: distant id reuse matters.
    const val MAX_HISTORY_ROWS = 4096
    const val MAX_HISTORY_PARTS = 16384
    private val revision = Regex("git +(rev-parse +(?:--short +)?HEAD|log +-1 +--format=%H)")
    private val commit = Regex("[0-9a-f]{7,12}|[0-9a-f]{40}|[0-9a-f]{64}")
    private val tests = Regex("(?:sh +scripts/test-turn-intent-jvm[.]sh|(?:[.]/)?gradlew +(?::app:)?test(?:DebugUnitTest|ReleaseUnitTest)?|python3 +-m +(?:unittest(?: +discover)?|pytest(?: +-q)?))")
    private val segment = Regex("[a-zA-Z0-9_一-龥][a-zA-Z0-9_.一-龥-]{0,63}")
    private val hidden = Regex("token|key|secret|password|credential|bearer|cookie|密码|密钥|令牌|[0-9]{8,}|[A-Za-z0-9_-]{32,}", RegexOption.IGNORE_CASE)
    private val types = setOf("kt", "java", "py", "xml", "md", "sh", "js", "ts", "kts", "html", "pdf", "csv", "patch", "diff", "zip", "apk")
    private val artifactTypes = setOf("html", "pdf", "csv", "patch", "diff", "zip", "apk")
    private val writeReceipt = Regex("Wrote to ([^\\r\\n]+) \\([0-9]{1,12} bytes\\)")
    private val editReceipt = Regex("Edited ([^\\r\\n]+) \\([0-9]{1,8} replacement\\(s\\), [0-9]{1,12} bytes\\)")
    private val writers = setOf("file_write", "file_edit", "apply_patch", "shell_job")

    /** One whole-session index shared by board lookup and receipt extraction.
     * Never index a suffix: distant reused ids would falsely appear unique. */
    class HistoryIndex(private val rows: List<LLMMessage>) {
        private val calls = HashMap<String, Int>()
        private val results = HashMap<String, Int>()
        private val messageIds = HashMap<String, Int>()
        private val positions = HashMap<String, Int>()
        private var valid = rows.size <= MAX_HISTORY_ROWS
        init {
            var parts = 0
            if (valid) for (i in rows.indices) {
                val row = rows[i]
                parts += row.contentParts.size
                if (row.contentParts.size > 64 || parts > MAX_HISTORY_PARTS ||
                    row.dbMessageId?.let { !TaskCheckpoint.validId(it) } == true) {
                    valid = false; break
                }
                row.dbMessageId?.let {
                    messageIds[it] = (messageIds[it] ?: 0) + 1
                    positions[it] = i
                }
                for (part in row.contentParts) when (part) {
                    is ToolUse -> {
                        if (!TaskCheckpoint.validId(part.id)) { valid = false; break }
                        calls[part.id] = (calls[part.id] ?: 0) + 1
                    }
                    is ToolResult -> {
                        if (!TaskCheckpoint.validId(part.id)) { valid = false; break }
                        results[part.id] = (results[part.id] ?: 0) + 1
                    }
                    else -> Unit
                }
            }
        }
        fun uniqueRow(id: String): Boolean = valid && messageIds[id] == 1
        fun position(id: String): Int? = positions[id].takeIf { uniqueRow(id) }
        fun match(pos: Int, result: ToolResult): ToolUse? {
            if (!valid || pos <= 0 || pos >= rows.size || !TaskCheckpoint.validId(result.id) ||
                calls[result.id] != 1 || results[result.id] != 1) return null
            val a = rows[pos - 1]
            val r = rows[pos]
            if (a.role != LLMMessage.Role.ASSISTANT || r.role != LLMMessage.Role.USER ||
                a.dbMessageId.isNullOrBlank() || r.dbMessageId.isNullOrBlank() ||
                !uniqueRow(a.dbMessageId) || !uniqueRow(r.dbMessageId) ||
                r.content.isNotEmpty() || r.contentParts.any { it !is ToolResult } ||
                r.imageParts.isNotEmpty() || r.audioParts.isNotEmpty()) return null
            return a.contentParts.filterIsInstance<ToolUse>().singleOrNull {
                it.id == result.id && it.name == result.name
            }
        }
    }

    private fun displayPath(raw: String, project: String): String? {
        if (raw.length > 210 || !TaskCheckpoint.validId(project)) return null
        val roots = listOf("/var/minis/projects/$project/" to "project/",
            "/var/minis/workspace/" to "workspace/", "/var/minis/shared/" to "shared/")
        val (root, label) = roots.firstOrNull { raw.startsWith(it.first) } ?: return null
        val relative = raw.removePrefix(root)
        if (relative.substringAfterLast('.', "") !in types || hidden.containsMatchIn(relative) ||
            relative.split('/').any { !segment.matches(it) }) return null
        return label + relative
    }

    /** Only exact single command forms are recognized. An unrecognized shell may have
     * edited sources, so it invalidates earlier tests; it never contributes a passing test.
     * Test+write in the same batch has no trusted execution order: mark it stale. */
    fun read(rows: List<LLMMessage>, receipt: Int, end: Int, project: String,
             continuations: Set<Int> = emptySet(),
             index: HistoryIndex = HistoryIndex(rows)): TodoStore.Receipts {
        val empty = TodoStore.Receipts(null, emptyList(), null)
        if (receipt < 0 || end > rows.size || receipt > end || rows.size > MAX_HISTORY_ROWS) return empty
        var head: String? = null
        var test: TodoStore.TestResult? = null
        val paths = linkedSetOf<String>()
        val artifacts = linkedSetOf<String>()
        fun remember(path: String) {
            val label = displayPath(path, project) ?: return
            paths.remove(label); paths.add(label)
            if (paths.size > 5) paths.remove(paths.first())
            if (path.substringAfterLast('.') in artifactTypes) {
                artifacts.remove(label); artifacts.add(label)
                if (artifacts.size > 5) artifacts.remove(artifacts.first())
            }
        }
        for (i in receipt until end) {
            val row = rows[i]
            if (row.role != LLMMessage.Role.USER) continue
            if (i in continuations && TaskFrame.follows(row.content) && row.contentParts.all { it is Text }) continue
            if (row.content.isNotEmpty() || row.contentParts.isEmpty() || row.contentParts.any { it !is ToolResult }) break
            if (row.contentParts.size > 64) return empty
            var mayWrite = false
            for (r in row.contentParts.filterIsInstance<ToolResult>()) {
                val call = index.match(i, r)
                // Even an ambiguous result for a writer cannot leave an earlier pass current.
                if (r.name in writers) mayWrite = true
                if (call == null) {
                    if (r.name == "shell_execute") mayWrite = true
                    continue
                }
                when (r.name) {
                    "file_write", "file_edit" -> {
                        if (r.isError || r.content.length > 1024) continue
                        val file = call.input.opt("path") as? String ?: continue
                        // Optional transaction warning is not part of the evidence and is never shown.
                        val first = r.content.substringBefore('\n')
                        val match = (if (r.name == "file_edit") editReceipt else writeReceipt).matchEntire(first)
                        if (match?.groupValues?.get(1) == file) remember(file)
                    }
                    "shell_execute" -> {
                        val raw = call.input.opt("command") as? String
                        if (raw == null || raw.length > 128) { mayWrite = true; continue }
                        val command = raw.trim()
                        if (revision.matches(command)) {
                            head = if (!r.isError && r.content.length <= 70)
                                r.content.trim().takeIf(commit::matches)?.take(12) else null
                        } else if (tests.matches(command)) {
                            // isError is persisted executor metadata. Logs cannot turn failure into success.
                            // Non-timeout errors have no structured historical cause: don't guess from logs.
                            test = when {
                                !r.isError -> TodoStore.TestResult.EXIT_OK
                                r.content.takeLast(32).trimEnd().endsWith(" (exit code 124)") -> TodoStore.TestResult.TIMEOUT
                                else -> TodoStore.TestResult.NOT_OK
                            }
                        } else mayWrite = true
                    }
                }
            }
            if (mayWrite && test != null) test = TodoStore.TestResult.STALE
        }
        return TodoStore.Receipts(head, paths.toList(), test, artifacts.toList())
    }
}

package com.openminis.app.tools

import android.content.Context
import com.openminis.app.artifacts.ArtifactRecorder
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import com.openminis.app.sandbox.PRootKernel
import org.json.JSONObject

object FileEditTool {
    const val NAME = "file_edit"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Make targeted edits to an existing file using exact string replacement. ALWAYS use file_read first to see the current file contents before editing. Prefer file_edit over file_write when modifying existing files — only the changed part needs to be specified. The old_string must match exactly one location in the file (including whitespace/indentation), unless replace_all is true.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary of what this tool call does, shown to the user (e.g. 'Fix typo in Python script', 'Update config value'). Use the same language as the user."),
            "path" to AgentToolParam("string", "Absolute Linux path to the file to edit (e.g. /root/script.py)"),
            "old_string" to AgentToolParam("string", "The exact text to find in the file. Must match precisely including whitespace and indentation. Must be unique in the file unless replace_all is true."),
            "new_string" to AgentToolParam("string", "The replacement text. Use empty string to delete old_string."),
            "expected_hash" to AgentToolParam("string", FileHashArgument.DESCRIPTION),
            "replace_all" to AgentToolParam("boolean", "If true, replace ALL occurrences of old_string (default: false)"),
        ),
        required = listOf("tool_title", "path", "old_string", "new_string"),
        propertyOrdering = listOf("tool_title", "path", "old_string", "new_string", "replace_all", "expected_hash"),
    )

    fun execute(argsJson: String, sessionId: String, context: Context): ToolExecutionResult {
        return try {
            val args = JSONObject(argsJson)
            val path = args.optString("path", "")
            val oldString = args.optString("old_string", "")
            val newString = args.optString("new_string", "")
            val replaceAll = args.optBoolean("replace_all", false)
            val toolTitle = args.optString("tool_title", NAME)

            if (path.isBlank()) {
                return ToolExecutionResult("Error: 'path' is required", false, toolTitle = toolTitle)
            }
            if (oldString.isEmpty()) {
                return ToolExecutionResult("Error: 'old_string' is required and cannot be empty", false, toolTitle = toolTitle)
            }

            // [FIX-261125-37] Handler-side guard behind the dispatch gate: a
            // trimmed-argument notice in `new_string` must not be written into
            // the file. `old_string` stays allowed — as a search string a
            // placeholder just does not match.
            com.openminis.app.data.ContextOffload
                .placeholderRefusal("file_edit", "new_string", newString, "the file at $path")?.let {
                    return ToolExecutionResult(it, false, toolTitle = toolTitle)
                }

            FileTransactions.requireAbsolute(path)
            MemoryMetadataWriteGuard.requireWritable(path)

            // T219: read-only mount guard — see FileWriteTool for rationale.
            if (PRootKernel.isLinuxPathUnderReadOnlyMount(path)) {
                return ToolExecutionResult(
                    "Error: $path is inside a read-only mounted folder and cannot be modified. " +
                        "Toggle writability in Settings → Mount External Folders if this is a mistake.",
                    false, toolTitle = toolTitle,
                )
            }

            // T123: per-session resolver — see FileWriteTool for rationale.
            val file = PRootKernel.resolveSessionHostPath(sessionId, path, context)
                ?: return ToolExecutionResult("Error: Cannot resolve path: $path", false, toolTitle = toolTitle)

            FileTransactions.withLocks(listOf(file)) { locked ->
                val target = locked.single()
                MemoryMetadataWriteGuard.requireWritable(target.path)
                val original = FileTransactions.readExisting(target) ?: throw IllegalArgumentException("File not found: $path")
                FileTransactions.checkHash(target, original, FileHashArgument.parseOptional(args))
                val content = original.toString(Charsets.UTF_8)

                // Count occurrences
                var count = 0
                var searchFrom = 0
                while (true) {
                    val idx = content.indexOf(oldString, searchFrom)
                    if (idx < 0) break
                    count++
                    searchFrom = idx + oldString.length
                }

                if (count == 0) {
                    return@withLocks ToolExecutionResult("Error: old_string not found in $path", false, toolTitle = toolTitle)
                }

                if (count > 1 && !replaceAll) {
                    return@withLocks ToolExecutionResult(
                        "Error: old_string found $count times in $path. Use replace_all=true to replace all occurrences, " +
                            "or provide a more specific old_string that matches exactly once.",
                        false, toolTitle = toolTitle
                    )
                }

                val newContent = if (replaceAll) {
                    content.replace(oldString, newString)
                } else {
                    content.replaceFirst(oldString, newString)
                }

                // [T-skill-write-guard] 同 FileWriteTool：权限字段不许被 agent 改。
                listOf(path, target.path).firstNotNullOfOrNull { SkillWriteGuard.check(it, content, newContent) }?.let {
                    return@withLocks ToolExecutionResult(it, false, toolTitle = toolTitle)
                }

                val next = newContent.toByteArray(Charsets.UTF_8)
                val result = FileTransactions.commit(listOf(FileTransactions.Change(target, original, next)))
                // [P0-artifacts] 同 FileWriteTool：只在提交成功后登记。
                ArtifactRecorder.recordToolWrite(context, sessionId, path, original, next)
                val replacements = if (replaceAll) count else 1
                ToolExecutionResult(
                    "Edited $path ($replacements replacement(s), ${next.size} bytes)" + result.notice(),
                    true, toolTitle = toolTitle
                )
            }
        } catch (e: Exception) {
            ToolExecutionResult("Error editing file: ${e.message}", false)
        }
    }
}

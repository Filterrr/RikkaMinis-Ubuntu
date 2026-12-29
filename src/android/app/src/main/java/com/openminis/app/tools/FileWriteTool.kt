package com.openminis.app.tools

import android.content.Context
import com.openminis.app.artifacts.ArtifactRecorder
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import com.openminis.app.sandbox.PRootKernel
import org.json.JSONObject

object FileWriteTool {
    const val NAME = "file_write"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Write content to a file on the Linux filesystem. Faster than shell_execute for writing files. Creates the file if it doesn't exist. Use append mode to add to existing files.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary of what this tool call does, shown to the user (e.g. 'Create Python statistics script', 'Write configuration file'). Use the same language as the user."),
            "path" to AgentToolParam("string", "Absolute Linux path to write (e.g. /root/test.txt)"),
            "content" to AgentToolParam("string", "The text content to write to the file"),
            "expected_hash" to AgentToolParam("string", FileHashArgument.DESCRIPTION),
            "append" to AgentToolParam("boolean", "If true, append to existing file instead of overwriting (default: false)"),
            "create_dirs" to AgentToolParam("boolean", "If true, create parent directories if they don't exist (default: false)"),
        ),
        required = listOf("tool_title", "path", "content"),
        propertyOrdering = listOf("tool_title", "path", "content", "append", "create_dirs", "expected_hash"),
    )

    fun execute(argsJson: String, sessionId: String, context: Context): ToolExecutionResult {
        return try {
            val args = JSONObject(argsJson)
            val path = args.optString("path", "")
            val content = args.optString("content", "")
            val append = args.optBoolean("append", false)
            val toolTitle = args.optString("tool_title", NAME)

            if (path.isBlank()) {
                return ToolExecutionResult("Error: 'path' is required", false, toolTitle = toolTitle)
            }

            // [FIX-261125-37] Handler-side guard behind the dispatch gate: a
            // trimmed-argument notice the model copied into `content` must not
            // overwrite the file it describes.
            com.openminis.app.data.ContextOffload
                .placeholderRefusal("file_write", "content", content, "the file at $path")?.let {
                    return ToolExecutionResult(it, false, toolTitle = toolTitle)
                }

            FileTransactions.requireAbsolute(path)
            MemoryMetadataWriteGuard.requireWritable(path)

            // T219: read-only mount guard. Reject before opening so we don't
            // half-create files inside a Locked external mount and surface a
            // friendly hint pointing the user at Settings. Mirrors iOS
            // MountedFolderCoordinator.isLinuxPathUnderReadOnlyMount used by
            // AIChatViewModel.fileWrite (AIChatViewModel.swift:8333-8341).
            if (PRootKernel.isLinuxPathUnderReadOnlyMount(path)) {
                return ToolExecutionResult(
                    "Error: $path is inside a read-only mounted folder and cannot be modified. " +
                        "Toggle writability in Settings → Mount External Folders if this is a mistake.",
                    false, toolTitle = toolTitle,
                )
            }

            // T123: per-session resolver so /var/minis/workspace/...,
            // /var/minis/attachments/..., /var/minis/offloads/...,
            // /var/minis/browser/... land in this session's host dir
            // rather than the global bind-mount map (which is overwritten
            // every time another session boots its shell, last-writer-wins).
            val file = PRootKernel.resolveSessionHostPath(sessionId, path, context)
                ?: return ToolExecutionResult("Error: Cannot resolve path: $path", false, toolTitle = toolTitle)

            FileTransactions.withLocks(listOf(file)) { locked ->
                val target = locked.single()
                MemoryMetadataWriteGuard.requireWritable(target.path)
                // All reads, hash checks, guard checks and append construction share this lock.
                val original = FileTransactions.readExisting(target)
                FileTransactions.checkHash(target, original, FileHashArgument.parseOptional(args))
                val bytes = content.toByteArray(Charsets.UTF_8)
                val next = if (append && original != null) original + bytes else bytes
                for (guardPath in listOf(path, target.path)) {
                    SkillWriteGuard.check(guardPath, original?.toString(Charsets.UTF_8), next.toString(Charsets.UTF_8))?.let {
                        throw IllegalArgumentException(it)
                    }
                }
                val result = FileTransactions.commit(listOf(FileTransactions.Change(target, original, next)))
                // [P0-artifacts] A 级来源：提交成功后登记本次真实 before/after。
                // 放在 commit 之后、return 之前，失败不影响工具结果。
                ArtifactRecorder.recordToolWrite(context, sessionId, path, original, next)
                ToolExecutionResult("Wrote to $path (${next.size} bytes)" + result.notice(), true, toolTitle = toolTitle)
            }
        } catch (e: Exception) {
            ToolExecutionResult("Error writing file: ${e.message}", false)
        }
    }
}

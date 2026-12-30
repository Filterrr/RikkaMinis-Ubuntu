package com.openminis.app.tools

import android.content.Context
import com.openminis.app.artifacts.ArtifactRecorder
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import com.openminis.app.data.model.AgentToolSchema
import com.openminis.app.sandbox.PRootKernel
import org.json.JSONObject

// Validate every target under sorted canonical host locks before staging writes. Commits are
// per-file atomic where supported, with rollback on failure, NOT cross-file atomic or crash-safe.
object ApplyPatchTool {
    const val NAME = "apply_patch"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Apply a unified diff to absolute Linux paths. All files are validated before writing; " +
            "sorted host-path locks coordinate file tools. Individual replacements use atomic move where supported. " +
            "Commit failures trigger rollback (failures are reported); multi-file commits are NOT atomic to external " +
            "readers and are not crash-safe. Relative paths and file deletion are rejected. Use dry_run to validate only.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary of this operation."),
            "patch" to AgentToolParam("string", "Unified diff using absolute target paths; context must match exactly."),
            "dry_run" to AgentToolParam("boolean", "Validate without writing (default false)."),
            "expected_hash" to AgentToolParam("array", "Optional full-original-byte SHA-256 preconditions for patch targets.",
                items = AgentToolSchema("object", properties = mapOf(
                    "path" to AgentToolParam("string", "Absolute Linux target path."),
                    "sha256" to AgentToolParam("string", "Full original byte SHA-256 from file_read."),
                ), required = listOf("path", "sha256"))),
        ),
        required = listOf("tool_title", "patch"),
        propertyOrdering = listOf("tool_title", "patch", "dry_run", "expected_hash"),
    )

    fun execute(argsJson: String, sessionId: String, context: Context): ToolExecutionResult = try {
        val args = JSONObject(argsJson)
        val title = args.optString("tool_title", NAME)
        val patches = PatchEngine.parse(args.getString("patch"))
        // Reject every relative target before resolving/reading/creating anything.
        patches.forEach {
            FileTransactions.requireAbsolute(it.path)
            MemoryMetadataWriteGuard.requireWritable(it.path)
        }
        val expected = linkedMapOf<String, String>()
        if (args.has("expected_hash")) {
            val entries = args.getJSONArray("expected_hash")
            for (i in 0 until entries.length()) {
                val entry = entries.getJSONObject(i)
                val path = entry.getString("path")
                FileTransactions.requireAbsolute(path)
                require(patches.any { it.path == path }) { "expected_hash path is not a patch target: $path" }
                require(expected.put(path, entry.getString("sha256")) == null) { "Duplicate expected_hash path: $path" }
            }
        }
        val files = patches.map { patch ->
            require(!PRootKernel.isLinuxPathUnderReadOnlyMount(patch.path)) {
                "${patch.path} is inside a read-only mounted folder; toggle writability in Settings → Mount External Folders"
            }
            PRootKernel.resolveSessionHostPath(sessionId, patch.path, context)
                ?: throw IllegalArgumentException("Cannot resolve path: ${patch.path}")
        }
        FileTransactions.withLocks(files) { locked ->
            require(locked.map { it.path }.distinct().size == locked.size) { "Duplicate canonical patch target" }
            val applied = mutableListOf<PatchEngine.AppliedFile>()
            val changes = patches.mapIndexed { index, patch ->
                val file = locked[index]
                MemoryMetadataWriteGuard.requireWritable(patch.path, file.path)
                val original = FileTransactions.readExisting(file)
                FileTransactions.checkHash(file, original, expected[patch.path])
                require(!patch.isNewFile || original == null) { "New-file target already exists: ${patch.path}" }
                val before = original?.toString(Charsets.UTF_8)
                val after = PatchEngine.applyTo(before, patch)
                for (guardPath in listOf(patch.path, file.path)) {
                    SkillWriteGuard.check(guardPath, before, after.content)?.let { throw IllegalArgumentException(it) }
                }
                applied += after
                FileTransactions.Change(file, original, after.content.toByteArray(Charsets.UTF_8))
            }
            val dryRun = args.optBoolean("dry_run", false)
            val result = if (dryRun) null else FileTransactions.commit(changes)
            // [P0-artifacts] A 级来源：每个 patch 目标在 commit 成功后单独登记。
            // dry-run 一个都不登记 —— 没写盘的"成果"是假成果。
            if (!dryRun) {
                changes.forEachIndexed { index, change ->
                    ArtifactRecorder.recordToolWrite(
                        context, sessionId, patches[index].path, change.before, change.after,
                    )
                }
            }
            val summary = applied.joinToString("\n") {
                "  ${it.path}: +${it.added} -${it.removed}" + if (dryRun) " (dry run, not written)" else ""
            }
            val header = if (dryRun) "Patch applies cleanly:" else
                "Applied patch to ${changes.size} file(s) (+${applied.sumOf { it.added }} -${applied.sumOf { it.removed }}):"
            // Standalone absolute path lines are machine-readable artifact-registration inputs;
            // do not infer them from prose summaries with +N/-N suffixes. Dry runs omit them.
            val paths = if (dryRun) "" else "\nWritten paths:\n" + patches.joinToString("\n") { it.path }
            ToolExecutionResult("$header\n$summary$paths" + (result?.notice() ?: ""), true, toolTitle = title)
        }
    } catch (e: Exception) {
        ToolExecutionResult("Error applying patch: ${e.message}", false)
    }
}

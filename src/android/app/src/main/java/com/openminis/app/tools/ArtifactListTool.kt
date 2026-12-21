package com.openminis.app.tools

import com.openminis.app.data.db.ArtifactDao
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [T-agent-data-tools] List the artifacts (deliverable files) recorded for the
 * current session, plus their version history. Read-only view over
 * ArtifactDao — the same data the Artifacts screen shows.
 */
object ArtifactListTool {
    const val NAME = "artifact_list"
    private const val DEFAULT_LIMIT = 50
    private const val HARD_LIMIT = 200

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "List artifacts recorded for this session (files written by tools, registered by sub-agents, or captured by workflow change-sets). " +
            "action=list (default) returns relPath, size, mime, sha256 and last update. " +
            "action=versions returns the version chain (seq, captured_by, state, size, time) for one artifact — pass 'path' (relPath).",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. List session artifacts."),
            "action" to AgentToolParam("string", "list | versions", enumValues = listOf("list", "versions")),
            "path" to AgentToolParam("string", "For action=versions: artifact relPath (as shown by action=list)."),
            "limit" to AgentToolParam("integer", "Maximum rows (default $DEFAULT_LIMIT, max $HARD_LIMIT)."),
        ),
        required = listOf("tool_title"),
        propertyOrdering = listOf("tool_title", "action", "path", "limit"),
    )

    suspend fun execute(argsJson: String, artifactDao: ArtifactDao, sessionId: String): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid artifact_list arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val action = args.optString("action", "list").trim().lowercase().ifBlank { "list" }
        val limit = args.optInt("limit", DEFAULT_LIMIT).coerceIn(1, HARD_LIMIT)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

        return try {
            if (action == "versions") {
                val relPath = args.optString("path", "").trim()
                if (relPath.isEmpty()) {
                    return ToolExecutionResult("Error: action=versions needs 'path' (relPath from action=list).", false, toolTitle = title)
                }
                val artifact = artifactDao.findArtifact(sessionId, relPath)
                    ?: return ToolExecutionResult("Error: artifact not found in this session: $relPath", false, toolTitle = title)
                val versions = artifactDao.versionsDesc(artifact.id)
                val body = versions.take(limit).joinToString("\n") { v ->
                    "- seq=${v.seq} | ${v.capturedBy} | ${v.state} | ${v.size} B | ${fmt.format(Date(v.capturedAt))} | sha=${v.sha256.take(12)}"
                }.ifEmpty { "(no versions recorded)" }
                return ToolExecutionResult(
                    "[artifact_list | versions | $relPath | ${versions.size} version(s)]\n$body",
                    true, toolTitle = title,
                )
            }
            val rows = artifactDao.listArtifacts(sessionId).filter { it.deletedAt == null }
            if (rows.isEmpty()) {
                return ToolExecutionResult("[artifact_list | session=$sessionId | 0 artifacts]", true, toolTitle = title)
            }
            val body = rows.sortedByDescending { it.updatedAt }.take(limit).joinToString("\n") { a ->
                "- ${a.relPath} | ${a.size} B | ${a.mime ?: "?"} | ${fmt.format(Date(a.updatedAt))} | sha=${a.sha256.take(12)}"
            }
            ToolExecutionResult(
                "[artifact_list | session=$sessionId | ${rows.size} artifact(s)]\n$body",
                true, toolTitle = title,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolExecutionResult("Error: artifact list failed: ${e.message}", false, toolTitle = title)
        }
    }
}

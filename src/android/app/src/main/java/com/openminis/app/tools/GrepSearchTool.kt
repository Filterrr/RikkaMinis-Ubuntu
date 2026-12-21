package com.openminis.app.tools

import android.content.Context
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import org.json.JSONObject
import java.io.File

/**
 * [T-agent-file-tools] Regex content search across files — RE2J so a
 * pathological pattern cannot hang the agent loop. Read-only.
 */
object GrepSearchTool {
    const val NAME = "grep_search"
    private const val DEFAULT_MAX = 50
    private const val HARD_MAX = 200
    private const val MAX_FILE_BYTES = 2L * 1024 * 1024
    private const val MAX_SCANNED_FILES = 5_000
    private const val MAX_DEPTH = 16

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Search file contents with a regular expression (RE2 syntax, linear time). " +
            "Returns matches as 'relativePath:line: text'. " +
            "Skips binary files and files larger than 2 MB. " +
            "Use 'glob' to restrict which files are searched (e.g. *.kt). " +
            "Hidden files/directories are skipped.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Search for TODO."),
            "pattern" to AgentToolParam("string", "Regular expression to search for."),
            "path" to AgentToolParam("string", "File or directory to search (default /var/minis/workspace)."),
            "glob" to AgentToolParam("string", "Optional file-name glob filter, e.g. *.kt or **/*.md."),
            "max_results" to AgentToolParam("integer", "Maximum matching lines (default $DEFAULT_MAX, max $HARD_MAX)."),
            "case_sensitive" to AgentToolParam("boolean", "Case-sensitive match (default true)."),
            "context_lines" to AgentToolParam("integer", "Lines of context around each match (0-3, default 0)."),
        ),
        required = listOf("tool_title", "pattern"),
        propertyOrdering = listOf("tool_title", "pattern", "path", "glob", "max_results", "case_sensitive", "context_lines"),
    )

    fun execute(argsJson: String, sessionId: String?, context: Context?): ToolExecutionResult {
        return try {
            executeImpl(argsJson, sessionId, context)
        } catch (e: Exception) {
            ToolExecutionResult("Error: grep_search failed: ${e.message ?: e.javaClass.simpleName}", false, toolTitle = NAME)
        }
    }

    private fun executeImpl(argsJson: String, sessionId: String?, context: Context?): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid grep_search arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val patternText = args.optString("pattern", "")
        if (patternText.isEmpty()) {
            return ToolExecutionResult("Error: 'pattern' is required.", false, toolTitle = title)
        }
        val compiled = GrepCore.compile(patternText, args.optBoolean("case_sensitive", true))
            ?: return ToolExecutionResult("Error: invalid regular expression: $patternText", false, toolTitle = title)
        val rawPath = args.optString("path", "").trim().ifBlank { "/var/minis/workspace" }
        val glob = args.optString("glob", "").trim().ifBlank { null }
        val maxResults = args.optInt("max_results", DEFAULT_MAX).coerceIn(1, HARD_MAX)
        val contextLines = args.optInt("context_lines", 0).coerceIn(0, 3)

        val base = FileGlobTool.resolveHostPath(sessionId, context, rawPath)
            ?: return ToolExecutionResult("Error: cannot resolve path: $rawPath", false, toolTitle = title)
        if (!base.exists()) {
            return ToolExecutionResult("Error: path not found: $rawPath", false, toolTitle = title)
        }
        val baseCanonical = try {
            base.canonicalPath
        } catch (e: Exception) {
            return ToolExecutionResult("Error: cannot resolve path: ${e.message}", false, toolTitle = title)
        }

        val matcher = glob?.let { GlobCore.compile(it) }
        val out = ArrayList<String>()
        var hitCap = false
        var filesScanned = 0
        var filesWithMatches = 0

        fun scanFile(file: File) {
            if (file.length() > MAX_FILE_BYTES) return
            val bytes = try {
                file.readBytes()
            } catch (_: Exception) {
                return
            }
            if (GrepCore.looksBinary(bytes)) return
            val text = bytes.toString(Charsets.UTF_8)
            // Single-file searches have no relative path — show the file name
            // instead of an empty prefix (":12: text").
            val rel = if (base.isFile) file.name else runCatching {
                file.canonicalPath.removePrefix("$baseCanonical${File.separator}")
            }.getOrDefault(file.name)
            val (matches, capped) = GrepCore.scan(text, compiled, maxResults - out.size + 1, contextLines)
            if (matches.isNotEmpty()) {
                filesWithMatches++
                for (m in matches) {
                    if (out.size >= maxResults) {
                        hitCap = true
                        break
                    }
                    out.add("$rel:$m")
                }
            }
            if (capped) hitCap = true
        }

        if (base.isFile) {
            filesScanned = 1
            scanFile(base)
        } else {
            val stack = ArrayDeque<Pair<File, Int>>()
            stack.addLast(base to 0)
            while (stack.isNotEmpty() && out.size < maxResults && !hitCap) {
                val (dir, depth) = stack.removeLast()
                val children = try {
                    dir.listFiles()
                } catch (_: Exception) {
                    null
                } ?: continue
                for (child in children.sortedBy { it.name }) {
                    if (child.name.startsWith(".")) continue
                    val canonical = try {
                        child.canonicalPath
                    } catch (_: Exception) {
                        continue
                    }
                    if (canonical != baseCanonical && !canonical.startsWith("$baseCanonical${File.separator}")) continue
                    if (child.isDirectory) {
                        if (depth < MAX_DEPTH) stack.addLast(child to depth + 1)
                        continue
                    }
                    val rel = canonical.removePrefix("$baseCanonical${File.separator}")
                    if (matcher != null && !matcher.matches(rel)) continue
                    if (filesScanned >= MAX_SCANNED_FILES) {
                        hitCap = true
                        break
                    }
                    filesScanned++
                    scanFile(child)
                    if (out.size >= maxResults) {
                        hitCap = true
                        break
                    }
                }
            }
        }

        val header = "[grep_search | pattern=$patternText | path=$rawPath | " +
            "${out.size} matches in $filesWithMatches file(s), $filesScanned scanned" +
            (if (hitCap) " | TRUNCATED" else "") + "]"
        val body = if (out.isEmpty()) "(no matches)" else out.joinToString("\n")
        return ToolExecutionResult("$header\n$body", true, toolTitle = title)
    }
}

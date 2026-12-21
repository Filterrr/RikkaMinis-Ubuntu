package com.openminis.app.tools

import android.content.Context
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import com.openminis.app.sandbox.PRootKernel
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [T-agent-file-tools] Structured file discovery — the agent no longer has to
 * hand-roll `find`/`ls` through shell_execute (quoting bugs, no truncation
 * contract, no binary guard).
 */
object FileGlobTool {
    const val NAME = "file_glob"
    private const val DEFAULT_MAX = 200
    private const val HARD_MAX = 1000
    private const val MAX_SCANNED = 50_000
    private const val MAX_DEPTH = 16

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Find files by glob pattern under a directory. " +
            "Patterns: * (any chars except /), ? (one char), ** (any depth, e.g. src/**/*.kt), {a,b} alternation. " +
            "A pattern without '/' is matched against file names only (so *.kt finds nested files); " +
            "a pattern with '/' is matched against the path relative to 'path'. " +
            "Hidden entries (starting with '.') are skipped unless include_hidden=true. " +
            "Returns one line per match: relativePath<TAB>size bytes<TAB>modified time.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Find Kotlin files."),
            "path" to AgentToolParam("string", "Base directory to search (default /var/minis/workspace)."),
            "pattern" to AgentToolParam("string", "Glob pattern, e.g. **/*.kt or *.md (default *)."),
            "max_results" to AgentToolParam("integer", "Maximum matches to return (default $DEFAULT_MAX, max $HARD_MAX)."),
            "include_dirs" to AgentToolParam("boolean", "Include matching directories in the results (default false)."),
            "include_hidden" to AgentToolParam("boolean", "Include dot-files/dot-directories (default false)."),
        ),
        required = listOf("tool_title", "pattern"),
        propertyOrdering = listOf("tool_title", "path", "pattern", "max_results", "include_dirs", "include_hidden"),
    )

    fun execute(argsJson: String, sessionId: String?, context: Context?): ToolExecutionResult {
        return try {
            executeImpl(argsJson, sessionId, context)
        } catch (e: Exception) {
            ToolExecutionResult("Error: file_glob failed: ${e.message ?: e.javaClass.simpleName}", false, toolTitle = NAME)
        }
    }

    private fun executeImpl(argsJson: String, sessionId: String?, context: Context?): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid file_glob arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val rawPath = args.optString("path", "").trim().ifBlank { "/var/minis/workspace" }
        val pattern = args.optString("pattern", "").trim().ifBlank { "*" }
        val maxResults = args.optInt("max_results", DEFAULT_MAX).coerceIn(1, HARD_MAX)
        val includeDirs = args.optBoolean("include_dirs", false)
        val includeHidden = args.optBoolean("include_hidden", false)

        val base = resolveHostPath(sessionId, context, rawPath)
            ?: return ToolExecutionResult("Error: cannot resolve path: $rawPath", false, toolTitle = title)
        if (!base.exists()) {
            return ToolExecutionResult("Error: path not found: $rawPath", false, toolTitle = title)
        }

        val baseCanonical = try {
            base.canonicalPath
        } catch (e: Exception) {
            return ToolExecutionResult("Error: cannot resolve path: ${e.message}", false, toolTitle = title)
        }
        val matcher = GlobCore.compile(pattern)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val lines = ArrayList<String>()
        var scanned = 0
        var truncated = false

        if (base.isFile) {
            if (matcher.matches(base.name)) {
                lines.add("${base.name}\t${base.length()} B\t${fmt.format(Date(base.lastModified()))}")
            }
        } else {
            val stack = ArrayDeque<Pair<File, Int>>()
            stack.addLast(base to 0)
            while (stack.isNotEmpty() && lines.size < maxResults && !truncated) {
                val (dir, depth) = stack.removeLast()
                val children = try {
                    dir.listFiles()
                } catch (_: Exception) {
                    null
                } ?: continue
                val sorted = children.sortedBy { it.name }
                for (child in sorted) {
                    scanned++
                    if (scanned > MAX_SCANNED) {
                        truncated = true
                        break
                    }
                    if (!includeHidden && child.name.startsWith(".")) continue
                    val canonical = try {
                        child.canonicalPath
                    } catch (_: Exception) {
                        continue
                    }
                    if (canonical != baseCanonical && !canonical.startsWith("$baseCanonical${File.separator}")) continue
                    val rel = canonical.removePrefix("$baseCanonical${File.separator}")
                    if (child.isDirectory) {
                        if (includeDirs && matcher.matches(rel)) {
                            lines.add("$rel/\t-\t${fmt.format(Date(child.lastModified()))}")
                            if (lines.size >= maxResults) break
                        }
                        if (depth < MAX_DEPTH) stack.addLast(child to depth + 1)
                    } else if (matcher.matches(rel)) {
                        lines.add("$rel\t${child.length()} B\t${fmt.format(Date(child.lastModified()))}")
                        if (lines.size >= maxResults) break
                    }
                }
            }
        }

        val header = "[file_glob | base=$rawPath | pattern=$pattern | ${lines.size} matches" +
            (if (truncated) " | TRUNCATED: scan budget hit" else "") + "]"
        val body = if (lines.isEmpty()) "(no matches)" else lines.joinToString("\n")
        return ToolExecutionResult("$header\n$body", true, toolTitle = title)
    }

    internal fun resolveHostPath(sessionId: String?, context: Context?, linuxPath: String): File? =
        if (sessionId != null && context != null) {
            PRootKernel.resolveSessionHostPath(sessionId, linuxPath, context)
        } else {
            PRootKernel.resolveHostPath(linuxPath)
        }
}

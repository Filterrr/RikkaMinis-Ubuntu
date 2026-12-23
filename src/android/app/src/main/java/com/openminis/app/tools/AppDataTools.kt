package com.openminis.app.tools

import android.content.Context
import android.content.Intent
import com.openminis.app.data.db.UsageRecord
import com.openminis.app.data.db.WorkflowRunEntity
import com.openminis.app.data.db.WorkflowTemplateEntity
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.usage.UsageAggregator
import com.openminis.app.data.usage.UsageRow
import com.openminis.app.offload.ModelUseManager
import com.openminis.app.speech.ReadAloudController
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [T-agent-data-tools] Read-only views over app data that already exists:
 * projects, models, usage, workflow templates — plus two small device actions
 * (share sheet, read aloud). Parent-only (APP_DATA / MEDIA_OUTPUT are not in
 * SUBAGENT_BASE).
 */

object ProjectListTool {
    const val NAME = "project_list"

    data class Row(val id: String, val name: String, val description: String?)

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "List active projects (project spaces that group sessions and share a workspace directory). " +
            "Marks the project this session is currently bound to, if any. " +
            "Use project_bind to bind or unbind this session.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. List projects."),
        ),
        required = listOf("tool_title"),
        propertyOrdering = listOf("tool_title"),
    )

    fun execute(argsJson: String, rows: List<Row>, currentProjectId: String?): ToolExecutionResult {
        val title = try {
            JSONObject(argsJson).optString("tool_title", NAME).ifBlank { NAME }
        } catch (_: Exception) {
            NAME
        }
        if (rows.isEmpty()) {
            return ToolExecutionResult("[project_list | 0 active projects]", true, toolTitle = title)
        }
        val body = rows.joinToString("\n") { p ->
            val mark = if (p.id == currentProjectId) " *current*" else ""
            "- ${p.name} | id=${p.id}$mark" +
                if (!p.description.isNullOrBlank()) " | ${p.description.replace('\n', ' ').take(100)}" else ""
        }
        return ToolExecutionResult("[project_list | ${rows.size} project(s)]\n$body", true, toolTitle = title)
    }
}

object ProjectBindTool {
    const val NAME = "project_bind"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Bind this session to a project (by name or id), or unbind it with project='none'. " +
            "Binding gives the session the project's shared workspace directory and prompt context. " +
            "Use project_list to see projects.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Bind session to project."),
            "project" to AgentToolParam("string", "Project name or id, or 'none' to unbind."),
        ),
        required = listOf("tool_title", "project"),
        propertyOrdering = listOf("tool_title", "project"),
    )
}

object ModelListTool {
    const val NAME = "model_list"
    private const val MAX_CHARS = 12_000

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "List the models exposed to the Agent Loop, with their id, display name, provider, context window and modalities (e.g. image output). " +
            "Optionally filter by a substring on model id / name / provider. " +
            "Useful before calling image_generate (which model ids exist) or spawn_agent(model=…).",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. List available models."),
            "filter" to AgentToolParam("string", "Optional case-insensitive substring filter."),
        ),
        required = listOf("tool_title"),
        propertyOrdering = listOf("tool_title", "filter"),
    )

    fun execute(argsJson: String, entries: List<ModelEntry>, instances: Map<String, ProviderInstance>): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid model_list arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val filter = args.optString("filter", "").trim().ifBlank { null }
        val json = ModelUseManager.listModels(entries, instances, filter)
        val truncated = json.length > MAX_CHARS
        val out = "[model_list | ${if (filter == null) "all" else "filter=$filter"} | ${entries.size} agent-loop model(s)]\n" +
            json.take(MAX_CHARS) + if (truncated) "\n... (truncated)" else ""
        return ToolExecutionResult(out, true, toolTitle = title)
    }
}

object UsageSummaryTool {
    const val NAME = "usage_summary"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Summarize token usage (input, output, cache read/write) per model, optionally limited to the last N days. " +
            "Uses the same aggregation as the Usage screen: one line per model with totals, distinct days and sessions.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Show token usage."),
            "days" to AgentToolParam("integer", "Look-back window in days (default 30; 0 = all time)."),
        ),
        required = listOf("tool_title"),
        propertyOrdering = listOf("tool_title", "days"),
    )

    fun execute(argsJson: String, records: List<UsageRecord>): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid usage_summary arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val days = args.optInt("days", 30).coerceIn(0, 3650)
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val rows = records.map {
            UsageRow(
                modelId = it.modelId,
                tokenUsageJson = it.tokenUsage,
                createdAtMs = it.createdAt,
                sessionId = it.sessionId,
            )
        }
        val aggregated = UsageAggregator.aggregate(rows, dayFormat = { ms -> fmt.format(Date(ms)) })
        val stats = aggregated.values.map { s ->
            AppDataFormat.UsageStat(
                modelId = s.modelId,
                inputTokens = s.inputTokens,
                outputTokens = s.outputTokens,
                cacheReadTokens = s.cacheReadTokens,
                cacheCreationTokens = s.cacheCreationTokens,
                days = s.distinctDays.size,
                sessions = s.distinctSessions.size,
            )
        }
        return ToolExecutionResult(AppDataFormat.usageSummary(stats, days), true, toolTitle = title)
    }
}

object WorkflowListTool {
    const val NAME = "workflow_list"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "List workflow templates and the workflow runs that belong to this session (run id, execution state, acceptance state). " +
            "Workflow runs are advanced in the app's workflow run screen (acceptance is decided there, not by the agent).",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. List workflows."),
        ),
        required = listOf("tool_title"),
        propertyOrdering = listOf("tool_title"),
    )

    fun execute(argsJson: String, templates: List<WorkflowTemplateEntity>, runs: List<WorkflowRunEntity>): ToolExecutionResult {
        val title = try {
            JSONObject(argsJson).optString("tool_title", NAME).ifBlank { NAME }
        } catch (_: Exception) {
            NAME
        }
        val sb = StringBuilder()
        sb.append("[workflow_list | ${templates.size} template(s) | ${runs.size} run(s) in this session]")
        if (templates.isNotEmpty()) {
            sb.append("\nTemplates:")
            for (t in templates) {
                sb.append("\n- ${t.name} | id=${t.id} | v${t.currentVersion}")
                t.description?.takeIf { it.isNotBlank() }?.let { sb.append(" | ${it.replace('\n', ' ').take(80)}") }
            }
        }
        if (runs.isNotEmpty()) {
            sb.append("\nRuns (this session):")
            for (r in runs.take(20)) {
                sb.append("\n- run=${r.id} | template=${r.templateId} | state=${r.state} | acceptance=${r.acceptanceState}")
            }
        }
        return ToolExecutionResult(sb.toString(), true, toolTitle = title)
    }
}

object ShareTextTool {
    const val NAME = "share_text"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Open the system share sheet with the given text (and optional subject) so the user can send it to another app. " +
            "Only call this when the user explicitly asks to share something; it opens a UI chooser.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Share the summary."),
            "text" to AgentToolParam("string", "The text to share."),
            "subject" to AgentToolParam("string", "Optional subject line (used by email apps)."),
        ),
        required = listOf("tool_title", "text"),
        propertyOrdering = listOf("tool_title", "text", "subject"),
    )

    fun execute(argsJson: String, context: Context): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid share_text arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val text = args.optString("text", "")
        if (text.isBlank()) {
            return ToolExecutionResult("Error: 'text' is required.", false, toolTitle = title)
        }
        val subject = args.optString("subject", "").trim()
        return try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                if (subject.isNotEmpty()) putExtra(Intent.EXTRA_SUBJECT, subject)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(send, title).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(chooser)
            ToolExecutionResult("Share sheet opened for ${text.length} characters.", true, toolTitle = title)
        } catch (e: Exception) {
            ToolExecutionResult("Error: could not open share sheet: ${e.message}", false, toolTitle = title)
        }
    }
}

object ReadAloudTool {
    const val NAME = "read_aloud"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Read text aloud with the device's text-to-speech engine (QUEUE_FLUSH: stops current speech). " +
            "action=speak (default) reads 'text'; action=stop stops playback.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Read the answer aloud."),
            "action" to AgentToolParam("string", "speak | stop", enumValues = listOf("speak", "stop")),
            "text" to AgentToolParam("string", "Text to read (required for action=speak)."),
        ),
        required = listOf("tool_title"),
        propertyOrdering = listOf("tool_title", "action", "text"),
    )

    suspend fun execute(argsJson: String, context: Context): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid read_aloud arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val action = args.optString("action", "speak").trim().lowercase().ifBlank { "speak" }
        if (action == "stop") {
            runCatching { ReadAloudController.stop() }
            return ToolExecutionResult("Stopped reading aloud.", true, toolTitle = title)
        }
        val text = args.optString("text", "").trim()
        if (text.isEmpty()) {
            return ToolExecutionResult("Error: 'text' is required for action=speak.", false, toolTitle = title)
        }
        // Initialize without speaking, then wait up to 2 s (the same budget
        // as android-speak). Using speak() to initialize submits twice on a
        // hot engine, and the second QUEUE_FLUSH cancels the first utterance.
        //
        // MUST run on the main thread: TextToSpeech's constructor creates a
        // `new Handler()`, which throws "Can't create handler inside thread
        // that has not called Looper.prepare()" on a Dispatchers.IO thread
        // (the agent loop runs there). ChatScreen's own read-aloud button is
        // on Main, which is why this never showed up before.
        return try {
            val generation = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                ReadAloudController.ensureInitialized(context)
            }
            var waited = 0
            while (!ReadAloudController.isReady && waited < 2_000) {
                kotlinx.coroutines.delay(50)
                waited += 50
            }
            if (!ReadAloudController.isReady) {
                return ToolExecutionResult(
                    "TTS engine is not ready after ${waited}ms (no engine installed, or still initializing). " +
                        "Ask the user to check Settings → System TTS.",
                    false, toolTitle = title,
                )
            }
            val submitted = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                ReadAloudController.speakIfNotStopped(context, text, generation)
            }
            if (!submitted) {
                return ToolExecutionResult("Stopped reading aloud.", true, toolTitle = title)
            }
            ToolExecutionResult("Reading aloud (${text.length} chars).", true, toolTitle = title)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolExecutionResult("Error: read_aloud failed: ${e.message ?: e.javaClass.simpleName}", false, toolTitle = title)
        }
    }
}

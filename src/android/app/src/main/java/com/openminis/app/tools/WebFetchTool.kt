package com.openminis.app.tools

import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * [T-agent-http-tools] One-shot URL → readable text. Cheaper than the
 * browser_use navigate → wait_for_dom_stable → get_readable dance for
 * static pages, and works without a WebView.
 */
object WebFetchTool {
    const val NAME = "web_fetch"
    private const val DEFAULT_MAX_CHARS = 20_000
    private const val HARD_MAX_CHARS = 100_000

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Fetch a URL and return its readable text. " +
            "HTML is stripped of scripts/styles/tags into plain text; JSON, plain text and XML are returned as-is. " +
            "Returns '[title] …' when an HTML <title> exists. " +
            "Use this for static pages; for JS-rendered pages or clicking, use browser_use.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Read release notes."),
            "url" to AgentToolParam("string", "http(s) URL to fetch."),
            "max_chars" to AgentToolParam("integer", "Maximum characters to return (default $DEFAULT_MAX_CHARS, max $HARD_MAX_CHARS)."),
            "timeout" to AgentToolParam("integer", "Timeout in seconds (5-120, default 30)."),
        ),
        required = listOf("tool_title", "url"),
        propertyOrdering = listOf("tool_title", "url", "max_chars", "timeout"),
    )

    suspend fun execute(argsJson: String): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid web_fetch arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val rawUrl = args.optString("url", "").trim()
        val url = rawUrl.toHttpUrlOrNull()
            ?: return ToolExecutionResult("Error: invalid or non-http(s) URL: $rawUrl", false, toolTitle = title)
        val maxChars = args.optInt("max_chars", DEFAULT_MAX_CHARS).coerceIn(1, HARD_MAX_CHARS)
        val timeout = args.optInt("timeout", 30).coerceIn(5, 120)

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", AgentHttp.UA)
            .header("Accept", "text/html,application/xhtml+xml,application/json,text/plain;q=0.9,*/*;q=0.8")
            .get()
            .build()

        return try {
            withContext(Dispatchers.IO) {
                val client: OkHttpClient = AgentHttp.clientFor(timeout)
                client.newCall(request).execute().use { resp ->
                    val ct = resp.header("Content-Type").orEmpty().lowercase()
                    if (!resp.isSuccessful) {
                        return@withContext ToolExecutionResult(
                            "Error: HTTP ${resp.code} ${resp.message} for $rawUrl", false, toolTitle = title,
                        )
                    }
                    // Bounded read: a multi-hundred-MB page must not be pulled
                    // into memory just to be truncated to maxChars afterwards.
                    val readCap = maxChars.toLong() * 4L + 4096L
                    val raw = try {
                        resp.peekBody(readCap).string()
                    } catch (_: Exception) {
                        ""
                    }
                    val readCapped = raw.length.toLong() >= readCap
                    val isHtml = ct.contains("text/html") || ct.contains("application/xhtml") ||
                        (ct.isEmpty() && raw.trimStart().startsWith("<"))
                    val text: String
                    val prefix: String
                    if (isHtml) {
                        val pageTitle = HtmlText.title(raw)
                        text = HtmlText.strip(raw)
                        prefix = if (pageTitle.isNotEmpty()) "[$pageTitle]\n" else ""
                    } else {
                        text = raw
                        prefix = ""
                    }
                    val combined = prefix + text
                    val truncated = combined.length > maxChars
                    val out = buildString {
                        append("[web_fetch | ${url.host} | $ct | ${raw.length} bytes")
                        if (truncated || readCapped) append(" | TRUNCATED to $maxChars chars")
                        append("]\n")
                        append(combined.take(maxChars))
                    }
                    ToolExecutionResult(out, true, toolTitle = title)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolExecutionResult("Error: web_fetch failed: ${e.message ?: e.javaClass.simpleName}", false, toolTitle = title)
        }
    }
}

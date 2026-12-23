package com.openminis.app.tools

import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * [T-agent-http-tools] Shared HTTP plumbing for http_request / web_fetch.
 * A plain OkHttp client (same as SkillRepository / UpdateChecker use) — NOT a
 * provider call, so the ProviderBoundary gate stays satisfied.
 */
internal object AgentHttp {
    const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    private val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun clientFor(timeoutSeconds: Int): OkHttpClient {
        val t = timeoutSeconds.coerceIn(5, 120)
        return base.newBuilder()
            .callTimeout(t.toLong(), TimeUnit.SECONDS)
            .build()
    }

    data class BodyPreview(val text: String, val byteCount: Long, val truncated: Boolean)

    /** One lookahead byte distinguishes an exact fit from a truncated body.
     * I/O errors deliberately escape to the tool's error handler; an empty body
     * is valid, but a broken body is not. Memory stays bounded by byteCap + 1.
     */
    fun readPreview(response: Response, byteCap: Long): BodyPreview {
        require(byteCap in 1..(2L * 1024 * 1024))
        return response.peekBody(byteCap + 1).use { preview ->
            val size = preview.contentLength()
            val kept = minOf(size, byteCap)
            val bytes = preview.source().readByteArray(kept)
            val text = bytes.toResponseBody(preview.contentType()).string()
            BodyPreview(text, kept, size > byteCap)
        }
    }

    /** Fixed allowlist, one bounded value per name; never dump cookies. */
    fun responseHeaders(response: Response): String = buildString {
        for (name in listOf("ETag", "Retry-After", "Location", "Content-Length")) {
            val value = response.header(name) ?: continue
            append(" | ").append(name).append(": ")
            append(value.take(512).map { if (it.isISOControl()) ' ' else it }.joinToString(""))
            if (value.length > 512) append("…")
        }
    }
}

/**
 * Generic HTTP request tool: the structured replacement for `curl` through
 * shell_execute. Only http/https URLs; response body is truncated.
 */
object HttpRequestTool {
    const val NAME = "http_request"
    private const val DEFAULT_MAX_CHARS = 20_000
    private const val HARD_MAX_CHARS = 100_000
    private val METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Make an HTTP request and return the status line, response headers summary and body. " +
            "Only http:// and https:// URLs. " +
            "Pass 'headers_json' as a JSON object string (e.g. {\"Authorization\":\"Bearer …\"}) and 'body' as the raw request body. " +
            "If content_type is omitted and body looks like JSON, application/json is used. " +
            "Response body is truncated to max_chars. Use web_fetch for reading web pages as clean text.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Fetch GitHub API."),
            "url" to AgentToolParam("string", "http(s) URL."),
            "method" to AgentToolParam("string", "HTTP method (default GET).", enumValues = METHODS),
            "headers_json" to AgentToolParam("string", "Optional JSON object of request headers."),
            "body" to AgentToolParam("string", "Optional request body (string)."),
            "content_type" to AgentToolParam("string", "Optional Content-Type for the body."),
            "timeout" to AgentToolParam("integer", "Timeout in seconds (5-120, default 30)."),
            "max_chars" to AgentToolParam("integer", "Maximum response characters to return (default $DEFAULT_MAX_CHARS, max $HARD_MAX_CHARS)."),
        ),
        required = listOf("tool_title", "url"),
        propertyOrdering = listOf("tool_title", "url", "method", "headers_json", "body", "content_type", "timeout", "max_chars"),
    )

    suspend fun execute(argsJson: String): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid http_request arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val rawUrl = args.optString("url", "").trim()
        val url = rawUrl.toHttpUrlOrNull()
            ?: return ToolExecutionResult("Error: invalid or non-http(s) URL: $rawUrl", false, toolTitle = title)
        val method = args.optString("method", "GET").trim().uppercase().ifBlank { "GET" }
        if (method !in METHODS) {
            return ToolExecutionResult("Error: unsupported method '$method'. Use one of: ${METHODS.joinToString(", ")}", false, toolTitle = title)
        }
        val timeout = args.optInt("timeout", 30).coerceIn(5, 120)
        val maxChars = args.optInt("max_chars", DEFAULT_MAX_CHARS).coerceIn(1, HARD_MAX_CHARS)
        val bodyText = args.optString("body", "")
        val contentType = args.optString("content_type", "").trim().ifBlank {
            val t = bodyText.trimStart()
            if (t.startsWith("{") || t.startsWith("[")) "application/json; charset=utf-8" else "text/plain; charset=utf-8"
        }

        val builder = Request.Builder().url(url).header("User-Agent", AgentHttp.UA)
        args.optString("headers_json", "").trim().takeIf { it.isNotEmpty() }?.let { raw ->
            try {
                val obj = JSONObject(raw)
                for (k in obj.keys()) builder.header(k, obj.optString(k, ""))
            } catch (e: Exception) {
                return ToolExecutionResult("Error: headers_json is not valid JSON: ${e.message}", false, toolTitle = title)
            }
        }

        val needsBody = method == "POST" || method == "PUT" || method == "PATCH" || method == "DELETE"
        val requestBody = if (needsBody) bodyText.toRequestBody(contentType.toMediaTypeOrNull()) else null
        builder.method(method, requestBody)

        return try {
            withContext(Dispatchers.IO) {
                val started = System.currentTimeMillis()
                AgentHttp.clientFor(timeout).newCall(builder.build()).execute().use { resp ->
                    val elapsed = System.currentTimeMillis() - started
                    val ct = resp.header("Content-Type").orEmpty().take(256)
                    val preview = AgentHttp.readPreview(resp, maxChars.toLong() * 4L + 4096L)
                    val text = preview.text.take(maxChars)
                    val truncated = preview.truncated || preview.text.length > maxChars
                    val out = buildString {
                        append("[HTTP ${resp.code} ${resp.message} | $ct | ${elapsed}ms")
                        if (truncated) append(" | TRUNCATED to $maxChars chars")
                        append(AgentHttp.responseHeaders(resp))
                        append("]\n")
                        if (text.isNotEmpty()) append(text)
                    }
                    ToolExecutionResult(out, resp.isSuccessful, toolTitle = title)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolExecutionResult("Error: HTTP request failed: ${e.message ?: e.javaClass.simpleName}", false, toolTitle = title)
        }
    }
}

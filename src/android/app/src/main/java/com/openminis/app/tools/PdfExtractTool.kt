package com.openminis.app.tools

import android.content.Context
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import org.json.JSONObject
import java.io.File

/**
 * [T-agent-file-tools] PDF → text. pdfbox-android (Apache 2.0) — the stock
 * android.graphics.pdf.PdfRenderer can only rasterize pages, it has no text
 * extraction API.
 */
object PdfExtractTool {
    const val NAME = "pdf_extract"
    private const val DEFAULT_MAX_CHARS = 30_000
    private const val HARD_MAX_CHARS = 100_000

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Extract text from a PDF file. " +
            "Returns page count, metadata and the extracted text (truncated to max_chars). " +
            "Optionally limit to a page range, e.g. pages='1-5' or '3'.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Read the PDF report."),
            "path" to AgentToolParam("string", "Absolute Linux path to the PDF file."),
            "pages" to AgentToolParam("string", "Optional page range: '3', '1-5', or '1,3,5'."),
            "max_chars" to AgentToolParam("integer", "Maximum characters to return (default $DEFAULT_MAX_CHARS, max $HARD_MAX_CHARS)."),
        ),
        required = listOf("tool_title", "path"),
        propertyOrdering = listOf("tool_title", "path", "pages", "max_chars"),
    )

    fun execute(argsJson: String, sessionId: String?, context: Context?): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid pdf_extract arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val path = args.optString("path", "").trim()
        if (path.isEmpty()) {
            return ToolExecutionResult("Error: 'path' is required.", false, toolTitle = title)
        }
        val maxChars = args.optInt("max_chars", DEFAULT_MAX_CHARS).coerceIn(1, HARD_MAX_CHARS)
        val pageSpec = args.optString("pages", "").trim().ifBlank { null }

        val file = FileGlobTool.resolveHostPath(sessionId, context, path)
            ?: return ToolExecutionResult("Error: cannot resolve path: $path", false, toolTitle = title)
        if (!file.exists() || !file.isFile) {
            return ToolExecutionResult("Error: file not found: $path", false, toolTitle = title)
        }
        if (context != null) {
            runCatching {
                com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext)
            }
        }

        return try {
            val doc = com.tom_roush.pdfbox.pdmodel.PDDocument.load(file)
            doc.use {
                val pageCount = it.numberOfPages
                val wanted = parsePageRange(pageSpec, pageCount)
                if (wanted != null && wanted.isEmpty()) {
                    return ToolExecutionResult(
                        "Error: 'pages=$pageSpec' matched no pages (document has $pageCount page(s); use e.g. 1-3 or 2).",
                        false, toolTitle = title,
                    )
                }
                val stripper = com.tom_roush.pdfbox.text.PDFTextStripper()
                val sb = StringBuilder()
                if (wanted == null) {
                    stripper.startPage = 1
                    stripper.endPage = pageCount
                    sb.append(stripper.getText(it))
                } else {
                    for (p in wanted) {
                        if (p < 1 || p > pageCount) continue
                        stripper.startPage = p
                        stripper.endPage = p
                        sb.append(stripper.getText(it)).append('\n')
                    }
                }
                val text = sb.toString().trim()
                val truncated = text.length > maxChars
                val info = it.documentInformation
                val meta = buildList {
                    info?.title?.takeIf { t -> t.isNotBlank() }?.let { add("title=$it") }
                    info?.author?.takeIf { a -> a.isNotBlank() }?.let { add("author=$it") }
                }.joinToString(" | ")
                val out = buildString {
                    append("[pdf_extract | $path | $pageCount page(s)")
                    if (pageSpec != null) append(" | pages=$pageSpec")
                    if (meta.isNotEmpty()) append(" | $meta")
                    if (truncated) append(" | TRUNCATED to $maxChars chars")
                    append("]\n")
                    append(text.take(maxChars).ifEmpty { "(no extractable text — scanned PDF? OCR is needed)" })
                }
                ToolExecutionResult(out, true, toolTitle = title)
            }
        } catch (e: Exception) {
            ToolExecutionResult("Error: PDF extract failed: ${e.message ?: e.javaClass.simpleName}", false, toolTitle = title)
        }
    }

    /** Parse '3', '1-5', '1,3,5' into 1-based page numbers; null = all pages. */
    internal fun parsePageRange(spec: String?, pageCount: Int): List<Int>? {
        if (spec.isNullOrBlank()) return null
        val out = LinkedHashSet<Int>()
        for (part in spec.split(',')) {
            val t = part.trim()
            if (t.isEmpty()) continue
            val dash = t.indexOf('-')
            if (dash > 0) {
                val a = t.substring(0, dash).trim().toIntOrNull() ?: continue
                val b = t.substring(dash + 1).trim().toIntOrNull() ?: continue
                for (p in minOf(a, b)..maxOf(a, b)) if (p in 1..pageCount) out.add(p)
            } else {
                t.toIntOrNull()?.let { if (it in 1..pageCount) out.add(it) }
            }
        }
        return out.sorted()
    }
}

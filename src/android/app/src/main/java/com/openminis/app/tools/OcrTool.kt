package com.openminis.app.tools

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume

/**
 * [T-agent-file-tools] OCR an image file with ML Kit (bundled models, works
 * offline without Google Play Services). Returns recognized text.
 */
object OcrTool {
    const val NAME = "ocr"
    private const val MAX_EDGE = 2048
    private const val DEFAULT_MAX_CHARS = 20_000

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Run OCR on an image file and return the recognized text. " +
            "Uses on-device ML Kit text recognition (works offline). " +
            "language: 'zh' (Chinese + Latin, default) or 'en' (Latin only). " +
            "Images larger than 2048px are downscaled before recognition.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. OCR the receipt."),
            "path" to AgentToolParam("string", "Absolute Linux path to the image file."),
            "language" to AgentToolParam("string", "Text script: zh (default, Chinese+Latin) or en (Latin).", enumValues = listOf("zh", "en")),
            "max_chars" to AgentToolParam("integer", "Maximum characters to return (default $DEFAULT_MAX_CHARS)."),
        ),
        required = listOf("tool_title", "path"),
        propertyOrdering = listOf("tool_title", "path", "language", "max_chars"),
    )

    suspend fun execute(argsJson: String, sessionId: String?, context: Context?): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid ocr arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val path = args.optString("path", "").trim()
        if (path.isEmpty()) {
            return ToolExecutionResult("Error: 'path' is required.", false, toolTitle = title)
        }
        if (context == null) {
            return ToolExecutionResult("Error: OCR needs an Android context (not available in this host).", false, toolTitle = title)
        }
        val maxChars = args.optInt("max_chars", DEFAULT_MAX_CHARS).coerceIn(1, 100_000)
        val language = args.optString("language", "zh").trim().lowercase()

        val file = FileGlobTool.resolveHostPath(sessionId, context, path)
            ?: return ToolExecutionResult("Error: cannot resolve path: $path", false, toolTitle = title)
        if (!file.exists() || !file.isFile) {
            return ToolExecutionResult("Error: file not found: $path", false, toolTitle = title)
        }

        val recognizer: TextRecognizer = try {
            if (language == "en") {
                TextRecognition.getClient(com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS)
            } else {
                TextRecognition.getClient(com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions.Builder().build())
            }
        } catch (e: Exception) {
            return ToolExecutionResult("Error: OCR engine unavailable: ${e.message}", false, toolTitle = title)
        }

        return try {
            val image = decodeScaled(file, context)
                ?: return ToolExecutionResult("Error: cannot decode image: $path", false, toolTitle = title)
            val text = suspendCancellableCoroutine<String> { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { result -> if (cont.isActive) cont.resume(result.text) }
                    .addOnFailureListener { e -> if (cont.isActive) cont.resume("__ERROR__:${e.message}") }
            }
            if (text.startsWith("__ERROR__:")) {
                ToolExecutionResult("Error: OCR failed: ${text.removePrefix("__ERROR__:")}", false, toolTitle = title)
            } else {
                val trimmed = text.trim()
                val truncated = trimmed.length > maxChars
                val out = buildString {
                    append("[ocr | $path | language=$language | ${trimmed.length} chars")
                    if (truncated) append(" | TRUNCATED to $maxChars chars")
                    append("]\n")
                    append(trimmed.take(maxChars).ifEmpty { "(no text detected)" })
                }
                ToolExecutionResult(out, true, toolTitle = title)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolExecutionResult("Error: OCR failed: ${e.message ?: e.javaClass.simpleName}", false, toolTitle = title)
        } finally {
            runCatching { recognizer.close() }
        }
    }

    private fun decodeScaled(file: File, context: Context): InputImage? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_EDGE || bounds.outHeight / sample > MAX_EDGE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        return InputImage.fromBitmap(bitmap, 0)
    }
}

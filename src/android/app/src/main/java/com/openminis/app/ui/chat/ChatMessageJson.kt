package com.openminis.app.ui.chat

import com.openminis.app.data.SessionTitleSanitizer
import com.openminis.app.data.model.MediaRef
import org.json.JSONObject

/**
 * Pure JSON/text serialization helpers extracted from ChatViewModel (FE-4
 * route B, fcf9470). State-free and JVM-testable: they take plain values and
 * return strings. [org.json.JSONObject] is available in unit tests via the
 * `org.json:json` test dependency.
 *
 * Note: [escapeJson] is intentionally NOT redefined here — it already lives in
 * [ChatViewModelUtils] (an earlier FE split) and is reused directly by
 * [buildUserPartsJson] / [buildMediaRefPartJson]. This removes a long-standing
 * duplicate `private fun escapeJson` that used to live inside ChatViewModel.
 */

/**
 * Serializes a [MediaRef] into a `{"type":"mediaRef","value":{...}}` JSON
 * fragment. [linuxPath], when present, carries the iSH-visible uploads path
 * through persistence so restored history can reconstruct
 * [com.openminis.app.data.model.AgentContentPart.ImageData] with its original
 * linuxPath.
 */
fun buildMediaRefPartJson(
    ref: MediaRef,
    linuxPath: String? = null,
): String {
    val value = JSONObject()
        .put("id", ref.id)
        .put("relativePath", ref.relativePath)
        .put("mimeType", ref.mimeType)
    if (ref.originalFileName != null) value.put("originalFileName", ref.originalFileName)
    if (linuxPath != null) value.put("linuxPath", linuxPath)
    return JSONObject().put("type", "mediaRef").put("value", value).toString()
}

/**
 * Builds the parts_json array for a user message: a `text` part (omitted when
 * the user only sent attachments with no caption) followed by one `mediaRef`
 * part per persisted image. Mirrors the single-part shape when no attachments.
 *
 * [attachedFilesXml] is the `<user-attached-files>` inventory (non-image file
 * paths/sizes), persisted as a trailing text part so it round-trips through
 * retry / rerun / session-reload (iOS parity).
 */
internal fun buildUserPartsJson(
    text: String,
    mediaRefPartsJson: List<String>,
    attachedFilesXml: String? = null,
    storedTurnIntent: com.openminis.app.conversation.StoredTurnIntent? = null,
    maxLength: Int = Int.MAX_VALUE,
): String {
    val tail = mediaRefPartsJson.toMutableList()
    attachedFilesXml?.let { tail.add("""{"type":"text","value":${escapeJson(it)}}""") }
    storedTurnIntent?.let { tail.add(it.toPartJson()) }
    val suffix = tail.joinToString(",")
    if (text.isEmpty() && mediaRefPartsJson.isNotEmpty() && suffix.length + 2 <= maxLength) return "[$suffix]"

    // ChatRepository otherwise wraps the truncated *raw JSON* in a text part,
    // losing the policy. Fit escaped text to the remaining UTF-16 budget first.
    fun encode(caption: String, rest: String): String {
        val extra = if (rest.isEmpty()) "" else ",$rest"
        return """[{"type":"text","value":${escapeJson(caption)}}$extra]"""
    }
    val marker = "\n[Message truncated]"
    val room = maxLength - encode("", suffix).length
    var used = 0
    var end = 0
    var safeEnd = 0
    while (end < text.length && used <= room) {
        val c = text[end++]
        used += when (c) {
            '"', '\\', '\n', '\r', '\t' -> 2
            else -> if (c.code < 0x20) 6 else 1
        }
        if (used <= room - marker.length - 1 && !c.isHighSurrogate()) safeEnd = end
    }
    if (used <= room) return encode(text, suffix)
    if (room >= marker.length + 1) return encode(text.take(safeEnd) + marker, suffix)
    // The inventory itself cannot fit. Never cut a JSON token or the policy.
    val fallback = encode("[Message and attachments truncated]", storedTurnIntent?.toPartJson().orEmpty())
    require(fallback.length <= maxLength) { "Message budget smaller than local intent metadata" }
    return fallback
}

/**
 * Parses the LLM title-generation response into a `(title, category)` pair.
 *
 * Tries JSON first (a `{"title": "...", "category": "..."}` object), then a
 * regex fallback over the raw text, then a plain first-line fallback truncated
 * to 50 chars. Returns `null` category when none is present.
 *
 * [fix/session-title-garbled] The result is run through
 * [com.openminis.app.data.SessionTitleSanitizer] so a model that double-escaped
 * its JSON (`\u4e2d\u6587`), wrapped the title in code fences/quotes, emitted a
 * reasoning tag, or got cut mid-surrogate never lands as a garbled title. When
 * the response is JSON-shaped but no title could be extracted (e.g. a truncated
 * `{"title": "…`), the title is returned EMPTY so the caller's retry/fallback
 * path runs instead of persisting the raw JSON blob as the session name.
 */
fun parseTitleResponse(text: String): Pair<String, String?> {
    val cleaned = stripCodeFences(text)
    if (cleaned.isEmpty()) return "" to null

    // Try JSON parse
    try {
        val json = JSONObject(cleaned)
        val rawTitle = json.opt("title")?.takeIf { it != JSONObject.NULL }?.toString().orEmpty()
        val rawCategory = json.opt("category")?.takeIf { it != JSONObject.NULL }?.toString().orEmpty()
        val title = SessionTitleSanitizer.sanitize(rawTitle, maxLength = 80) ?: ""
        val category = SessionTitleSanitizer.sanitizeCategory(rawCategory)
        if (title.isNotEmpty()) return title to category
    } catch (_: Exception) {}

    // Regex fallback: extract "title" value, tolerating escaped quotes and
    // \uXXXX escapes the old `[^"]+` capture copied verbatim.
    val titleMatch = Regex("\"title\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)+)\"").find(cleaned)
    val catMatch = Regex("\"category\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)+)\"").find(cleaned)
    if (titleMatch != null) {
        val title = SessionTitleSanitizer.sanitize(
            unescapeJsonStringValue(titleMatch.groupValues[1]),
            maxLength = 80,
        ) ?: ""
        val category = SessionTitleSanitizer.sanitizeCategory(
            catMatch?.groupValues?.getOrNull(1)?.let(::unescapeJsonStringValue),
        )
        if (title.isNotEmpty()) return title to category
    }

    // JSON-shaped output that yielded no usable title — a truncated or
    // malformed object. Never echo it back as the title.
    if (cleaned.startsWith("{") || cleaned.startsWith("[")) return "" to null

    // Plain text fallback: use first line, codepoint-safe truncation.
    val firstLine = cleaned.lineSequence().firstOrNull()?.trim() ?: ""
    val title = SessionTitleSanitizer.sanitize(firstLine, maxLength = 50, ellipsis = false) ?: ""
    return title to null
}

/** Strip ``` / ```json fences even when prose or a label precedes the fence. */
private fun stripCodeFences(text: String): String {
    var s = text.trim()
    val fenceStart = s.indexOf("```")
    if (fenceStart >= 0) {
        val afterFence = s.substring(fenceStart + 3)
        val newline = afterFence.indexOf('\n')
        val body = if (newline >= 0) {
            afterFence.substring(newline + 1)
        } else {
            // Single-line fence: ```json {...}``` or ```{...}```
            afterFence.removePrefix("json").removePrefix("JSON").trimStart()
        }
        val end = body.indexOf("```")
        s = if (end >= 0) body.substring(0, end) else body
    }
    return s.trim()
}

/** Decode a captured JSON string body (handles `\"`, `\\`, `\n`, `\uXXXX`). */
private fun unescapeJsonStringValue(raw: String): String {
    if (!raw.contains('\\')) return raw
    return try {
        JSONObject("{\"v\":\"$raw\"}").optString("v", raw)
    } catch (_: Exception) {
        raw
    }
}

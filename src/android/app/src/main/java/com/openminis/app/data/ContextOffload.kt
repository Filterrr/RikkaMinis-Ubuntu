package com.openminis.app.data

import android.content.Context
import com.openminis.app.logging.AppLogger
import org.json.JSONObject
import java.io.File

/**
 * Per-session offload storage helpers — write large tool outputs to disk so
 * the model can `file_read` them later while we replace the in-history copy
 * with a tiny `[CONTEXT OFFLOADED] ... <linux-path>` stub.
 *
 * Mirrors iOS `AIChatViewModel.minisOffloadsPersistentDir(for:)`,
 * `offloadContextContent(_:toolId:toolName:ext:)`, and
 * `offloadContextImage(_:toolId:mimeType:)` (AIChatViewModel.swift:6964 +
 * 7170 + 7188). Same path layout — `.../offloads/tools/<name>_<id>.<ext>` —
 * so file_read paths round-trip across platforms when an Android-offloaded
 * session is opened on iOS (or vice versa) via cloud sync.
 *
 * Linux-visible mount: `/var/minis/offloads/tools/<file>`. The host base
 * `filesDir/minis-sessions/<sid>/offloads` is bind-mounted into the
 * sandbox by [com.openminis.app.sandbox.PRootKernel.perSessionSubdirs]
 * (which already includes the "offloads" subdir — no kernel changes
 * required for this feature).
 */
object ContextOffload {
    /** Linux-side mount point — keep in lock-step with iOS `minisOffloadsLinuxDir`. */
    const val LINUX_OFFLOADS_DIR = "/var/minis/offloads"

    /** Sentinel prefix on stub strings — the agent loop checks this to skip
     *  re-offloading parts that have already been processed. Mirrors iOS. */
    const val OFFLOADED_PREFIX = "[CONTEXT OFFLOADED]"

    /**
     * [T-offload-stub-system-reminder] (GH#374) Tag carried by the current
     * stub format. The pruned-argument notice is wrapped in a
     * `＜system-reminder＞` envelope so the model reads it as a meta-instruction
     * about a REMOVED argument instead of as content it may copy into its next
     * call. The legacy plain-text form read like content ("Content (~N
     * tokens…) saved to: …"), which is exactly why a model re-issuing its own
     * earlier `file_write` pasted the placeholder back in. Mirrors iOS
     * `offloadedStubNoticeTag`.
     */
    const val SYSTEM_NOTICE_TAG = "[Minis System Notice]"

    /**
     * Envelope opener for the current stub format. Kept separate from
     * [SYSTEM_NOTICE_TAG] so detection can require BOTH — a bare
     * `＜system-reminder＞` is legitimately emitted by other subsystems (the
     * bashism reminder, the privacy-mode redaction note), and must not be
     * mistaken for an offload stub. Mirrors iOS `offloadedStubEnvelope`.
     */
    const val SYSTEM_REMINDER_OPEN = "＜system-reminder＞"

    /**
     * [FIX-261125-37 step A] (iOS `trimmedArgumentValue`) What a trimmed or
     * offloaded ARGUMENT's value becomes in the history the model sees: a
     * short neutral token, the key kept. Rikka has no trim ladder of its own
     * yet, but sessions synced from iOS / a peer build carry it, and a call
     * that re-uses it writes "[omitted]" over a real file. Refused by
     * [placeholderArgumentKey] on the whole-value match only.
     */
    const val TRIMMED_ARGUMENT_VALUE = "[omitted]"

    /**
     * Host-side persistent dir for [sessionId]'s tool offloads. Lazily
     * created on first write — callers should call [ensureToolsDir] before
     * writing.
     */
    fun toolsDir(context: Context, sessionId: String): File =
        File(context.filesDir, "minis-sessions/$sessionId/offloads/tools")

    private fun ensureToolsDir(context: Context, sessionId: String): File {
        val dir = toolsDir(context, sessionId)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * Take the last 12 chars of [toolId] as a short, locally-unique suffix
     * for the on-disk filename. Anthropic IDs are `toolu_01…` (constant
     * 8-char prefix), so the trailing 12 chars are still distinguishing.
     * Mirrors iOS `shortToolId(_:)`.
     */
    private fun shortToolId(toolId: String): String =
        if (toolId.length <= 12) toolId else toolId.takeLast(12)

    private fun sanitize(name: String): String =
        name.ifEmpty { "tool" }.replace('/', '_')

    /**
     * Write tool text content to disk and return the Linux-visible path
     * the model can later pass to `file_read`. Returns the empty string
     * on any I/O failure — caller should still update the in-history part
     * with a stub so the model isn't left holding the original bytes.
     */
    fun offloadContent(
        context: Context,
        sessionId: String,
        content: String,
        toolId: String,
        toolName: String,
        ext: String = "txt",
    ): String {
        val dir = ensureToolsDir(context, sessionId)
        val fileName = "${sanitize(toolName)}_${shortToolId(toolId)}.$ext"
        val file = File(dir, fileName)
        return try {
            file.writeText(content)
            "$LINUX_OFFLOADS_DIR/tools/$fileName"
        } catch (e: Exception) {
            AppLogger.warning(TAG, "offloadContent failed: ${e.message}")
            ""
        }
    }

    /**
     * Write tool image bytes to disk and return the Linux-visible path.
     * Extension derived from MIME type — falls through to `.bin` for
     * unrecognised types so the file_read path still resolves something
     * the model can preview.
     */
    fun offloadImage(
        context: Context,
        sessionId: String,
        bytes: ByteArray,
        toolId: String,
        mimeType: String,
    ): String {
        val ext = when (mimeType) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            else -> "bin"
        }
        val dir = ensureToolsDir(context, sessionId)
        val fileName = "image_${shortToolId(toolId)}.$ext"
        val file = File(dir, fileName)
        return try {
            file.writeBytes(bytes)
            "$LINUX_OFFLOADS_DIR/tools/$fileName"
        } catch (e: Exception) {
            AppLogger.warning(TAG, "offloadImage failed: ${e.message}")
            ""
        }
    }

    /**
     * Build the in-history stub that replaces an offloaded part. Format
     * is identical to iOS so a session opened on either platform shows
     * the same `[CONTEXT OFFLOADED] …` text where the real bytes used
     * to be.
     *
     * When [preview] is provided (e.g. head + tail lines of a large tool
     * output), it is appended as a compact structural preview so the model
     * can often judge the outcome without spending an extra `file_read`
     * round-trip.
     */
    fun stub(
        approxTokens: Int,
        byteCount: Int,
        linuxPath: String,
        preview: String? = null,
    ): String = buildString {
        append("$OFFLOADED_PREFIX Content (~$approxTokens tokens, $byteCount bytes) saved to: $linuxPath\n")
        append("Use file_read tool to retrieve if needed.")
        if (!preview.isNullOrBlank()) {
            append("\n\nPreview:\n")
            append(preview)
        }
    }

    /**
     * Extract a compact head+tail preview from large text content so an
     * offloaded stub still conveys structure, line count, and exit/tail
     * status without blowing up context.
     */
    fun buildPreview(        content: String,
        headLines: Int = 8,
        tailLines: Int = 8,
        maxChars: Int = 800,
    ): String {
        if (content.isBlank()) return ""
        val lines = content.lines()
        val totalLines = lines.size
        val raw = if (totalLines <= headLines + tailLines) {
            content
        } else {
            val head = lines.take(headLines).joinToString("\n")
            val tail = lines.takeLast(tailLines).joinToString("\n")
            val omitted = totalLines - headLines - tailLines
            "$head\n... ($omitted lines omitted, total $totalLines lines) ...\n$tail"
        }
        return if (raw.length <= maxChars) raw else raw.take(maxChars) + "\n... (preview truncated)"
    }

    /**
     * [T-offload-placeholder-write-guard] (GH#374) True when [value] is an
     * offload placeholder rather than real content.
     *
     * The offload pass rewrites a historical `file_write`'s `content` argument
     * to [stub] to reclaim its tokens, and that rewritten call is what the
     * model sees from then on. A call re-issued from it — a retry, a resumed
     * pending call, the model copying its own earlier call — therefore carries
     * this ~130-character reference where the file body used to be, and the
     * write tools cannot tell the difference: the arguments are complete and
     * well-formed, so the placeholder lands on disk over the user's real file
     * and is reported as a success whose byte count matches the placeholder.
     *
     * Leading whitespace is trimmed so a payload a provider prefixed with a
     * newline is still caught, and the test is a PREFIX so genuine content that
     * merely mentions the marker mid-body still writes.
     */
    fun isOffloadPlaceholder(value: String): Boolean {
        val trimmed = value.trimStart()
        // Current format: the ＜system-reminder＞ envelope AND the notice tag.
        if (trimmed.startsWith(SYSTEM_REMINDER_OPEN) && trimmed.contains(SYSTEM_NOTICE_TAG)) {
            return true
        }
        // Legacy format. NOT transitional: it is still present in every session
        // persisted before this change, and in history synced from a peer on an
        // older build, so these keep arriving for as long as such histories do.
        return trimmed.startsWith(OFFLOADED_PREFIX)
    }

    /**
     * [FIX-261125-37] (iOS `offloadPlaceholderArgumentKey`) The top-level
     * string argument of a tool call that is an offload / trim placeholder,
     * or null. Any tool, any key.
     *
     * The model writes these placeholders itself. Unguarded, shell_execute
     * ran the notice, memory_write saved it into the daily memory, and
     * subagent_task / user_ask passed it on.
     *
     * file_edit `old_string` stays allowed: as a search string a placeholder
     * just does not match, and the edit tool already says so. Keys are visited
     * sorted, so the reported key is stable.
     */
    fun placeholderArgumentKey(toolName: String, args: JSONObject): String? {
        for (key in args.keys().asSequence().sorted()) {
            if (toolName == "file_edit" && key == "old_string") continue
            val value = args.opt(key) as? String ?: continue
            // [FIX-261125-37 step A] A copy of the neutral value that now stands
            // in for trimmed arguments is not real content either (whole value only).
            if (isOffloadPlaceholder(value) || value.trim() == TRIMMED_ARGUMENT_VALUE) return key
        }
        return null
    }

    /**
     * [FIX-261125-37] The dispatch gate in front of every tool: the model-facing
     * error when [argsJson] carries a placeholder argument (logged as
     * `[ToolRepair] REFUSED offload-placeholder ...`), else null. Arguments
     * that do not parse are left to the tool's own validation.
     */
    fun placeholderGate(toolName: String, toolId: String, argsJson: String): String? {
        val args = runCatching { JSONObject(argsJson) }.getOrNull() ?: return null
        val key = placeholderArgumentKey(toolName, args) ?: return null
        val path = args.optString("path").ifEmpty { args.optString("file_path") }
        AppLogger.warning(
            "ToolPreflight",
            "[ToolRepair] REFUSED offload-placeholder tool=$toolName id=$toolId field=$key path=$path",
        )
        return placeholderArgumentError(toolName, key, if (path.isEmpty()) "" else "the file at $path")
    }

    /**
     * [FIX-261125-37] What the model is told when a call is refused for a
     * placeholder argument; same wording as iOS `offloadPlaceholderArgumentError`.
     * It names the cause (a copy of the notice the model itself wrote), never
     * quotes the notice, and asks for the full argument — no pointer to a file
     * to read: a shortened-argument notice names none, and the sizes and paths
     * in a copied notice are invented.
     */
    fun placeholderArgumentError(toolName: String, key: String, target: String): String =
        "Error: This $toolName call was NOT executed. Its `$key` argument is not real content: " +
            "it is a copy of the context-trim notice that stands in for long arguments of earlier " +
            "calls in this conversation. You wrote it in this call yourself; it holds none of the text " +
            "it describes, and its sizes and paths are not real. Nothing was run, written or " +
            "sent${if (target.isEmpty()) "" else "; $target is unchanged"}.\n\n" +
            "Issue the call again with the complete `$key` written out in full."

    /**
     * [FIX-261125-37] A handler's own check behind the dispatch gate (file_write,
     * file_edit, memory_write, shell_execute), so no other caller can route
     * around it: the error for [value] when it is a placeholder, else null.
     */
    fun placeholderRefusal(tool: String, field: String, value: String, target: String): String? {
        if (!isOffloadPlaceholder(value)) return null
        AppLogger.warning(
            "ToolRepair",
            "[ToolRepair] REFUSED offload-placeholder tool=$tool field=$field site=handler target=$target",
        )
        return placeholderArgumentError(tool, field, target)
    }

    private const val TAG = "ContextOffload"
}

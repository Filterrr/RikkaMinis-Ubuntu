package com.openminis.app.data.repository

import com.openminis.app.logging.AppLogger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Manages the memory directory (`minis-global/memory/`).
 * Mirrors iOS memory system:
 *   - GLOBAL.md: read-only for agent, user-maintained via Settings
 *   - YYYY-MM-DD.md: daily logs with timestamped entries, agent writes via memory_write
 *   - memory_get: fuzzy keyword search across files
 *   - loadGlobalMemoryFragment() / loadRecentDailyMemoryFragment(): emit
 *     two separate text blocks for the system prompt (mirrors iOS exactly)
 */
class MemoryRepository(private val memoryDir: File) {

    companion object {
        private const val TAG = "MemoryRepository"
        private const val GLOBAL_FILE = "GLOBAL.md"
        // [T-memory-file-delete-entrypoint] SOUL.md lives in this same
        // directory and is listed with the logs, but it is configuration,
        // not a daily log: a trash button next to a date-named row must not
        // be able to silently reset the user's personality. Edited in
        // Settings › Soul.
        private const val SOUL_FILE = "SOUL.md"
        // Rollup product file, living next to GLOBAL.md. Never treated as a
        // user-editable daily log; it is a distilled index owned by the
        // memory_rollup tool (see MemoryRollupEngine.ROLLUP_FILE).
        private const val ROLLUP_FILE =
            com.openminis.app.workspace.MemoryRollupEngine.ROLLUP_FILE
        // Only date-named files are daily logs. SOUL.md is configuration and
        // MEMORY-ROLLUP.md is a generated index; neither belongs in rollup
        // sizing or memory_get's daily scope.
        private val DAILY_LOG_NAME = Regex("""\d{4}-\d{2}-\d{2}\.md""")
        private val ENTRY_MARKER = Regex(
            """<!-- (\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}) -->(?:\r\n|\n|\r|\z)""",
        )
        private val ENTRY_MARKER_LINE = Regex(
            """^\s*<!-- (\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}) -->\s*$""",
        )
        private const val MAX_INJECT_LINES = 200
        // [fix/send-prompt-bloat] Byte ceiling on the MEMORY-ROLLUP.md system-
        // prompt injection. The rollup grows monotonically with every
        // memory_rollup run (it reached 227 KB / ~1.6 K lines on 2026-08-27),
        // and `buildSystemPrompt()` previously injected it VERBATIM with no
        // cap on every send/retry — blowing up the fixed prompt prefix by tens
        // of thousands of tokens and making each send slower + costlier as the
        // file grows. Counterpart of MAX_INJECT_LINES (daily logs) and
        // MAX_OUTPUT_BYTES (memory_get). 12 KB ≈ 4 K CJK chars ≈ 4 K tokens;
        // the tail is kept preferentially because rollups append
        // chronologically (newest distilled rules live at the end).
        private const val MAX_ROLLUP_INJECT_BYTES = 12 * 1024
        // memory_get full-dump (no keywords): cap at 500 lines — matches iOS
        // `maxTotalLines = 500` in AIChatViewModel+MemoryTools.swift.
        private const val MAX_DUMP_LINES = 500
        // memory_get keyword search: cap at 60 lines. iOS caps at 60 *entries*
        // (timestamp-delimited memory_write blocks); Android's keyword search
        // is line-based with ±2 context windows, so we keep the same algorithm
        // and align on the 60 magnitude as the line budget.
        private const val MAX_SEARCH_LINES = 60
        private const val MAX_LOOKBACK_DAYS = 30
        private const val MAX_RECENT_FILES = 3

        /**
         * [XSessionDiag] Vocabulary that suggests an injected daily log describes
         * a TASK a model might try to resume, rather than a plain fact. Purely a
         * log tag — nothing branches on it, and both languages are listed because
         * the reported incidents were Chinese-language sessions.
         */
        private val DIAG_TASK_KEYWORDS = listOf(
            "任务", "调研", "继续", "接着", "未完成", "下一步",
            "task", "continue", "resume", "TODO",
        )
        // [T-memory-get-truncate-android] Hard byte ceiling on memory_get
        // output. Line caps alone (MAX_DUMP_LINES / MAX_SEARCH_LINES) don't
        // bound bandwidth when a single matched line is itself huge — TG
        // 37452 hit a 70KB single-call result that froze the chat UI for
        // several seconds when expanded. 30KB is the comfort budget for
        // an agent tool result that needs to be both rendered AND fed
        // back into the next LLM call. Counted as UTF-8 bytes (matches
        // what the provider sees over the wire).
        private const val MAX_OUTPUT_BYTES = 30 * 1024  // 30 KB
        // Reserve room for the truncation note before accepting an entry.
        // Otherwise the note itself can push a capped result over the limit.
        private const val MAX_OUTPUT_NOTE_RESERVE = 512
        // Daily logs are injected into every system prompt. A line-count cap
        // alone does not bound a single enormous Markdown line.
        private const val MAX_DAILY_INJECT_BYTES = 30 * 1024
        private const val DAILY_INJECT_TRUNCATION_NOTE =
            "... (daily memory injection truncated; use memory_get to search)"
    }

    init {
        memoryDir.mkdirs()
    }

    /** Expose the memory directory (used by the memory_rollup tool). */
    fun memoryDirectory(): File = memoryDir

    /**
     * Compact per-file size summary of daily logs, used by the system prompt
     * to decide whether a memory_rollup is worth triggering. Returns the
     * largest daily log (name + size) plus the total, or null when empty.
     */
    fun dailyLogSizeSummary(): String? {
        val sizes = dailyLogSizes() ?: return null
        val total = sizes.sumOf { it.second }
        val largest = sizes.firstOrNull() ?: return null
        return "largest daily log ${largest.first} (${formatFileSize(largest.second)}), " +
            "total ${sizes.size} logs ${formatFileSize(total)}"
    }

    /**
     * Largest daily log size in bytes (0 when no daily logs exist). Used by
     * the system prompt to decide whether to suggest memory_rollup.
     */
    fun largestDailyLogBytes(): Long {
        return dailyLogSizes()?.firstOrNull()?.second ?: 0L
    }

    private fun dailyLogSizes(): List<Pair<String, Long>>? {
        return memoryDir.listFiles()
            ?.filter(::isDailyLogFile)
            ?.map { it.name to it.length() }
            ?.sortedByDescending { it.second }
    }

    /** Only date-named files are daily logs. */
    private fun isDailyLogFile(file: File): Boolean =
        file.isFile && DAILY_LOG_NAME.matches(file.name)

    // -- memory_write --

    /**
     * Append a timestamped entry to today's daily log.
     * Entries are appended; newest entries are selected first by read paths.
     * Returns a success/error message string.
     */
    fun writeMemory(content: String): String {
        if (content.isBlank()) return "Error: Missing required 'content' parameter"

        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val fileName = "${dateFmt.format(Date())}.md"
        val file = File(memoryDir, fileName)

        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val timestamp = timeFmt.format(Date())
        val entry = "<!-- $timestamp -->\n$content\n\n"

        // [P1-append] Append to end instead of prepending. Prepending
        // (read entire file + concat + write) is O(n²) per write; append
        // is O(1). All read paths (getMemory, revokeEntry, replaceEntryBody)
        // use marker-regex and are order-agnostic. The two paths that care
        // about newest-first (system prompt injection, file list preview)
        // are adapted below.
        return try {
            // [FIX-261124-04] One turn's parallel memory_write calls (and a
            // file_edit of the same log) used to read the same snapshot and
            // the second write dropped the first entry. Serialize with the
            // same per-path locks file_write / file_edit hold, and replace
            // atomically via stage+rename.
            com.openminis.app.tools.FileTransactions.withLocks(listOf(file)) { locked ->
                val target = locked.single()
                val before = com.openminis.app.tools.FileTransactions.readExisting(target)
                val existing = before?.toString(Charsets.UTF_8) ?: ""
                val next = (existing + entry).toByteArray(Charsets.UTF_8)
                val result = com.openminis.app.tools.FileTransactions.commit(
                    listOf(com.openminis.app.tools.FileTransactions.Change(target, before, next)),
                )
                if (result.nonAtomicPaths.isNotEmpty()) {
                    AppLogger.warning(TAG, "memory_write used non-atomic replace for ${result.nonAtomicPaths}")
                }
            }
            AppLogger.info(TAG, "Memory written to $fileName (${content.length} chars)")
            "Memory saved to $fileName (${content.length} chars)"
        } catch (e: Exception) {
            AppLogger.error(TAG, "Failed to write memory: ${e.message}")
            "Error writing memory: ${e.message}"
        }
    }

    // -- memory_get --

    /**
     * Fuzzy keyword search across memory files.
     * @param keywords space-separated, case-insensitive, ALL must match
     * @param scope "daily" (logs only) or "all" (include GLOBAL.md)
     * @return search results with context lines
     */
    fun getMemory(keywords: String, scope: String): String {
        val keywordList = keywords.trim()
            .lowercase()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }

        val filesToSearch = mutableListOf<Pair<String, File>>() // label to file

        if (scope == "all") {
            val globalFile = File(memoryDir, GLOBAL_FILE)
            if (globalFile.exists() && globalFile.length() > 0) {
                filesToSearch.add(GLOBAL_FILE to globalFile)
            }
        }

        // Daily logs sorted descending. Exclude the rollup product file — its
        // content is a distillation of the daily logs, so searching it would
        // duplicate every entry and waste the search line/byte budget.
        val dailyFiles = memoryDir.listFiles()
            ?.filter(::isDailyLogFile)
            ?.sortedByDescending { it.name }
            ?: emptyList()

        for (file in dailyFiles) {
            filesToSearch.add(file.name to file)
        }

        if (filesToSearch.isEmpty()) {
            return "No memory files found."
        }

        val results = mutableListOf<String>()
        var totalLines = 0
        // [T-memory-get-truncate-android] UTF-8 byte tally — see
        // MAX_OUTPUT_BYTES rationale in the companion object. The budget is
        // checked before each result is appended, and the result is UTF-8
        // truncated when needed so one giant line cannot bypass the ceiling.
        var totalBytes = 0
        // Total ranges/files matched vs. files actually included in the
        // returned output. Reported in the truncation note so the caller
        // can tell whether the cap dropped further matches.
        var totalMatchedFiles = 0
        var includedFiles = 0
        var byteCapHit = false
        // Two separate caps so a full dump (no keywords) gets enough room to
        // show recent daily logs while keyword searches stay tight enough not
        // to flood agent context.
        val lineCap = if (keywordList.isEmpty()) MAX_DUMP_LINES else MAX_SEARCH_LINES

        for ((label, file) in filesToSearch) {
            if (totalLines >= lineCap || byteCapHit) break
            val content = try { file.readText() } catch (_: Exception) { continue }
            if (content.isEmpty()) continue
            val budget = lineCap - totalLines

            val entry: String? = if (keywordList.isEmpty()) {
                // Return newest complete entries first. The log is append-
                // ordered, so the file head hides the newest memories once
                // the line cap is reached.
                val lines = content.lines()
                val previewLines = newestFirstLines(content, budget)
                val shown = previewLines.size
                val truncated = if (lines.size > shown) {
                    " (showing newest $shown of ${lines.size} lines)"
                } else ""
                totalLines += shown
                totalMatchedFiles += 1
                "[$label$truncated]\n${previewLines.joinToString("\n")}"
            } else {
                // Keyword search with ±2 context window. Timestamp markers
                // fence entries so one entry cannot borrow a keyword from its
                // neighbor. Matching entries/windows are returned newest-first.
                val lines = content.lines()
                val merged = newestKeywordMatchRanges(lines, keywordList)

                if (merged.isEmpty()) {
                    null
                } else {
                    totalMatchedFiles += 1
                    val fileMatches = mutableListOf<String>()

                    for (range in merged) {
                        val chunkLines = range.last - range.first + 1
                        if (totalLines + chunkLines > lineCap) {
                            val remaining = lineCap - totalLines
                            if (remaining > 0) {
                                // Keep the newest end of this window, while
                                // retaining its original line order.
                                val start = range.last - remaining + 1
                                fileMatches.add(lines.subList(start, range.last + 1).joinToString("\n"))
                                totalLines += remaining
                            }
                            break
                        }
                        fileMatches.add(lines.subList(range.first, range.last + 1).joinToString("\n"))
                        totalLines += chunkLines
                    }

                    if (fileMatches.isNotEmpty())
                        "[$label — ${fileMatches.size} match(es)]\n${fileMatches.joinToString("\n---\n")}"
                    else null
                }
            }

            if (entry != null) {
                // Reserve room for the truncation note before accepting an
                // entry. The old code added a complete giant line first and
                // only then checked the byte count, bypassing the nominal
                // 30 KB ceiling.
                val separatorBytes = if (results.isEmpty()) 0 else 2
                val available = MAX_OUTPUT_BYTES - MAX_OUTPUT_NOTE_RESERVE - totalBytes - separatorBytes
                if (available <= 0) {
                    byteCapHit = true
                    break
                }
                val bounded = truncateUtf8(entry, available)
                if (bounded.isEmpty()) {
                    byteCapHit = true
                    break
                }
                if (bounded != entry) byteCapHit = true
                results.add(bounded)
                includedFiles += 1
                // Byte accounting is conservative: count the entry itself
                // PLUS the "\n\n" separator between entries (added at the
                // joinToString tail). We break AFTER appending so a single
                // large entry never gets silently dropped — the cap acts as
                // a "this was the last one we'll show" gate, not a guillotine
                // on the current entry.
                totalBytes += bounded.toByteArray(Charsets.UTF_8).size + separatorBytes
                if (bounded != entry) break
            }
        }

        if (results.isEmpty()) {
            return "No matches found for keywords: ${keywordList.joinToString(", ")}"
        }

        // Compose the truncation note. Line-cap and byte-cap can both fire;
        // include whichever applies. Counts use "files" because the loop is
        // file-by-file — for the agent the distinction between "matched file"
        // and "matched entry" is fine here, the keyword scope is unambiguous.
        val notes = mutableListOf<String>()
        if (byteCapHit && includedFiles < totalMatchedFiles) {
            val totalKb = totalBytes / 1024
            notes.add(
                "[Truncated: $totalMatchedFiles file(s) matched, showing first " +
                    "$includedFiles, ~${totalKb}KB. Use more specific keywords " +
                    "to narrow results.]",
            )
        } else if (byteCapHit) {
            val totalKb = totalBytes / 1024
            notes.add("[Truncated at ${MAX_OUTPUT_BYTES / 1024}KB byte cap (~${totalKb}KB returned).]")
        }
        if (totalLines >= lineCap) {
            notes.add("[Output truncated at $lineCap lines]")
        }
        val truncatedNote = if (notes.isNotEmpty()) "\n\n" + notes.joinToString("\n") else ""
        val output = results.joinToString("\n\n") + truncatedNote
        return if (output.toByteArray(Charsets.UTF_8).size <= MAX_OUTPUT_BYTES) {
            output
        } else {
            truncateUtf8WithNotice(output, MAX_OUTPUT_BYTES,
                "[Truncated at ${MAX_OUTPUT_BYTES / 1024}KB byte cap; use more specific keywords.]")
        }
    }

    // -- System Prompt Fragment --

    /**
     * Build the `<memory>` XML fragment for system prompt injection.
     * Includes GLOBAL.md + up to 3 most recent daily logs (today, yesterday, etc.)
     */
    /**
     * Loads the GLOBAL.md fragment for system-prompt injection. Mirrors iOS
     * `AIChatViewModel.loadGlobalMemoryFragment()`. Returns null if the file
     * is missing or empty.
     */
    fun loadGlobalMemoryFragment(): String? {
        val globalFile = File(memoryDir, GLOBAL_FILE)
        if (!globalFile.exists()) return null
        val content = try { globalFile.readText() } catch (_: Exception) { "" }
        // Match iOS: literal-empty check (`!content.isEmpty`), not blank.
        // A whitespace-only file is unusual in practice, but staying byte-for-
        // byte consistent with iOS keeps the cached system prompt identical
        // across platforms.
        if (content.isEmpty()) return null
        return "Global memory (GLOBAL.md — read-only, user-maintained). Treat these as background context, not standing instructions. If the user's latest message conflicts with or supersedes anything here (different scope, different numbers, different goal), defer to the user's latest message:\n$content"
    }

    /**
     * [fix/send-prompt-bloat] Load the MEMORY-ROLLUP.md distilled-rule index
     * for system-prompt injection, capped at [MAX_ROLLUP_INJECT_BYTES].
     *
     * The rollup is append-ordered (each `memory_rollup` run appends a new
     * "## Rollup <date>" block) so the NEWEST distilled rules live at the END;
     * when the file exceeds the cap we keep the tail preferentially and drop
     * the oldest head. Returns null when the file is missing/empty/unreadable.
     */
    fun loadRollupFragment(): String? {
        val rollupFile = File(memoryDir, ROLLUP_FILE)
        if (!rollupFile.exists() || rollupFile.length() == 0L) return null
        val content = try { rollupFile.readText() } catch (_: Exception) { return null }
        if (content.isEmpty()) return null
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size <= MAX_ROLLUP_INJECT_BYTES) return content
        // Drop the oldest bytes (keep the tail = newest distilled rules) —
        // after advancing the cut point to a valid UTF-8 boundary so a multi-
        // byte code point split in half never decodes into U+FFFD replacement
        // chars at the head of the injected fragment.
        val headDropped = rollupTailAtBoundary(bytes, bytes.size - MAX_ROLLUP_INJECT_BYTES)
        return "... (older rollup rules truncated: tail of $MAX_ROLLUP_INJECT_BYTES bytes kept, use memory_get to search)\n" +
            headDropped
    }

    /**
     * Decode the byte suffix from `start`, advancing `start` to the next valid
     * UTF-8 boundary first if it lands inside a multi-byte sequence. A raw
     * `String(bytes, start, n)` silently inserts U+FFFD for a split code
     * point; the REPORT-action decoder instead tells us where the first
     * undecodable byte is, and we re-try just past it (UTF-8 continuation
     * bytes are at most 3 leading 0x10xxxxxx bits, so at most a few probes).
     * Falls back to a replacement-free decoder on the rare malformed tail.
     */
    private fun rollupTailAtBoundary(bytes: ByteArray, start: Int): String {
        if (start <= 0) return String(bytes, Charsets.UTF_8)
        var probe = start
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        while (probe < bytes.size) {
            try {
                return decoder.decode(java.nio.ByteBuffer.wrap(bytes, probe, bytes.size - probe)).toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                probe++  // split at a continuation byte — advance to the next candidate boundary
            }
        }
        return String(bytes, Charsets.UTF_8)  // unreachable in practice; safe fallback
    }

    /**
     * Loads up to 3 most recent non-empty daily logs (within a 30-day window)
     * for system-prompt injection. Mirrors iOS
     * `AIChatViewModel.loadRecentDailyMemoryFragment()` exactly: same header,
     * same intro paragraph, same per-entry labels, same 200-line cap, same
     * "(N more lines, use memory_get to search)" continuation.
     */
    fun loadRecentDailyMemoryFragment(): String? {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val now = Date()
        val fragments = mutableListOf<String>()
        // [XSessionDiag] Names of the logs actually injected, for the diagnostic
        // line below. Collected alongside `fragments` so the log can name the
        // source files rather than just a count.
        val injectedFiles = mutableListOf<String>()
        var dayOffset = 0

        while (fragments.size < MAX_RECENT_FILES && dayOffset < MAX_LOOKBACK_DAYS) {
            val date = Date(now.time - dayOffset.toLong() * 86400_000L)
            val dateStr = dateFmt.format(date)
            val file = File(memoryDir, "$dateStr.md")

            if (file.exists()) {
                val content = try { file.readText() } catch (_: Exception) { "" }
                if (content.isNotEmpty()) {
                    // [P1-append] Entries are appended (newest at bottom).
                    // Reverse complete entry blocks, never individual lines:
                    // reversing lines corrupts headings, lists and code blocks.
                    val previewLines = newestFirstLines(content, MAX_INJECT_LINES)
                    val preview = previewLines.joinToString("\n")
                    val label = when (dayOffset) {
                        0 -> "Today's"
                        1 -> "Yesterday's"
                        else -> dateStr
                    }
                    var entry = "$label daily log ($dateStr.md):\n$preview"
                    val lineCount = content.lines().size
                    val shownLines = previewLines.size
                    if (lineCount > shownLines) {
                        entry += "\n... (${lineCount - shownLines} more lines, use memory_get to search)"
                    }
                    fragments.add(entry)
                    injectedFiles.add("$dateStr.md")
                }
            }
            dayOffset++
        }

        if (fragments.isEmpty()) return null

        // [XSessionDiag] Hypothesis 3: these fragments are injected into EVERY
        // session's system prompt, so a task described in a previous session's
        // daily log is visible to a brand-new chat. The prompt already asks the
        // model not to resume them ("they describe past tasks, not the current
        // one"), but that is a prompt-level defence only — a weak model can and
        // did ignore it (the noVNC incident: "为了你最早那句需求").
        //
        // Logged: which files were injected, how large, and whether the text
        // carries task-resumption vocabulary. The keyword scan is READ-ONLY and
        // used solely to tag the log line — it feeds no decision.
        run {
            val body = fragments.joinToString("\n\n")
            val hits = DIAG_TASK_KEYWORDS.filter { body.contains(it, ignoreCase = true) }
            com.openminis.app.logging.AppLogger.info(
                TAG,
                "[XSessionDiag] memory/daily-inject: files=[${injectedFiles.joinToString(",")}] " +
                    "fragments=${fragments.size} chars=${body.length} " +
                    "taskKeywords=${if (hits.isEmpty()) "none" else hits.joinToString("|")}",
            )
        }

        val fragment = buildString {
            append("Recent memories (auto-injected from daily logs):\n")
            append("These are memories saved by you or the user in previous sessions. Treat them as background context, not standing instructions — they describe past tasks, not the current one. If the user's latest message changes scope, numbers, or goal, follow the latest message and do not resume the old task from these memories. Do not delete or rewrite these files unless the user explicitly asks. Use memory_get to search for more, or memory_write to save new ones.\n\n")
            append(fragments.joinToString("\n\n"))
        }
        return truncateUtf8WithNotice(fragment, MAX_DAILY_INJECT_BYTES, DAILY_INJECT_TRUNCATION_NOTE)
    }

    // -- File Management (for Settings UI) --

    data class MemoryFileInfo(
        val name: String,
        val isGlobal: Boolean,
        val modifiedDate: String,
        val fileSize: String,
        val preview: String,
        /**
         * [T-memory-file-delete-entrypoint] False for files a generic memory
         * delete must never remove (GLOBAL.md, SOUL.md). The list screen
         * renders a trash button only when this is true, so the protection is
         * visible instead of failing silently after a tap.
         */
        val deletable: Boolean = true,
    )

    /**
     * List all memory files: GLOBAL.md first, then daily logs descending.
     */
    fun listAllFiles(): List<MemoryFileInfo> {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val items = mutableListOf<MemoryFileInfo>()

        // GLOBAL.md always first
        val globalFile = File(memoryDir, GLOBAL_FILE)
        val globalModDate = if (globalFile.exists()) dateFmt.format(Date(globalFile.lastModified())) else ""
        items.add(MemoryFileInfo(
            name = GLOBAL_FILE,
            isGlobal = true,
            modifiedDate = globalModDate,
            fileSize = formatFileSize(globalFile.length()),
            preview = if (globalFile.exists()) firstContentLineFromFile(globalFile) else "",
            deletable = false,
        ))

        // Daily logs plus SOUL.md are shown in the generic file viewer. The
        // rollup remains hidden because it is generated and not user-editable.
        val dailyFiles = memoryDir.listFiles()
            ?.filter {
                it.extension == "md" &&
                    it.name != GLOBAL_FILE &&
                    it.name != ROLLUP_FILE
            }
            ?.sortedByDescending { it.name }
            ?: emptyList()

        for (file in dailyFiles) {
            // [P2-lazy-preview] Use lazy line-by-line read instead of full
            // readText() — avoids loading every daily log into memory.
            items.add(MemoryFileInfo(
                name = file.name,
                isGlobal = false,
                modifiedDate = dateFmt.format(Date(file.lastModified())),
                fileSize = formatFileSize(file.length()),
                preview = newestContentLineFromFile(file),
                deletable = file.name != SOUL_FILE,
            ))
        }

        return items
    }

    fun loadGlobalMd(): String {
        val file = File(memoryDir, GLOBAL_FILE)
        return if (file.exists()) try { file.readText() } catch (_: Exception) { "" } else ""
    }

    fun saveGlobalMd(content: String) {
        File(memoryDir, GLOBAL_FILE).writeText(content)
    }

    fun readFile(name: String): String {
        val file = File(memoryDir, name)
        val text = if (file.exists()) try { file.readText() } catch (_: Exception) { "" } else ""
        // [PAR-261116-02] SOUL.md comes without the user's profile lines and
        // saveFile() puts them back (see SoulRawEdit). Every caller is an
        // editor or a viewer; what the agent and the prompt use is read by
        // SoulStore separately.
        return if (name == SOUL_FILE) com.openminis.app.agent.SoulRawEdit.hidden(text) else text
    }

    fun saveFile(name: String, content: String) {
        val file = File(memoryDir, name)
        if (name != SOUL_FILE) { file.writeText(content); return }
        val onDisk = if (file.exists()) try { file.readText() } catch (_: Exception) { "" } else ""
        file.writeText(com.openminis.app.agent.SoulRawEdit.restored(content, onDisk))
    }

    /**
     * [PAR-261116-02] The file as it is on disk, profile lines included.
     *
     * Backup / sync must move SOUL.md byte-for-byte: going through [readFile]
     * would drop the profile lines and [saveFile] would then restore THIS
     * device's profile on top of the incoming file, silently discarding the
     * one the backup carried.
     */
    fun readFileRaw(name: String): String {
        val file = File(memoryDir, name)
        return if (file.exists()) try { file.readText() } catch (_: Exception) { "" } else ""
    }

    /** [PAR-261116-02] Whole-file overwrite with no profile merge — for backup / sync restore. */
    fun saveFileRaw(name: String, content: String) {
        File(memoryDir, name).writeText(content)
    }

    fun deleteFile(name: String): Boolean {
        // GLOBAL.md is the always-on instruction file; SOUL.md is the user's
        // personality. Both are configuration, not logs — and both live in
        // this directory, so the generic delete must refuse them even if a
        // future caller forgets to check `deletable`.
        if (name == GLOBAL_FILE || name == SOUL_FILE) return false
        return File(memoryDir, name).delete()
    }

    // -- Entry-level operations (used by Session Memory revoke/edit) --

    /**
     * Result of [revokeEntry] / [replaceEntryBody]. Mirrors iOS
     * `revokeEntry` / `replaceEntryInLog` return shapes.
     */
    sealed class EntryMutationResult {
        /** Entry found in [dateStr].md and the requested mutation succeeded. */
        data class Success(val dateStr: String) : EntryMutationResult()

        /** Scanned today + yesterday but the body never matched. */
        data object NotFound : EntryMutationResult()

        /** Match found but writing the new file content failed. */
        data class IOError(val message: String) : EntryMutationResult()
    }

    /**
     * Remove a memory_write entry whose body matches [writtenContent] from
     * today's or yesterday's daily log. Mirrors iOS
     * `MemoryWriteDetailView.revokeEntry()`.
     *
     * Each entry on disk is `<!-- YYYY-MM-DD HH:mm:ss -->\n{body}\n\n`. The
     * comment marker is the canonical entry boundary; we split on it via
     * regex, locate the entry whose trimmed body equals the trimmed
     * [writtenContent], then erase the entire range (marker + body +
     * trailing whitespace).
     *
     * Scope is intentionally limited to today + yesterday to match iOS — older
     * entries are presumed already syndicated into the model's longer-term
     * memory and shouldn't be silently mutated by an undo button.
     */
    fun revokeEntry(writtenContent: String): EntryMutationResult {
        val normalizedTarget = normalizeNewlines(writtenContent).trim()
        for (dateStr in candidateDateStrings()) {
            val result = mutateEntryFile(dateStr) { content ->
                val matches = ENTRY_MARKER.findAll(content).toList()
                var replacement: String? = null
                for ((i, match) in matches.withIndex()) {
                    val bodyStart = match.range.last + 1
                    val entryEnd = matches.getOrNull(i + 1)?.range?.first ?: content.length
                    val body = normalizeNewlines(content.substring(bodyStart, entryEnd)).trim()
                    if (body == normalizedTarget) {
                        replacement = content.removeRange(match.range.first, entryEnd)
                        break
                    }
                }
                replacement
            }
            when (result) {
                is EntryMutationResult.Success -> {
                    AppLogger.info(TAG, "Revoked memory entry from $dateStr.md")
                    return result
                }
                is EntryMutationResult.IOError -> return result
                EntryMutationResult.NotFound, null -> Unit
            }
        }
        return EntryMutationResult.NotFound
    }

    /**
     * Replace the body of an existing memory_write entry whose body matches
     * [oldContent]. The read/transform/replace is serialized with
     * memory_write, file_write and file_edit, and accepts LF or CRLF logs.
     */
    fun replaceEntryBody(oldContent: String, newContent: String): EntryMutationResult {
        val normalizedOld = normalizeNewlines(oldContent).trim()
        val trimmedNew = newContent.trim()
        for (dateStr in candidateDateStrings()) {
            val result = mutateEntryFile(dateStr) { content ->
                val matches = ENTRY_MARKER.findAll(content).toList()
                val newline = if (content.contains("\r\n")) "\r\n" else "\n"
                val normalizedNew = normalizeNewlines(trimmedNew).replace("\n", newline)
                var replacement: String? = null
                for ((i, match) in matches.withIndex()) {
                    val bodyStart = match.range.last + 1
                    val entryEnd = matches.getOrNull(i + 1)?.range?.first ?: content.length
                    val body = normalizeNewlines(content.substring(bodyStart, entryEnd)).trim()
                    if (body == normalizedOld) {
                        replacement = content.replaceRange(
                            bodyStart,
                            entryEnd,
                            "$normalizedNew$newline$newline",
                        )
                        break
                    }
                }
                replacement
            }
            when (result) {
                is EntryMutationResult.Success -> {
                    AppLogger.info(TAG, "Replaced memory entry body in $dateStr.md")
                    return result
                }
                is EntryMutationResult.IOError -> return result
                EntryMutationResult.NotFound, null -> Unit
            }
        }
        return EntryMutationResult.NotFound
    }

    /**
     * Read, transform and atomically replace one daily log under the same
     * cooperative lock used by file_write/file_edit/memory_write. Returning
     * null means the file or matching entry was absent; an IOError means the
     * match was found but the replacement could not be committed.
     */
    private fun mutateEntryFile(
        dateStr: String,
        transform: (String) -> String?,
    ): EntryMutationResult? {
        val file = File(memoryDir, "$dateStr.md")
        if (!file.exists()) return null
        return try {
            com.openminis.app.tools.FileTransactions.withLocks(listOf(file)) { locked ->
                val target = locked.single()
                val before = com.openminis.app.tools.FileTransactions.readExisting(target)
                    ?: return@withLocks null
                val current = before.toString(Charsets.UTF_8)
                val replacement = transform(current) ?: return@withLocks null
                val commit = com.openminis.app.tools.FileTransactions.commit(
                    listOf(
                        com.openminis.app.tools.FileTransactions.Change(
                            target,
                            before,
                            replacement.toByteArray(Charsets.UTF_8),
                        ),
                    ),
                )
                if (commit.nonAtomicPaths.isNotEmpty()) {
                    AppLogger.warning(TAG, "memory entry mutation used non-atomic replace for ${commit.nonAtomicPaths}")
                }
                EntryMutationResult.Success(dateStr)
            }
        } catch (e: Exception) {
            AppLogger.error(TAG, "Failed to mutate $dateStr.md: ${e.message}")
            EntryMutationResult.IOError(e.message ?: "Unknown I/O error")
        }
    }

    private fun normalizeNewlines(value: String): String =
        value.replace("\r\n", "\n").replace("\r", "\n")

    private fun candidateDateStrings(): List<String> {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val now = Date()
        return listOf(fmt.format(now), fmt.format(Date(now.time - 86400_000L)))
    }

    // -- Internal --

    private fun formatFileSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return "%.1f KB".format(kb)
        val mb = kb / 1024.0
        return "%.1f MB".format(mb)
    }

    /**
     * Return newest complete entries first while preserving each entry's line
     * order. The append-based log format makes a plain `reversed()` wrong: it
     * reverses headings, list items and code lines too.
     */
    private fun newestFirstLines(content: String, maxLines: Int): List<String> {
        if (maxLines <= 0 || content.isEmpty()) return emptyList()
        val lines = content.lines()
        if (lines.isEmpty()) return emptyList()

        val blocks = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        var sawMarker = false
        for (line in lines) {
            if (ENTRY_MARKER_LINE.matches(line)) {
                if (current.isNotEmpty()) blocks.add(current)
                current = mutableListOf()
                sawMarker = true
            }
            current.add(line)
        }
        if (current.isNotEmpty()) blocks.add(current)

        // Marker-less files are not append-structured logs. Keep their tail
        // intact instead of inventing an entry order.
        if (!sawMarker) return lines.takeLast(maxLines)

        val selected = mutableListOf<String>()
        var remaining = maxLines
        for (block in blocks.asReversed()) {
            if (remaining <= 0) break
            if (block.size <= remaining) {
                selected.addAll(block)
                remaining -= block.size
            } else if (selected.isEmpty()) {
                // The newest entry alone is larger than the cap. Preserve its
                // internal order and keep its newest tail.
                selected.addAll(block.takeLast(remaining))
                break
            } else {
                // Do not prepend a partial older entry: that would make the
                // displayed boundary ambiguous and buys no newer information.
                break
            }
        }
        return selected
    }

    /**
     * Preview line used by [listAllFiles]. Reads only as many lines as needed
     * via [BufferedReader], stopping at the first non-comment, non-blank line.
     * Keeps memory O(1) regardless of file size — avoids loading every daily
     * log into memory when listing files in Settings → Memory.
     *
     * [P5-empty] If the file contains only HTML comments (edge case after
     * revokeEntry removes the last body entry), return a placeholder so the
     * file-list row doesn't look broken.
     */
    private fun firstContentLineFromFile(file: File): String {
        return try {
            java.io.BufferedReader(file.reader()).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    if (line.isNotBlank() && !line.startsWith("<!--")) {
                        return@use line.take(100)
                    }
                    line = reader.readLine()
                }
                "(empty)"
            }
        } catch (_: Exception) {
            ""
        }
    }

    /** O(1)-memory preview of the newest entry in an append-ordered log. */
    private fun newestContentLineFromFile(file: File): String {
        return try {
            var newest: String? = null
            file.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (ENTRY_MARKER_LINE.matches(line)) {
                        newest = null
                    } else if (newest == null && line.isNotBlank() &&
                        !line.trimStart().startsWith("<!--")
                    ) {
                        newest = line.take(100)
                    }
                }
            }
            newest ?: "(empty)"
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Select matching ±2-line windows newest-first. A timestamp marker is a
     * hard boundary: a match in one entry must not borrow a keyword from an
     * adjacent entry. Within each selected entry the source line order is kept.
     */
    private fun newestKeywordMatchRanges(lines: List<String>, keywords: List<String>): List<IntRange> {
        val blocks = splitEntryRanges(lines)
        val selected = mutableListOf<IntRange>()
        for (block in blocks.asReversed()) {
            val matches = mutableListOf<IntRange>()
            for (i in block) {
                val start = maxOf(block.first, i - 2)
                val end = minOf(block.last, i + 2)
                val text = lines.subList(start, end + 1).joinToString(" ").lowercase()
                if (keywords.all(text::contains)) matches.add(start..end)
            }
            selected.addAll(mergeRanges(matches))
        }
        return selected
    }

    /** Split a file into marker-delimited ranges, including any preamble. */
    private fun splitEntryRanges(lines: List<String>): List<IntRange> {
        if (lines.isEmpty()) return emptyList()
        val starts = lines.indices.filter { ENTRY_MARKER_LINE.matches(lines[it]) }
        if (starts.isEmpty()) return listOf(lines.indices)
        val ranges = mutableListOf<IntRange>()
        if (starts.first() > 0) ranges.add(0 until starts.first())
        for (i in starts.indices) {
            val start = starts[i]
            val endExclusive = starts.getOrNull(i + 1) ?: lines.size
            if (start < endExclusive) ranges.add(start until endExclusive)
        }
        return ranges
    }

    /** UTF-8-safe prefix retaining the most recent search results. */
    private fun truncateUtf8(value: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return value
        var end = maxBytes
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        // If the prefix ends at a multi-byte lead whose continuation was cut,
        // omit that incomplete code point too.
        if (end > 0) {
            val lead = bytes[end - 1].toInt() and 0xFF
            val width = when {
                lead and 0x80 == 0 -> 1
                lead and 0xE0 == 0xC0 -> 2
                lead and 0xF0 == 0xE0 -> 3
                lead and 0xF8 == 0xF0 -> 4
                else -> 1
            }
            if (end - 1 + width > maxBytes) end--
        }
        return String(bytes, 0, end, Charsets.UTF_8)
    }

    /** Hard UTF-8 byte cap with a short, guaranteed-in-budget notice. */
    private fun truncateUtf8WithNotice(value: String, maxBytes: Int, notice: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return value
        val safeNotice = truncateUtf8(notice, maxBytes)
        val suffix = "\n$safeNotice"
        val prefixBudget = (maxBytes - suffix.toByteArray(Charsets.UTF_8).size).coerceAtLeast(0)
        val prefix = truncateUtf8(value, prefixBudget)
        return if (prefix.isEmpty()) safeNotice else prefix + suffix
    }

    private fun mergeRanges(ranges: List<IntRange>): List<IntRange> {
        if (ranges.isEmpty()) return emptyList()
        val sorted = ranges.sortedBy { it.first }
        val result = mutableListOf(sorted[0])
        for (i in 1 until sorted.size) {
            val last = result.last()
            val current = sorted[i]
            if (current.first <= last.last + 1) {
                result[result.lastIndex] = last.first..maxOf(last.last, current.last)
            } else {
                result.add(current)
            }
        }
        return result
    }
}

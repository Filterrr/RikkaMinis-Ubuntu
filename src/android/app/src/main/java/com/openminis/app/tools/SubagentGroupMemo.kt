package com.openminis.app.tools

import java.io.File

/**
 * [feat/subagent-group-scratchpad] One shared note file per spawn batch.
 *
 * The problem this solves is measured in tokens: four research sub-agents of
 * one batch (`spawn_agent × 4`, each detached) explore the SAME repository.
 * Each starts with its own empty working memory, so all four run `rg --files`,
 * all four read the same README, and two of them fall into the same dead end.
 * Nothing is wrong with any single run — the waste is between them.
 *
 * The fix is deliberately NOT a new tool. A sub-agent already holds
 * `file_read` / `file_write` / `shell_execute`; a "group_memo" tool would add
 * a schema per turn, a capability, an approval row and a dispatch branch to do
 * what `echo >>` already does. [DESIGN_PHILOSOPHY] §3: if shell can do it, do
 * not add a tool. What shell CANNOT do is TELL the agent that a shared board
 * exists and where it is. That is the actual missing piece, and it is a line
 * in the run's brief.
 *
 * Concurrency: parallel runs append from different coroutines in one process
 * AND (potentially) from different shell processes. Appends are a single
 * `WRITE` of a bounded line, which is atomic enough on ext4/f2fs for lines far
 * below PIPE_BUF; the in-process lock removes the remaining interleaving from
 * this side.
 */
object SubagentGroupMemo {

    /** Hard ceiling for one read. The board is a scratchpad, not a document. */
    const val MAX_CHARS = 4_000

    /** Hard ceiling for one appended line; models love to paste file bodies. */
    const val MAX_LINE_CHARS = 400

    private const val HEADER =
        "# Shared scratchpad — this spawn batch\n\n" +
            "One line per finding. Keep it short and factual; put the detail in your own report.\n\n"

    private val lock = Any()

    /** Sandbox path of the batch's board. Blank group id → "" (feature off). */
    fun pathFor(groupId: String): String {
        val id = sanitize(groupId)
        if (id.isEmpty()) return ""
        return "${SubagentSkill.ARTIFACTS_DIR}/groups/$id/memo.md"
    }

    /**
     * Create the file with its header when missing. Returns the file, or null
     * when the host path cannot be resolved (a run must never fail because the
     * board could not be made — the feature is an optimisation).
     */
    fun ensure(file: File?): File? {
        if (file == null) return null
        return runCatching {
            synchronized(lock) {
                file.parentFile?.mkdirs()
                if (!file.isFile) file.writeText(HEADER, Charsets.UTF_8)
            }
            file
        }.getOrNull()
    }

    /**
     * Bounded read for the brief: the newest lines win.
     *
     * A batch that runs for an hour can fill the board; the opening lines of a
     * long board are the least relevant to a run that has not started yet, so
     * the tail is what gets inlined.
     */
    fun readTail(file: File?, maxChars: Int = MAX_CHARS): String {
        if (file == null || !file.isFile) return ""
        return runCatching {
            val text = file.readText(Charsets.UTF_8).trim()
            if (text.length <= maxChars) text else "…(older lines elided)\n" + text.takeLast(maxChars)
        }.getOrDefault("")
    }

    /** Append one bounded line. No-op when the line is blank. */
    fun append(file: File?, text: String): Boolean {
        val line = text.trim().replace('\n', ' ').take(MAX_LINE_CHARS)
        if (file == null || line.isEmpty()) return false
        return runCatching {
            synchronized(lock) {
                file.parentFile?.mkdirs()
                if (!file.isFile) file.writeText(HEADER, Charsets.UTF_8)
                file.appendText("- $line\n", Charsets.UTF_8)
            }
            true
        }.getOrDefault(false)
    }

    /**
     * The brief line for a child. Says WHERE the board is, that it is shared
     * with siblings, and the exact command — the agent should not have to
     * invent a protocol.
     *
     * [memberCount] 1 means the run is alone in its batch: there is nobody to
     * share with, so the line is omitted rather than advertising an empty
     * ritual.
     */
    fun briefLine(sandboxPath: String, memberCount: Int): String {
        if (sandboxPath.isBlank() || memberCount <= 1) return ""
        return "## Shared scratchpad (same batch, $memberCount runs)\n\n" +
            "Path: $sandboxPath\n\n" +
            "It is ALREADY on disk and readable with file_read (or `. \"$sandboxPath\"` in " +
            "shell). Check it BEFORE deep exploration: a sibling may have found the entry " +
            "point, the port, or the file that matters. After your own significant finding, " +
            "append ONE short line (bounded to $MAX_LINE_CHARS chars):\n\n" +
            "    printf '%s\\n' '- <finding>' >> \"$sandboxPath\"\n\n" +
            "Never rewrite or delete the file — other runs are appending to it."
    }

    /** Filesystem-safe directory component. Keeps [a-zA-Z0-9_-], folds the rest to '-'. */
    internal fun sanitize(groupId: String): String =
        groupId.trim().map { c -> if (c.isLetterOrDigit() || c == '_' || c == '-') c else '-' }
            .joinToString("")
            .trim('-')
            .take(64)
}
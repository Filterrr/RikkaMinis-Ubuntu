package com.openminis.app.tools

import java.io.File

/**
 * [feat/subagent-roster-routing] The PURE half of the checkpoint format —
 * parsing, directory scanning, recovery-prompt assembly.
 *
 * Why this file exists: `SubagentRunCheckpoint.kt` mixed two very different
 * kinds of code. The format logic (parse a checkpoint, decide which
 * checkpoints describe a genuinely interrupted run, assemble the prompt the
 * parent reads) is pure string + file work and deserves a unit test. The
 * PATH RESOLUTION (mapping a sandbox path to the host file through
 * PRootKernel, which needs a `Context`) is Android glue.
 *
 * Mixing them meant the pure half could only be tested under Gradle —
 * i.e. it was effectively untested, and the rules that decide "is this run
 * REALLY interrupted?" (journal present? already reported?) shipped without
 * a guard.
 *
 * This file holds the pure half; `SubagentRunCheckpoint` keeps the Android
 * entry points and delegates here. No behaviour change — the bodies moved
 * verbatim.
 */
internal object SubagentCheckpointFormat {

    /**
     * [batch2] Commit marker. A journal is only a valid terminal record when
     * this line is present — [SubagentCheckpointFormat] checks it instead of
     * trusting the mere existence of a `.md` file. A torn write (process
     * killed mid-write, disk full) leaves a file WITHOUT the marker, which
     * recovery then treats as absent rather than complete.
     *
     * Lives HERE (the pure, JVM-compilable format object) rather than in
     * [SubagentRunJournal], which imports PRootKernel and cannot be compiled
     * by the local test harness. The journal writer references it.
     */
    const val JOURNAL_COMMIT_MARKER = "<!-- journal-complete -->"

    /** Prefix of the header line (legacy v1 format). */
    const val HEADER_PREFIX = "ckpt-v1|"

    /** [batch2] Prefix of the v2 header line; the body is JSON on line 2. */
    const val HEADER_PREFIX_V2 = "ckpt-v2"

    /** Cap on recovered runs named in one prompt. */
    const val MAX_REPORTED = 5

    /** One interrupted run recovered from disk. */
    data class InterruptedRun(val name: String, val note: String)

    /**
     * [batch2] Render a recovery summary from a checkpoint file's raw text.
     * Supports v2 (JSON body, full task + workspace + artifacts) and the
     * legacy v1 pipe format. Returns null when missing/malformed.
     */
    fun resumeNote(ckptText: String?): String? {
        if (ckptText.isNullOrBlank()) return null
        val lines = ckptText.lines().filter { it.isNotBlank() }
        val first = lines.firstOrNull() ?: return null
        if (first.startsWith(HEADER_PREFIX_V2)) {
            return resumeNoteV2(lines.getOrNull(1))
        }
        val header = first.takeIf { it.startsWith(HEADER_PREFIX) } ?: return null
        val parts = header.removePrefix(HEADER_PREFIX).split('|')
        val skillId = parts.getOrNull(0).orEmpty()
        val skillName = parts.getOrNull(1).orEmpty()
        val query = parts.getOrNull(2).orEmpty()
        val progress = lines.getOrNull(1).orEmpty()
        return buildString {
            appendLine("[sub-agent interrupted mid-run — checkpoint recovered]")
            appendLine("- skill: $skillName (id: $skillId)")
            if (query.isNotBlank()) appendLine("- task: $query")
            if (progress.isNotBlank()) appendLine("- progress: $progress")
            appendLine("- the run died before producing a terminal report; resume by re-spawning " +
                "the skill with this context, or read any partial artifacts it listed.")
        }.trim()
    }

    /** [batch2] v2 JSON body → recovery note with the FULL evidence set. */
    private fun resumeNoteV2(jsonLine: String?): String? {
        if (jsonLine.isNullOrBlank()) return null
        val obj = runCatching { org.json.JSONObject(jsonLine) }.getOrNull() ?: return null
        val skillId = obj.optString("skillId")
        val skillName = obj.optString("skillName")
        val query = obj.optString("query")
        val workspaceDir = obj.optString("workspaceDir")
        val turns = obj.optInt("turns")
        val maxTurns = obj.optInt("maxTurns")
        val preview = obj.optString("lastTextPreview")
        val artifacts = runCatching {
            val arr = obj.optJSONArray("artifacts") ?: org.json.JSONArray()
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
        return buildString {
            appendLine("[sub-agent interrupted mid-run — checkpoint recovered]")
            appendLine("- skill: $skillName (id: $skillId)")
            if (query.isNotBlank()) appendLine("- task: $query")
            appendLine("- progress: turn $turns/$maxTurns completed before process death")
            if (workspaceDir.isNotBlank()) appendLine("- workspace: $workspaceDir")
            if (artifacts.isNotEmpty()) appendLine("- artifacts already written: ${artifacts.joinToString(", ")}")
            if (preview.isNotBlank()) appendLine("- last output: $preview")
            appendLine("- this is an INTERRUPTED scene, not a terminal result. Re-spawn the skill ")
            appendLine("  with the task above; verify the listed artifacts first and continue from ")
            appendLine("  where it stopped instead of redoing completed work.")
        }.trim()
    }

    /**
     * [T-subagent-ckpt-recovery] The directory-level contract, split out from
     * the scan so the decision rules are testable against a real temp
     * directory without an Android Context.
     *
     * Contract that keeps it safe to call on every session open:
     *  - a checkpoint is only reported when its matching JOURNAL is absent.
     *    The journal is the terminal record, written on success / failure /
     *    cancel and followed by `sweep` of the checkpoint; a .ckpt WITH a
     *    journal means the sweep was skipped (a torn-down process) — still an
     *    interrupted run — but a .ckpt WITHOUT one is unambiguous, and
     *    reporting a run that already reported itself would duplicate context.
     *  - files are capped by [maxReported] so a pathological directory cannot
     *    flood the prompt; the newest are preferred.
     */
    fun scanDirectory(dir: File, maxReported: Int = MAX_REPORTED): List<InterruptedRun> {
        if (!dir.isDirectory) return emptyList()
        val files = dir.listFiles()?.filter { it.isFile } ?: return emptyList()
        if (files.isEmpty()) return emptyList()
        // Journal presence decides — but [batch2] only a COMMITTED journal
        // counts. A torn write (killed mid-write, disk full) leaves a .md
        // without the commit marker; treating that as "already reported"
        // would hide the checkpoint and lose the run's findings.
        val journalIds = files
            .filter { it.name.endsWith(".md") && !it.name.endsWith(".tmp") }
            .filter { f ->
                runCatching {
                    f.readText().contains(SubagentCheckpointFormat.JOURNAL_COMMIT_MARKER)
                }.getOrDefault(false)
            }
            .map { it.name.removeSuffix(".md") }
            .toSet()
        return files
            .filter { it.name.endsWith(".ckpt") }
            .filterNot { it.name.removeSuffix(".ckpt") in journalIds }
            .sortedByDescending { it.lastModified() }
            .take(maxReported)
            .mapNotNull { f ->
                val note = resumeNote(runCatching { f.readText() }.getOrNull()) ?: return@mapNotNull null
                if (note.isBlank()) null else InterruptedRun(name = f.name, note = note)
            }
    }

    /**
     * [T-subagent-ckpt-recovery] Render the whole scan as ONE prompt block, or
     * null when nothing was interrupted. Bounded and explicit about what the
     * parent should do, because the parent sees this as part of a normal turn
     * and must not mistake it for a live result.
     */
    fun buildRecoveryPrompt(runs: List<InterruptedRun>): String? {
        if (runs.isEmpty()) return null
        return buildString {
            appendLine("[sub-agent recovery] ${runs.size} sub-agent run(s) from this chat were ")
            appendLine("interrupted by process death and never reported their findings:")
            for (r in runs) {
                appendLine()
                appendLine(r.note)
            }
            appendLine()
            append("These are RECOVERED fragments, not live results — their work stopped mid-flight. ")
            // [feat/subagent-roster-routing] P2-9 — say EXACTLY how to
            // resume. The old wording said "resume it (re-spawn with the
            // task above)", which left the parent to guess the tool call —
            // and a parent that guesses the skill name wrong loses the
            // resume. Naming the tool and the field makes it one call.
            append("To resume one, call spawn_agent with skill_name = the skill id given above ")
            append("and query = the task line above; the run starts from scratch, so say ")
            append("in the query which parts are already done. ")
            append("Otherwise discard it if the task is no longer relevant.")
        }.trim()
    }

    /**
     * [T-subagent-ckpt-recovery] Mark a reported checkpoint as SEEN so a
     * scan reports each interrupted run exactly ONCE.
     *
     * The bug this closes: the recovery prompt enqueues on every session
     * open, and nothing said "this one was already surfaced" — a user who
     * backgrounded the app and came back got the same recovery turn again
     * (and again), each copy burning parent context and inviting the model
     * to redo recovered work. Renaming to `.ckpt.seen` is atomic, keeps the
     * evidence on disk for debugging, and is invisible to the scan (which
     * only reads `*.ckpt`).
     *
     * Rename can fail across mount boundaries; the fallback is delete, so
     * the goal (report once) still holds.
     */
    fun markReportedIn(file: File) {
        if (!file.name.endsWith(".ckpt")) return
        val seen = File(file.parentFile, "${file.name}.seen")
        if (!file.renameTo(seen)) {
            file.delete()
        }
    }

    /** Collapse newlines/tabs so a record always stays on one line. */
    fun oneLine(s: String): String =
        s.replace("\r", " ").replace("\n", " ⏎ ").replace("\t", " ")
}

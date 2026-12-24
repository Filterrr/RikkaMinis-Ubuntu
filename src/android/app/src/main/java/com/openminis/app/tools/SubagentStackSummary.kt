package com.openminis.app.tools

/**
 * [feat/subagent-stack-row] Pure model for the V2 "task stack" row — the
 * in-chat replacement for the horizontally-scrolling capsule line.
 *
 * Why this file exists (same rule the rest of the sub-agent subsystem
 * follows): every decision that can be WRONG must be testable on the plain
 * JVM. The two things most likely to be wrong here are:
 *  - which counters the collapsed line shows (a zero must not render, a
 *    failure must never disappear, and the order is fixed);
 *  - what "current activity" a row claims (a queued run must not claim to
 *    be grepping, a failed run must say why).
 *
 * Both are pure functions of the registry snapshot. This file returns
 * STRUCTURED facts, never user-facing prose: the Compose layer owns the
 * wording so the row is localized like the rest of the app. (The old
 * capsule hard-coded English "Running"/"Queued" from
 * [SubagentRunFormat.statusLabel] — a Chinese build showed English state
 * words. Not repeating that here.)
 *
 * The row has TWO states:
 *  - COLLAPSED: one line, ~30dp — "subtasks · running N · queued N ·
 *    done N · failed N", plus a 2dp aggregate progress rail.
 *  - EXPANDED: one line per run — name, live activity, right-hand
 *    duration / turns.
 */
object SubagentStackSummary {

    /** Which counter a collapsed-line part is. Rendered order = enum order. */
    enum class Bucket { RUNNING, QUEUED, COMPLETED, FAILED }

    /** One rendered counter: which bucket, and how many runs it stands for. */
    data class Part(val bucket: Bucket, val count: Int)

    /** The four buckets, computed once and shared by row / rail / a11y label. */
    data class Counts(
        val running: Int,
        val queued: Int,
        val completed: Int,
        val failed: Int,
    ) {
        val active: Int get() = running + queued
        val total: Int get() = running + queued + completed + failed
        /** Nothing to show at all — the caller renders nothing. */
        val isEmpty: Boolean get() = total == 0
        /** Every run finished and none failed. */
        val allClean: Boolean get() = active == 0 && failed == 0 && completed > 0
        val anyFailed: Boolean get() = failed > 0
    }

    /**
     * What an expanded row should claim the run is doing.
     *
     * Structured, not prose — see the file header. Each case maps to exactly
     * one localized sentence in the Compose layer.
     */
    sealed interface Activity {
        /** Alive but blocked on a question from the sub-agent. */
        data object WaitingForUser : Activity

        /** Waiting for a concurrency slot. [waitedMs] is 0 when unknown. */
        data class Queued(val waitedMs: Long) : Activity

        /** The freshest tool step, or the declared task title. */
        data class Working(val text: String) : Activity

        /** Terminal, unsuccessful. [reason] may be null (no detail recorded). */
        data class Failed(val reason: String?, val timedOut: Boolean) : Activity

        /** Finished, with the report's own one-line summary when it had one. */
        data class Done(val summary: String?) : Activity

        /** Cancelled by the user — not a failure, but not a success either. */
        data object Cancelled : Activity
    }

    /**
     * Fold the registry list into the four counters.
     *
     * QUEUED is its own bucket, not part of "running": the user's question in
     * the collapsed state is "is it moving?", and a queued run is explicitly
     * NOT moving (it is waiting for a concurrency slot). Folding the two
     * together would make a stacked-up batch look busy when nothing is
     * actually executing.
     */
    fun counts(runs: List<SubagentRunRegistry.Run>): Counts {
        var running = 0
        var queued = 0
        var completed = 0
        var failed = 0
        for (run in runs) {
            when {
                run.isQueued -> queued++
                run.isExecuting -> running++
                run.status == SubagentRunRegistry.RunStatus.SUCCESS -> completed++
                // TIMED_OUT and CANCELLED are not successes. A cancelled run
                // the user cancelled themselves is still "did not finish the
                // work", and a timed-out one definitely is not — counting
                // either as completed would hide exactly the case the user
                // needs to see.
                else -> failed++
            }
        }
        return Counts(running, queued, completed, failed)
    }

    /**
     * The collapsed line's parts, ZERO-OMITTED, in fixed order.
     *
     * Zero-omission is the rule that keeps the line short (it is meant to be
     * ~30dp and read at a glance); the FAILED bucket is the exception that
     * must never be silent, so it is emitted whenever the count is non-zero
     * — including when everything else is zero.
     */
    fun parts(counts: Counts): List<Part> = buildList {
        if (counts.running > 0) add(Part(Bucket.RUNNING, counts.running))
        if (counts.queued > 0) add(Part(Bucket.QUEUED, counts.queued))
        if (counts.completed > 0) add(Part(Bucket.COMPLETED, counts.completed))
        if (counts.failed > 0) add(Part(Bucket.FAILED, counts.failed))
    }

    /**
     * Aggregate progress for the 2dp rail, in [0,1], or null when no run is
     * executing.
     *
     * Aggregation rule: the MEAN of each executing run's turn fraction.
     * Deliberate choices:
     *  - queued runs contribute nothing, so a batch that is mostly waiting
     *    does not look 80% done because one child is on turn 8 of 10;
     *  - terminal runs are excluded entirely — the rail describes "how far
     *    along is the work still in flight", and including finished work
     *    would make it jump backwards when a new run joins;
     *  - clamped away from both ends so a live rail always reads as moving
     *    and never as stuck-full (same rule the old capsule used).
     */
    fun aggregateProgress(
        runs: List<SubagentRunRegistry.Run>,
        nowMs: Long = System.currentTimeMillis(),
    ): Float? {
        val fractions = runs.mapNotNull { timeProgress(it, nowMs) }
        if (fractions.isEmpty()) return null
        return fractions.average().toFloat().coerceIn(0.04f, 0.96f)
    }

    /** One run's time fraction, or null when it is not executing / has no clock. */
    private fun timeProgress(run: SubagentRunRegistry.Run, nowMs: Long): Float? {
        if (!run.isExecuting || run.timeoutSeconds <= 0) return null
        val activeWait = if (run.waitingUserSinceMs > 0L) (nowMs - run.waitingUserSinceMs).coerceAtLeast(0L) else 0L
        val elapsedMs = (nowMs - run.startedAtMs - run.userWaitMillis - activeWait).coerceAtLeast(0L)
        val totalMs = run.timeoutSeconds * 1000L
        return (elapsedMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * The expanded row's "what is it doing RIGHT NOW".
     *
     * Priority, and why:
     *  1. waiting for a user answer — the single fact that explains a run
     *     that has stopped moving while still being alive;
     *  2. queued — say so plainly, with the measured wait when known;
     *  3. the LAST step — its title is the freshest human description of the
     *     work ("grep ProviderConfigMapping.kt"), which is what the user
     *     wants from a stack row. Falls back to the declared title when no
     *     step has been recorded yet;
     *  4. terminal: the failure reason for a failed/timed-out run, the report
     *     summary for a success — a finished row that only says "done" wastes
     *     the one line it has.
     */
    fun activity(run: SubagentRunRegistry.Run): Activity {
        if (run.waitingUserSinceMs > 0L) return Activity.WaitingForUser
        if (run.isQueued) return Activity.Queued(run.queueWaitMs ?: 0L)
        if (run.isExecuting) {
            val text = lastStepText(run) ?: run.title.takeIf { it.isNotBlank() }
            return if (text != null) Activity.Working(text) else Activity.Working("")
        }
        return when (run.status) {
            SubagentRunRegistry.RunStatus.SUCCESS -> Activity.Done(
                run.parsedReport?.summary?.takeIf { it.isNotBlank() }?.let { clip(it, SUMMARY_MAX) }
                    ?: lastStepText(run)
                    ?: run.resultText.lineSequence().firstOrNull { it.isNotBlank() }
                        ?.let { clip(it, SUMMARY_MAX) },
            )
            SubagentRunRegistry.RunStatus.TIMED_OUT -> Activity.Failed(
                run.error?.let { clip(it, ERROR_MAX) },
                timedOut = true,
            )
            SubagentRunRegistry.RunStatus.FAILED -> Activity.Failed(
                run.error?.let { clip(it, ERROR_MAX) },
                timedOut = false,
            )
            SubagentRunRegistry.RunStatus.CANCELLED -> Activity.Cancelled
            // RUNNING/QUEUED were handled above; this branch is unreachable
            // but keeps the `when` exhaustive without a silent else.
            else -> Activity.Working(run.title)
        }
    }

    /**
     * Stable identity shared by the chat row and the detail-page title.
     *
     * The selected configured role wins over its implementation runtime:
     * a role named "代码侦查" running on General is still "代码侦查".
     * Other profiles and skills retain their own names. Only the default
     * General profile uses the localized built-in general label.
     * The model's tool_title is a task description, never an agent identity.
     */
    data class Identity(
        /** Runtime provenance, used for the built-in badge. */
        val builtIn: Boolean,
        /** Actual selected role/profile/skill name. */
        val label: String,
        /** Task title, absent when generic or equal to the identity. */
        val detail: String?,
        /** Localize ONLY the default General profile, not all profiles. */
        val useGeneralLabel: Boolean = false,
    )

    fun identity(run: SubagentRunRegistry.Run): Identity {
        val title = run.title.trim()
        val selectedName = run.agentDisplayName.trim()
        val profile = run.agentKind == "profile"
        val runtimeName = run.skillName.trim()
        val name = selectedName.ifEmpty { runtimeName }.ifEmpty {
            if (profile) run.skillId.trim().removePrefix("profile:") else run.skillId.trim()
        }.ifEmpty { title }
        val genericTitle = title.isEmpty() || title.equals("Sub-agent", ignoreCase = true)
        // Stable profile ids take precedence; the name check is only for
        // legacy snapshots without a profile id. A custom role on General
        // must never be renamed to the runtime's generic label.
        val generalProfile = if (run.skillId.startsWith("profile:", ignoreCase = true)) {
            run.skillId.equals("profile:general", ignoreCase = true)
        } else {
            runtimeName.equals("general", ignoreCase = true) ||
                runtimeName.equals("general sub agent", ignoreCase = true)
        }
        return Identity(
            builtIn = profile,
            label = name,
            detail = title.takeUnless { genericTitle || it.equals(name, ignoreCase = true) },
            useGeneralLabel = profile && selectedName.isEmpty() && generalProfile,
        )
    }

    /**
     * [feat/subagent-time-only-budget] Turns are a count, not a budget: the
     * label shows how many the run has taken and nothing else. There is no
     * denominator any more — the clock is the only limit.
     */
    fun turnLabel(run: SubagentRunRegistry.Run): String =
        if (run.turn > 0) "turn ${run.turn}" else ""

    /** Token cost for the right-hand meta, or null when never reported. */
    fun costLabel(run: SubagentRunRegistry.Run): String? = SubagentRunFormat.tokenCost(run)

    /** The freshest step's title, marked when that step itself failed. */
    private fun lastStepText(run: SubagentRunRegistry.Run): String? {
        val step = run.steps.lastOrNull() ?: return null
        val title = step.toolTitle.ifBlank { step.toolName }.takeIf { it.isNotBlank() } ?: return null
        return if (step.status == SubagentRunRegistry.ToolStepStatus.FAILED) {
            clip("✕ $title", ERROR_MAX)
        } else {
            clip(title, SUMMARY_MAX)
        }
    }

    private fun clip(text: String, max: Int): String {
        val oneLine = text.replace('\n', ' ').replace('\r', ' ').trim()
        return if (oneLine.length <= max) oneLine else oneLine.take(max - 1).trimEnd() + "…"
    }

    /**
     * Sort key for the expanded stack: live work first, then queued, then
     * terminal — newest terminal on top. A stack that reorders itself while
     * the user is reading it is worse than one that is slightly stale, so
     * the ordering within a bucket is stable (start time for live/queued).
     */
    fun order(runs: List<SubagentRunRegistry.Run>): List<SubagentRunRegistry.Run> {
        fun rank(run: SubagentRunRegistry.Run) = when {
            run.status == SubagentRunRegistry.RunStatus.QUEUED -> 1
            run.isExecuting -> 0
            else -> 2
        }
        return runs.sortedWith(
            compareBy<SubagentRunRegistry.Run> { rank(it) }
                .thenByDescending { if (rank(it) == 2) it.endedAtMs else it.startedAtMs },
        )
    }

    /** Which half of the expanded stack a section is. */
    enum class SectionKind { ACTIVE, FINISHED }

    /**
     * One section of the expanded stack.
     *
     * ACTIVE = running + queued (work that still owes you something);
     * FINISHED = every terminal run, newest first.
     *
     * [feat/subagent-stack-scroll] This split exists because the expanded
     * list became SCROLLABLE: once it can hold all ~20 retained runs, the
     * finished ones must be grouped and labelled, or the user scrolling a
     * long chat cannot tell where "still working" ends and "history" begins.
     */
    data class Section(val kind: SectionKind, val runs: List<SubagentRunRegistry.Run>)

    /**
     * Split the ordered roster into the two display sections. Empty sections
     * are omitted, so a chat with only finished runs renders no ACTIVE header.
     */
    fun sections(runs: List<SubagentRunRegistry.Run>): List<Section> {
        val ordered = order(runs)
        val active = ordered.filter { it.isActive }
        val finished = ordered.filterNot { it.isActive }
        return buildList {
            if (active.isNotEmpty()) add(Section(SectionKind.ACTIVE, active))
            if (finished.isNotEmpty()) add(Section(SectionKind.FINISHED, finished))
        }
    }

    /**
     * Longest scrollable expanded list. The registry already retains at most
     * [SubagentRunRegistry.MAX_RETAINED_RUNS] (20) runs, so this is not a data
     * cap — it is a rendering guard: an expanded list that grows without bound
     * would push the composer off-screen on a phone.
     */
    const val MAX_VISIBLE_ROWS = 20

    /**
     * Height cap for the scrollable list, in dp. Deliberately shorter than the
     * "420dp" a non-scrolling block used: with scrolling available, a shorter
     * window keeps chat context visible while still showing ~5 rows.
     */
    const val EXPANDED_MAX_HEIGHT_DP = 300

    const val ERROR_MAX = 90
    const val SUMMARY_MAX = 90
}
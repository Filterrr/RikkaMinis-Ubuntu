package com.openminis.app.tools

/**
 * [feat/subagent-pipeline-handoff] Direct data hand-off between dependent
 * runs.
 *
 * [batch3-dependency-orchestration] added `depends_on`: a run can WAIT for
 * another. But waiting is only ordering — the dependent run started empty and
 * the only way its work reached the next stage was through the PARENT: the
 * parent read dependency A's report (thousands of tokens), then re-typed the
 * relevant half into B's `query` (thousands more). Three stages of a pipeline
 * meant the parent paid for the whole pipeline twice, and the "summary" B got
 * was a paraphrase of a paraphrase.
 *
 * `pipe_from` closes that: the runner reads the named runs' final reports and
 * hands them to the child verbatim, bounded, with their artifact lists. The
 * parent's context is not involved at all.
 *
 * This object is PURE — formatting and clipping only, no IO. The runner does
 * the reading, because that is where the registry lives.
 */
object SubagentHandoff {

    /** Whole block ceiling. Everything here lands in ONE user message. */
    const val MAX_TOTAL_CHARS = 6_000

    /**
     * Per-source ceiling. Deliberately smaller than the total: four sources
     * should each get a readable share instead of the first one eating the
     * budget and the rest arriving as "[clipped]".
     */
    const val MAX_PER_SOURCE_CHARS = 2_400

    /**
     * One upstream run's deliverable.
     *
     * @param runId full run id (the block shows the first 8 chars — that is
     *   what the pills and logs show, and two runs of one batch are
     *   distinguishable that way without spending 36 chars per line).
     * @param report the run's final text. Blank = the run finished without a
     *   written report; that is stated, not silently skipped, because an empty
     *   section reads as "there was nothing to hand over".
     * @param artifacts canonical sandbox paths the run produced.
     */
    data class Source(
        val runId: String,
        val skillName: String,
        val report: String,
        val artifacts: List<String> = emptyList(),
        /** Terminal status label, e.g. "done" — kept for degraded runs. */
        val statusLabel: String = "",
    )

    /**
     * Render the hand-off block, or "" when there is nothing to hand over.
     *
     * The text is addressed to the CHILD model, so it says what the material
     * IS and what to do with it — a bare dump invites the child to re-run the
     * same research to "verify" it.
     */
    fun build(
        sources: List<Source>,
        totalBudget: Int = MAX_TOTAL_CHARS,
        perSourceBudget: Int = MAX_PER_SOURCE_CHARS,
    ): String {
        if (sources.isEmpty() || totalBudget <= 0) return ""
        val sb = StringBuilder()
        sb.append(
            "# Upstream results handed to you\n\n" +
                "These runs finished BEFORE yours and their findings are already " +
                "on disk. Read them first: do NOT repeat the reads, searches or " +
                "commands they already did. Verify a claim only when your own work " +
                "depends on its correctness, and treat their gaps as your open items.\n",
        )
        var remaining = totalBudget
        // Per-source SHARE: dividing the budget up front is what guarantees
        // every source appears. Taking min(perSource, remaining) greedily let
        // the first two reports eat the whole block and the rest vanished —
        // a silent drop, which is the one thing a hand-off must not do.
        val share = maxOf(200, minOf(perSourceBudget, totalBudget / sources.size))
        for (src in sources) {
            if (remaining <= 120) break
            val header = "\n## run ${src.runId.take(8)} · ${src.skillName.ifBlank { "sub-agent" }}" +
                (if (src.statusLabel.isNotBlank()) " · ${src.statusLabel}" else "") + "\n\n"
            val body = if (src.report.isBlank()) {
                "_(the run finished without a written report — check its artifacts instead)_"
            } else {
                clip(src.report, minOf(share, remaining - header.length))
            }
            sb.append(header).append(body).append('\n')
            if (src.artifacts.isNotEmpty()) {
                sb.append("\nArtifacts: ")
                    .append(src.artifacts.take(12).joinToString(", "))
                if (src.artifacts.size > 12) sb.append(", +${src.artifacts.size - 12} more")
                sb.append('\n')
            }
            remaining = totalBudget - sb.length
        }
        return sb.toString().trimEnd()
    }

    /**
     * Clip to [max] chars, keeping BOTH ends: the beginning says what the run
     * did, the end is where a report writes its conclusion and gaps. A middle
     * cut with an explicit marker beats a silent truncation that makes the
     * child believe the report ended where it actually got cut.
     */
    internal fun clip(text: String, max: Int): String {
        val clean = text.trim()
        if (max <= 0 || clean.length <= max) return clean
        if (max < 200) return clean.take(max) + "…"
        val head = max * 2 / 3
        val tail = max - head - 40
        return clean.take(head) +
            "\n…[${clean.length - head - tail} chars clipped]…\n" +
            clean.takeLast(tail)
    }

    /**
     * Which ids the hand-off must read, given the `pipe_from` argument.
     *
     * Parsing lives here (not inline in the runner) so the separators and the
     * dedupe rule are testable: `depends_on` used ',', ';' and spaces because
     * models emit all three, and `pipe_from` must accept the same without the
     * two disagreeing.
     */
    fun parseIds(raw: String?): List<String> =
        raw.orEmpty()
            .split(',', ';', ' ', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
}
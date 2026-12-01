package com.openminis.app.sandbox

/**
 * Strips ANSI escape sequences and handles CR-based line overwrites
 * from terminal output. Corresponds to iOS AIChatViewModel.sanitizeTerminalOutput().
 */
object TerminalSanitizer {

    // Matches ANSI/VT escape sequences:
    //   ESC [ ... final_byte (CSI sequences)
    //   ESC ] ... ST (OSC sequences terminated by BEL or ESC\)
    //   ESC followed by single character (simple escapes)
    private val ANSI_REGEX = Regex(
        """\x1B(?:\[[0-9;]*[A-Za-z]|\][^\x07]*(?:\x07|\x1B\\)|\[[0-9;]*m|[()][0-2AB]|[A-Za-z])"""
    )

    /**
     * [T-android-longsession-sanitize-pretrim / GH#326] Ceiling applied to
     * [sanitize]'s INPUT, before its multi-pass rewrite.
     *
     * Sized at 8x the 50 000-char output cap rather than close to it, because
     * the trim happens before escape-stripping: the margin has to absorb
     * whatever the passes are about to delete, so that a result which would
     * have fitted under the final cap after cleaning is never shortened by
     * this. 400k chars is ~800 KB — bounded work for the passes, while still
     * far more text than the 50k that ultimately survives.
     */
    private const val PRE_SANITIZE_MAX_CHARS = 400_000

    /**
     * Sanitize terminal output in two passes:
     * 1. CR folding — simulate carriage return overwriting
     * 2. Strip remaining ANSI/VT escape sequences
     */
    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return raw

        // [T-android-longsession-sanitize-pretrim / GH#326] Cut the input down
        // BEFORE the five full-copy passes below.
        //
        // Those passes each materialise another string the size of their input
        // (foldCarriageReturns builds a StringBuilder, then two Regex.replace,
        // a .filter, and a .lines()/joinToString), so peak transient memory is
        // several times the raw output — while the caller throws all but
        // [truncateIfNeeded]'s 50k away one line later. A command that dumps a
        // large file or a runaway build log therefore allocates hundreds of MB
        // of char[] for a result that was always going to be discarded, and
        // those large contiguous allocations are served by the allocator's
        // secondary (mmap) path — the documented shape of the
        // `Scudo ERROR: internal map failure` self-abort seen in the field.
        //
        // Pre-trimming keeps a generous margin over the final cap so the
        // visible result is unchanged in every realistic case: sanitising can
        // only ever SHRINK the text (it deletes escapes and control bytes), so
        // any input already under the margin is untouched, and for a larger one
        // the head/tail this keeps still bracket far more than the 50k that
        // survives. Only the discarded middle of an enormous dump is affected,
        // and that middle was never going to be shown.
        val pre = truncateIfNeeded(raw, PRE_SANITIZE_MAX_CHARS)

        // Pass 1: CR folding
        val crFolded = foldCarriageReturns(pre)

        // Pass 2: Strip ANSI sequences
        val stripped = ANSI_REGEX.replace(crFolded, "")

        // Pass 3: Remove null bytes and non-printable control chars (except \n \t)
        val cleaned = stripped.filter { it == '\n' || it == '\t' || it.code >= 0x20 }

        // Pass 4: Remove "null" artifacts from PRoot/pipe issues
        // - Lines that are entirely "null"
        // - Runs of repeated "null" (e.g., "nullnullnull" → "")
        // - Lines that are just "null" appended to a prefix (e.g., "file:nullnullnull")
        val noNullLines = cleaned.lines()
            .filter { it.trim() != "null" }
            .joinToString("\n")
            .replace(Regex("(?:null){2,}"), "") // Remove runs of 2+ consecutive "null"

        // Pass 5: Collapse excessive blank lines (3+ consecutive → 2).
        // Deliberately no .trim() here: leading whitespace (progress-bar
        // prefixes like " 100%[...]") and trailing whitespace (padding that
        // erases a previously longer overwritten line) are semantically
        // meaningful, and sanitize must preserve them.
        return noNullLines.replace(Regex("\n{3,}"), "\n\n")
    }

    /**
     * Truncate output if it exceeds maxChars, keeping head and tail.
     */
    fun truncateIfNeeded(output: String, maxChars: Int = 50_000): String {
        if (output.length <= maxChars) return output

        val keepEach = maxChars / 2
        val head = output.substring(0, keepEach)
        val tail = output.substring(output.length - keepEach)
        val omitted = output.length - maxChars
        return "$head\n\n[... $omitted characters omitted ...]\n\n$tail"
    }

    /**
     * Simulate CR (\r) behavior with real terminal column semantics: each \r
     * resets the write cursor to column 0 and subsequent characters overwrite
     * in place. This matters when a shorter line overwrites a longer one —
     * "AAAA\rBB" must yield "BBAA", not "BB" (the last-segment shortcut would
     * drop the tail that a real terminal keeps).
     *
     * \r\n is handled naturally: lines are split on \n first, so a trailing
     * \r in "line1\r" just resets the cursor with nothing following it.
     */
    private fun foldCarriageReturns(text: String): String {
        val lines = text.split('\n')
        val result = StringBuilder()
        val matcher = ANSI_REGEX.toPattern().matcher("")

        for ((index, line) in lines.withIndex()) {
            if (index > 0) result.append('\n')

            if ('\r' !in line) {
                result.append(line)
                continue
            }

            result.append(foldLineWithCarriageReturns(line))
        }

        return result.toString()
    }

    private fun foldLineWithCarriageReturns(line: String): String {
        val buffer = StringBuilder()
        var cursor = 0
        for (ch in line) {
            if (ch == '\r') {
                cursor = 0
            } else {
                if (cursor == buffer.length) {
                    buffer.append(ch)
                } else {
                    buffer.setCharAt(cursor, ch)
                }
                cursor++
            }
        }
        return buffer.toString()
    }
}

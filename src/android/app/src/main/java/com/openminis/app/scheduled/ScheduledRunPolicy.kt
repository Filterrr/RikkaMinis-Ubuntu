package com.openminis.app.scheduled

/**
 * [feat/scheduled-agent-ux] Retry policy for unattended runs.
 *
 * A scheduled task fires at 07:00 whether or not the network is up. One
 * rate-limit hiccup should not burn the day's report, so transient failures
 * get a bounded retry with backoff, and a *provider* failure (bad key, dead
 * instance, model removed) may switch to another configured model.
 *
 * Pure functions only — the JVM test harness cannot instantiate the runner.
 */
internal object ScheduledRunPolicy {

    /** Total attempts, including the first one. */
    const val MAX_ATTEMPTS = 3

    private val RETRY_DELAYS_MS = longArrayOf(20_000L, 60_000L)

    /** Delay before attempt [attempt]+1 (attempt is 1-based). */
    fun retryDelayMs(attempt: Int): Long =
        RETRY_DELAYS_MS.getOrElse((attempt - 1).coerceAtLeast(0)) { RETRY_DELAYS_MS.last() }

    /**
     * Retry only when the run has burned less than half its wall-clock budget
     * and at least two minutes remain — a retry that starts with 30 seconds
     * left is just a slower failure.
     */
    fun hasBudgetForRetry(elapsedMs: Long, budgetMs: Long): Boolean {
        if (budgetMs <= 0) return false
        val remaining = budgetMs - elapsedMs
        return elapsedMs < budgetMs / 2 && remaining > 2 * 60_000L
    }

    /**
     * Transient = worth repeating unchanged: network blips, rate limits,
     * upstream 5xx, timeouts, overload. These are the failures that make an
     * unattended run look broken while the next attempt would succeed.
     */
    fun isTransient(text: String?): Boolean {
        val t = text?.lowercase() ?: return false
        if (t.isBlank()) return false
        return TRANSIENT_MARKERS.any { t.contains(it) }
    }

    /**
     * Provider-shaped = worth switching models: auth/key/quota/model-not-found
     * and the transport failures above. A tool failure ("file not found",
     * "command exited 1") is NOT provider-shaped — another model would hit
     * the same wall and cost money.
     */
    fun isProviderFailure(text: String?): Boolean {
        val t = text?.lowercase() ?: return false
        if (t.isBlank()) return false
        if (isTransient(t)) return true
        return PROVIDER_MARKERS.any { t.contains(it) }
    }

    private val TRANSIENT_MARKERS = listOf(
        "rate limit",
        "rate-limited",
        "ratelimit",
        "too many requests",
        " 429",
        "429 ",
        " 500",
        " 502",
        " 503",
        " 504",
        "timeout",
        "timed out",
        "time out",
        "connection reset",
        "connection refused",
        "connection closed",
        "connect timed out",
        "network error",
        "network is unreachable",
        "unreachable",
        "socket",
        "temporarily unavailable",
        "service unavailable",
        "overloaded",
        "upstream error",
        "bad gateway",
        "try again",
    )

    private val PROVIDER_MARKERS = listOf(
        "invalid api key",
        "invalid_api_key",
        "unauthorized",
        "unauthorised",
        "authentication",
        " 401",
        " 403",
        "quota",
        "insufficient balance",
        "credit",
        "model not found",
        "model_not_found",
        "no such model",
        "provider instance",
        "provider build",
        "provider error",
        "provider returned",
        "api key",
        "api-key",
        "missing key",
        "no usable api key",
    )

    // ── [feat/scheduled-silent-patrol] Output contract ────────────────────
    //
    // A silent patrol needs a machine-decidable answer to "was anything
    // wrong?", and the model's free prose is not one. The contract is the
    // same one monitoring tools have used for decades: the FIRST line of the
    // report starts with OK or ALERT. It is stated in the prompt (see
    // [withSilentContract]) and read back here — one definition, so the two
    // cannot drift and a model that ignores the contract is treated as ALERT
    // (never as "all clear").

    const val OK_PREFIX = "OK:"
    const val ALERT_PREFIX = "ALERT:"

    /** Prepended to a silent task's prompt; the task text is left untouched below it. */
    fun withSilentContract(prompt: String): String =
        "OUTPUT CONTRACT (this is a silent patrol — a wrong 'OK' is worse than a false alarm):\n" +
            "- If nothing needs the user's attention, answer with a first line starting `$OK_PREFIX` " +
            "followed by one sentence of what you checked, then the detail below it.\n" +
            "- If anything needs attention (failure, threshold crossed, unexpected change, " +
            "something you could not verify), start with `$ALERT_PREFIX` and put the actionable " +
            "fact in the first sentence.\n" +
            "- Never start with OK when a check failed, was skipped, or you are unsure.\n\n" +
            "TASK:\n$prompt"

    /**
     * Did the run raise an alarm? True when it failed, when the report starts
     * with ALERT, or when it does not start with OK at all — a model that
     * ignored the contract did not say "all clear", and treating that silence
     * as approval is exactly the failure mode this feature exists to avoid.
     */
    fun isAlert(report: String?, runSucceeded: Boolean = true): Boolean {
        if (!runSucceeded) return true
        val firstLine = report.orEmpty()
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return true
        val upper = firstLine.uppercase()
        return !upper.startsWith(OK_PREFIX)
    }
}

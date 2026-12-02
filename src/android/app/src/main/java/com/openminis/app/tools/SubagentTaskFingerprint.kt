package com.openminis.app.tools

import java.util.Locale

/**
 * Stable, deliberately conservative identity for a delegated task.
 *
 * This is not a summary and it is not a bag-of-words similarity score.  Words
 * which can change the requested operation (including negation, file names,
 * and action verbs) remain in the key.  In particular, tokenisation is
 * Unicode-aware: CJK text is content, not punctuation to be discarded.
 */
internal object SubagentTaskFingerprint {

    /**
     * Build an optional identity component for the execution configuration.
     * Callers can pass the result as [identityKey] to [of] / [same] and to the
     * registry.  Keeping the component labelled avoids collisions between,
     * for example, a role named "tools" and a tool-set named "role".
     */
    fun scopedIdentityKey(
        role: String = "",
        toolsHash: String = "",
        model: String = "",
        knowledge: String = "",
        resumeRunId: String = "",
    ): String = buildList {
        add("role" to role)
        add("tools" to toolsHash)
        add("model" to model)
        add("knowledge" to knowledge)
        add("resume" to resumeRunId)
    }.filter { (_, value) -> value.isNotBlank() }
        .joinToString("|") { (name, value) -> "$name=${canonicalIdentity(value)}" }

    /**
     * Return the task fingerprint, optionally scoped to an execution identity.
     * The default is source-compatible with the original one-argument API.
     */
    fun of(query: String, identityKey: String = ""): String {
        val task = taskFingerprint(query)
        // A query made only of whitespace has no safe identity.  Do not turn
        // it into a shared empty key; [same] handles this as non-duplicate.
        val base = if (task.isNotEmpty()) task else canonicalOriginal(query)
        val identity = canonicalIdentity(identityKey)
        return if (identity.isEmpty()) base else "$base|identity:$identity"
    }

    /**
     * True only when both the task and the optional execution identity match.
     * The two identity arguments are useful for registry comparisons where
     * the stored run and the new request carry different configuration keys.
     */
    fun same(
        a: String,
        b: String,
        identityKeyA: String = "",
        identityKeyB: String = identityKeyA,
    ): Boolean {
        val taskA = taskFingerprint(a)
        val taskB = taskFingerprint(b)
        // Empty task fingerprints fall back to the canonical source text, but
        // two genuinely blank requests are never treated as a duplicate.
        val fallbackA = if (taskA.isEmpty()) canonicalOriginal(a) else taskA
        val fallbackB = if (taskB.isEmpty()) canonicalOriginal(b) else taskB
        if (fallbackA.isEmpty() || fallbackB.isEmpty()) return false
        return fallbackA == fallbackB &&
            canonicalIdentity(identityKeyA) == canonicalIdentity(identityKeyB)
    }

    /** Canonical source text used when tokenisation has no content. */
    fun canonicalOriginal(query: String): String =
        query.trim().replace(WHITESPACE, " ")

    /** Keep all Unicode letters/numbers and path-ish punctuation as tokens. */
    private val TOKEN = Regex("""[\p{L}\p{N}_./:-]+""")
    private val WHITESPACE = Regex("\\s+")

    /**
     * Only remove unambiguous English request wrappers at the boundary.  We
     * intentionally do not remove generic words such as `do`, `need`, `to`,
     * `not`, or any Chinese token: those can change action or negation.
     */
    private fun taskFingerprint(query: String): String {
        var text = canonicalOriginal(query).lowercase(Locale.ROOT)
        repeat(2) {
            text = text.replace(
                Regex("""^(?:please|kindly|can you|could you|would you)(?:\s+|$)"""),
                "",
            ).trim()
            text = text.replace(
                Regex("""(?:\s+(?:again|for me|thanks|thank you|please))[.!?]*$"""),
                "",
            ).trim()
        }
        return TOKEN.findAll(text).joinToString(" ") { it.value }
    }

    private fun canonicalIdentity(value: String): String =
        value.trim().replace(WHITESPACE, " ").lowercase(Locale.ROOT)
}

package com.openminis.app.tools

/**
 * [T-agent-data-tools] Pure formatting for the usage summary tool — no
 * Android, no DB, JVM-testable.
 */
object AppDataFormat {

    data class UsageStat(
        val modelId: String,
        val inputTokens: Long,
        val outputTokens: Long,
        val cacheReadTokens: Long,
        val cacheCreationTokens: Long,
        val days: Int,
        val sessions: Int,
    )

    fun usageSummary(stats: List<UsageStat>, days: Int): String {
        if (stats.isEmpty()) return "[usage_summary | 0 usage records in range]"
        val totalIn = stats.sumOf { it.inputTokens + it.cacheReadTokens + it.cacheCreationTokens }
        val totalOut = stats.sumOf { it.outputTokens }
        val body = stats.sortedByDescending { it.inputTokens + it.outputTokens }.joinToString("\n") { s ->
            val total = s.inputTokens + s.cacheReadTokens + s.cacheCreationTokens
            "- ${s.modelId} | in=$total (cacheRead=${s.cacheReadTokens}, cacheWrite=${s.cacheCreationTokens}) | out=${s.outputTokens} | days=${s.days} | sessions=${s.sessions}"
        }
        val range = if (days <= 0) "all time" else "last ${days}d"
        return "[usage_summary | $range | ${stats.size} model(s) | total in=$totalIn out=$totalOut]\n$body"
    }
}

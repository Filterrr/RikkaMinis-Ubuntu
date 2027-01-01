package com.openminis.app.agent

import org.junit.Assert.assertArrayEquals
import org.junit.Test

/** Frozen pre-shared output contract, including hint/runtime/plan/error placement. */
class PromptContextCompatibilityTest {
    @Test fun assembledUtf8MatchesLegacyForNullEmptyUnicodeAndBothMemoryModes() {
        val values = listOf<String?>(null, "", "正文🐧 e\u0301\r\n\n\nRuntime context:\n|尾\t ")
        // Exhaust every combination of the seven migrated surfaces (3^7),
        // and exercise the hint's null/empty/threshold cases independently.
        repeat(2187) { combination ->
            var n = combination
            val v = List(7) { values[n % 3].also { n /= 3 } }
            for (memoryOn in listOf(false, true)) {
                val f = SystemPromptAssembler.Fragments(
                    project = v[0], skill = v[1], integration = v[2], mcp = v[3],
                    globalMemory = v[4], dailyMemory = v[5], rollup = v[6],
                    rollupSizeHint = values[combination % 3],
                    rollupBytes = listOf(49_999L, 50_000L, 50_001L)[(combination / 3) % 3],
                    planMode = values[(combination / 9) % 3],
                    recentErrors = values[(combination / 27) % 3],
                )
                val actual = SystemPromptAssembler.assemble("基\r\n", "日期", "UTC", "zh-🐧", 7, memoryOn, f)
                assertArrayEquals("combination=$combination memoryOn=$memoryOn", legacy(memoryOn, f).toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))
            }
        }
    }

    private fun legacy(memoryOn: Boolean, f: SystemPromptAssembler.Fragments): String = buildString {
        append("基\r\n")
        for (text in listOf(f.project, f.skill, f.integration, f.mcp)) {
            if (text != null) { append("\n\n"); append(text) }
        }
        if (memoryOn) {
            for (text in listOf(f.globalMemory, f.dailyMemory)) {
                if (text != null) { append("\n\n"); append(text) }
            }
            if (f.rollup != null) {
                append("\n\nMemory rollup (MEMORY-ROLLUP.md — stable rules distilled from daily logs):\n")
                append(f.rollup)
            }
            if (f.rollupSizeHint != null && f.rollupBytes >= 50_000L) {
                append("\n\nNote: Daily logs are large (")
                append(f.rollupSizeHint)
                append("). ")
                append("memory_rollup selects the largest eligible old log that has not been distilled yet; ")
                append("call it to surface stable rules without waiting for the calendar to advance. ")
                append("It is idempotent and leaves source logs unchanged.")
            }
        }
        append("\n\nRuntime context:\n")
        append("- Current date: 日期 (UTC)\n")
        append("- Device language: zh-🐧\n")
        append("- minis-model-use models available: 7")
        if (f.planMode != null) { append("\n\n"); append(f.planMode) }
        if (f.recentErrors != null) { append("\n\n"); append(f.recentErrors) }
    }
}

package com.openminis.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-prompt-assembler] JVM tests for the system prompt tail.
 *
 * These run with NO android.jar and NO Context: that is the whole point of
 * pulling the tail out of [SystemPromptBuilder]. The previous session's
 * throwaway smoke test lived in /tmp, caught a real bug (memory fragments
 * were appended whenever non-null, regardless of memoryOn), and then was
 * lost with the temp directory — the bug survived because the test did.
 *
 * The central contract under test:
 *   memoryOn=false ⇒ NOTHING memory-shaped reaches the prompt.
 */
class SystemPromptAssemblerTest {

    private val base = "BASE"

    private fun assemble(
        memoryOn: Boolean = true,
        fragments: SystemPromptAssembler.Fragments = SystemPromptAssembler.Fragments(),
        modelUseCount: Int = 3,
    ) = SystemPromptAssembler.assemble(
        base = base,
        date = "2026-12-08",
        timeZoneId = "Asia/Shanghai",
        deviceLanguage = "zh-Hans-CN",
        modelUseCount = modelUseCount,
        memoryOn = memoryOn,
        fragments = fragments,
    )

    private fun allFragments() = SystemPromptAssembler.Fragments(
        skill = "[SKILL_FRAGMENT]",
        integration = "[INTEGRATION_FRAGMENT]",
        mcp = "[MCP_FRAGMENT]",
        globalMemory = "[GLOBAL_MEMORY_FRAGMENT]",
        dailyMemory = "[DAILY_MEMORY_FRAGMENT]",
        rollupSizeHint = "120 KB",
        rollupBytes = 120_000L,
        rollup = "[ROLLUP_FRAGMENT]",
        recentErrors = "[ERRORS_FRAGMENT]",
    )

    // ─── Memory gate ──────────────────────────────────────────────────────

    @Test
    fun `memory off drops every memory fragment even when caller passes them`() {
        // This is the exact regression the /tmp smoke test caught: the
        // production caller nulls these out, but the builder must not
        // depend on that. Pass them all in ON PURPOSE.
        val prompt = assemble(memoryOn = false, fragments = allFragments())

        assertFalse(prompt.contains("[GLOBAL_MEMORY_FRAGMENT]"))
        assertFalse(prompt.contains("[DAILY_MEMORY_FRAGMENT]"))
        assertFalse(prompt.contains("[ROLLUP_FRAGMENT]"))
        assertFalse(prompt.contains("Memory rollup (MEMORY-ROLLUP.md"))
        // The size nudge must go too — it tells the model to call a tool
        // that is not in its tool list when memory is off.
        assertFalse(prompt.contains("Note: Daily logs are large"))
        assertFalse(prompt.contains("120 KB"))
    }

    @Test
    fun `memory off keeps the non-memory fragments`() {
        val prompt = assemble(memoryOn = false, fragments = allFragments())

        assertTrue(prompt.contains("[SKILL_FRAGMENT]"))
        assertTrue(prompt.contains("[INTEGRATION_FRAGMENT]"))
        assertTrue(prompt.contains("[MCP_FRAGMENT]"))
        assertTrue(prompt.contains("[ERRORS_FRAGMENT]"))
    }

    @Test
    fun `memory on keeps every memory fragment`() {
        val prompt = assemble(memoryOn = true, fragments = allFragments())

        assertTrue(prompt.contains("[GLOBAL_MEMORY_FRAGMENT]"))
        assertTrue(prompt.contains("[DAILY_MEMORY_FRAGMENT]"))
        assertTrue(prompt.contains("Memory rollup (MEMORY-ROLLUP.md"))
        assertTrue(prompt.contains("[ROLLUP_FRAGMENT]"))
        assertTrue(prompt.contains("Note: Daily logs are large (120 KB)"))
    }

    // ─── Rollup size nudge ────────────────────────────────────────────────

    @Test
    fun `rollup hint suppressed below threshold`() {
        val prompt = assemble(
            fragments = SystemPromptAssembler.Fragments(
                rollupSizeHint = "10 KB",
                rollupBytes = 10_000L,
            ),
        )
        assertFalse(prompt.contains("Note: Daily logs are large"))
    }

    @Test
    fun `rollup hint appears at threshold exactly`() {
        val prompt = assemble(
            fragments = SystemPromptAssembler.Fragments(
                rollupSizeHint = "50 KB",
                rollupBytes = SystemPromptAssembler.ROLLUP_HINT_THRESHOLD_BYTES,
            ),
        )
        assertTrue(prompt.contains("Note: Daily logs are large (50 KB)"))
    }

    @Test
    fun `rollup hint suppressed when size known but hint text missing`() {
        val prompt = assemble(
            fragments = SystemPromptAssembler.Fragments(
                rollupSizeHint = null,
                rollupBytes = 999_999L,
            ),
        )
        assertFalse(prompt.contains("Note: Daily logs are large"))
    }

    // ─── Ordering / byte-stability ────────────────────────────────────────

    @Test
    fun `fragment order is skill integration mcp memory rollup errors`() {
        val prompt = assemble(fragments = allFragments())

        val order = listOf(
            "[SKILL_FRAGMENT]",
            "[INTEGRATION_FRAGMENT]",
            "[MCP_FRAGMENT]",
            "[GLOBAL_MEMORY_FRAGMENT]",
            "[DAILY_MEMORY_FRAGMENT]",
            "[ROLLUP_FRAGMENT]",
            "Runtime context:",
            "[ERRORS_FRAGMENT]",
        )
        val positions = order.map { prompt.indexOf(it) }
        positions.forEach { assertTrue("missing marker at index $it", it >= 0) }
        assertEquals("fragment order changed", positions.sorted(), positions)
    }

    @Test
    fun `runtime context is last content before recent errors`() {
        val prompt = assemble(
            fragments = SystemPromptAssembler.Fragments(recentErrors = "[ERRORS_FRAGMENT]"),
        )
        assertTrue(
            prompt.endsWith(
                "Runtime context:\n" +
                    "- Current date: 2026-12-08 (Asia/Shanghai)\n" +
                    "- Device language: zh-Hans-CN\n" +
                    "- minis-model-use models available: 3\n\n" +
                    "[ERRORS_FRAGMENT]",
            ),
        )
    }

    @Test
    fun `no fragments means base plus runtime context only`() {
        val prompt = assemble(fragments = SystemPromptAssembler.Fragments())
        assertEquals(
            "BASE\n\nRuntime context:\n" +
                "- Current date: 2026-12-08 (Asia/Shanghai)\n" +
                "- Device language: zh-Hans-CN\n" +
                "- minis-model-use models available: 3",
            prompt,
        )
    }

    @Test
    fun `empty string fragments are treated as present`() {
        // A caller that passes "" instead of null gets the separator. That
        // is documented behaviour: null is the only "absent" value, so the
        // distinct case is pinned rather than left ambiguous.
        val prompt = assemble(
            fragments = SystemPromptAssembler.Fragments(skill = ""),
        )
        assertTrue(prompt.startsWith("BASE\n\n\n\nRuntime context:"))
    }

    @Test
    fun `assembler output is deterministic`() {
        val a = assemble(fragments = allFragments())
        val b = assemble(fragments = allFragments())
        assertEquals(a, b)
    }

    @Test
    fun `date timezone language and model count land verbatim`() {
        val prompt = SystemPromptAssembler.assemble(
            base = "X",
            date = "1999-01-31",
            timeZoneId = "UTC",
            deviceLanguage = "en-US",
            modelUseCount = 0,
            memoryOn = true,
        )
        assertTrue(prompt.contains("- Current date: 1999-01-31 (UTC)"))
        assertTrue(prompt.contains("- Device language: en-US"))
        assertTrue(prompt.contains("- minis-model-use models available: 0"))
    }
}

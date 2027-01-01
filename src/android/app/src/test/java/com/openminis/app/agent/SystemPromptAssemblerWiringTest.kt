package com.openminis.app.agent

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-prompt-assembler] Source-grep drift guard for the extracted prompt
 * tail. The runtime decision lives in [SystemPromptAssembler] and is
 * covered by [SystemPromptAssemblerTest]; this guard pins the WIRING so
 * a future edit cannot quietly reintroduce the two bugs the extraction
 * fixed:
 *
 *   1. `SystemPromptBuilder.build()` must delegate to the assembler
 *      instead of growing its own `buildString { append(fragment) }` tail
 *      again (which is how the memory gate got lost the first time).
 *   2. The assembler must keep the `if (memoryOn)` gate around the memory
 *      fragments. Removing it leaves the test red, but a reviewer reading
 *      only the diff should also see the guard scream.
 *
 * These are cheap string checks on purpose: they fail loudly and never
 * flake.
 */
class SystemPromptAssemblerWiringTest {

    private fun builder(): String =
        ProductionSources.read("agent/SystemPromptBuilder.kt")

    private fun assembler(): String =
        ProductionSources.read("agent/SystemPromptAssembler.kt")

    @Test
    fun `builder delegates to the assembler`() {
        val src = builder()
        assertTrue(
            "SystemPromptBuilder.build must call SystemPromptAssembler.assemble",
            src.contains("SystemPromptAssembler.assemble("),
        )
        assertTrue(
            "builder must forward every fragment via Fragments(...)",
            src.contains("SystemPromptAssembler.Fragments("),
        )
    }

    @Test
    fun `builder no longer hand-rolls the fragment tail`() {
        val src = builder()
        // The old tail appended fragments directly. If one of these
        // reappears in the builder, the delegate line and the inline
        // append have both survived and the prompt may duplicate blocks.
        assertFalse(
            "SystemPromptBuilder must not append the rollup block itself",
            src.contains("Memory rollup (MEMORY-ROLLUP.md"),
        )
        assertFalse(
            "SystemPromptBuilder must not append the daily-log size nudge itself",
            src.contains("Note: Daily logs are large"),
        )
    }

    @Test
    fun `assembler keeps the memory gate`() {
        val src = assembler()
        assertTrue("assembler must delegate to canonical shared core", src.contains("import com.openminis.core.PromptContext"))
        assertTrue("assembler must pass the memory gate to shared core", src.contains("PromptContext.append(base, memoryOn, listOf("))
        val compact = src.replace(Regex("\\s+"), "")
        for (name in listOf("globalMemory", "dailyMemory")) {
            assertTrue("$name must be gated by shared core", compact.contains("Fragment(fragments.$name,memory=true)"))
        }
        assertTrue("rollup must be gated by shared core", compact.contains("Fragment(fragments.rollup,memory=true,prefix="))
        assertTrue(
            "SystemPromptAssembler must still gate the rollup size hint on memoryOn",
            src.contains("if (memoryOn) fragments else Fragments()"),
        )
    }

    @Test
    fun `assembler keeps the memory-shaped markers`() {
        val src = assembler()
        assertTrue(src.contains("Memory rollup (MEMORY-ROLLUP.md"))
        assertTrue(src.contains("ROLLUP_HINT_THRESHOLD_BYTES"))
    }

    @Test
    fun `assembler has no android imports`() {
        val src = assembler()
        assertFalse(
            "SystemPromptAssembler must stay JVM-pure so its tests need no android.jar",
            src.contains("import android."),
        )
    }
}

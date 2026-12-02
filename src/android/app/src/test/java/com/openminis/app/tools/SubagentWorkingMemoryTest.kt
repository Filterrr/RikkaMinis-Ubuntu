package com.openminis.app.tools

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch3-working-memory] A context trim must not make the model re-derive
 * what it already found. Everything in the block is a QUOTE of the
 * transcript — these tests pin that the extraction is faithful, bounded and
 * actually reaches the trimmed task message.
 */
class SubagentWorkingMemoryTest {

    private fun assistant(text: String, vararg parts: AgentContentPart) =
        LLMMessage(
            role = LLMMessage.Role.ASSISTANT,
            content = text,
            contentParts = parts.toList(),
        )

    private fun toolResult(content: String, isError: Boolean = false) =
        AgentContentPart.ToolResult(
            id = "t", name = "shell_execute", content = content, isError = isError,
        )

    @Test
    fun `facts are quoted from assistant text, newest first`() {
        val notes = SubagentWorkingMemory.extract(
            listOf(
                assistant("The API base URL is https://example.com/v1 and it needs a token."),
                assistant("The build uses Gradle and the module is src/android/app."),
            ),
        )
        assertTrue(notes.facts.any { it.contains("API base URL") })
        assertTrue(notes.facts.any { it.contains("Gradle") })
    }

    @Test
    fun `failed tool calls become failed routes`() {
        val notes = SubagentWorkingMemory.extract(
            listOf(
                LLMMessage(
                    role = LLMMessage.Role.USER,
                    content = "Result of shell_execute (t):\nNo such file: config.yaml",
                    contentParts = listOf(toolResult("No such file: config.yaml", isError = true)),
                ),
            ),
        )
        assertEquals(1, notes.failedRoutes.size)
        assertTrue(notes.failedRoutes.first().contains("shell_execute"))
        assertTrue(notes.failedRoutes.first().contains("No such file"))
    }

    @Test
    fun `anchors come from registered artifacts and transcript paths`() {
        val notes = SubagentWorkingMemory.extract(
            listOf(
                assistant("Wrote /var/minis/workspace/subagents/r1/report.md with the findings."),
            ),
            artifacts = listOf("/var/minis/workspace/subagents/r1/data.csv"),
        )
        assertTrue(notes.anchors.first().endsWith("data.csv"))
        assertTrue(notes.anchors.any { it.endsWith("report.md") })
    }

    @Test
    fun `a task-plan is preserved verbatim`() {
        val notes = SubagentWorkingMemory.extract(
            listOf(assistant("<task-plan>\n1. read docs\n2. write report\n</task-plan>")),
        )
        assertTrue(notes.plan!!.contains("read docs"))
    }

    @Test
    fun `open items are recognized`() {
        val notes = SubagentWorkingMemory.extract(
            listOf(assistant("TODO: verify the second source before writing the summary.")),
        )
        assertTrue(notes.openItems.any { it.contains("TODO") })
    }

    @Test
    fun `nothing durable renders nothing`() {
        val notes = SubagentWorkingMemory.extract(listOf(assistant("ok")))
        assertTrue(notes.isEmpty)
        assertEquals("", SubagentWorkingMemory.render(notes))
    }

    @Test
    fun `render is bounded and labelled`() {
        val notes = SubagentWorkingMemory.Notes(
            facts = (1..20).map { "fact $it " + "x".repeat(300) },
            failedRoutes = listOf("shell: command not found"),
            anchors = listOf("/var/minis/a"),
            plan = "plan",
            openItems = listOf("TODO: finish"),
        )
        val rendered = SubagentWorkingMemory.render(notes)
        assertTrue(rendered.startsWith(SubagentWorkingMemory.HEADER))
        assertTrue(rendered.contains("failed routes"))
        assertTrue(rendered.contains("open items"))
        // Lines are clipped, so a pathological line cannot blow the budget.
        assertFalse(rendered.contains("x".repeat(300)))
    }

    // ── integration with the trim ───────────────────────────────────────

    private fun task() = LLMMessage(LLMMessage.Role.USER, "TASK " .repeat(20))

    private fun round(text: String, payload: String = "x".repeat(1500)): List<LLMMessage> = listOf(
        assistant(text),
        LLMMessage(
            role = LLMMessage.Role.USER,
            content = "Result of shell_execute (t):\n$payload",
            contentParts = listOf(toolResult(payload)),
        ),
    )

    @Test
    fun `trim injects the working memory into the task message`() {
        val history = listOf(task()) +
            round("Confirmed: the config lives at /var/minis/workspace/subagents/r1/app.conf") +
            round("The report needs section 3 before it is complete.") +
            (1..4).flatMap { round("working", "y".repeat(1500)) }
        val result = SubagentHistoryBudget.trim(
            history = history,
            contextWindowTokens = 1_500,
            keepRecentTurns = 2,
            artifacts = listOf("/var/minis/workspace/subagents/r1/report.md"),
            memoryPath = "/var/minis/workspace/subagents/r1/working-memory.md",
        )
        assertTrue("fixture must exceed the window", result.didTrim)
        val taskText = result.messages.first().content
        assertTrue(taskText.contains(SubagentWorkingMemory.HEADER))
        assertTrue(taskText.contains("working-memory.md"))
        assertTrue(result.workingMemory.isNotBlank())
        assertTrue(result.workingMemory.contains("/var/minis/workspace/subagents/r1/app.conf"))
    }

    @Test
    fun `a second trim replaces the old block instead of stacking it`() {
        val history = listOf(task()) +
            round("First finding: the module is src/android/app.") +
            (1..4).flatMap { round("working", "y".repeat(1500)) }
        val first = SubagentHistoryBudget.trim(history, 1_500, keepRecentTurns = 2)
        assertTrue(first.didTrim)

        // Simulate more rounds arriving after the first trim, then a second.
        val grown = first.messages + (1..4).flatMap { round("Second finding: tests live in src/test.") }
        val second = SubagentHistoryBudget.trim(grown, 1_500, keepRecentTurns = 2)
        assertTrue(second.didTrim)
        val text = second.messages.first().content
        assertEquals(
            "the marker must appear exactly once",
            1,
            Regex(Regex.escape(SubagentWorkingMemory.HEADER)).findAll(text).count(),
        )
    }
}

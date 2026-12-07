package com.openminis.app.tools

import org.junit.Assert.*
import org.junit.Test

class SubagentRunExportTest {
    private val labels = SubagentRunExport.Labels(
        "Snapshot", "Task", "Runtime status", "Result", "No result", "Live snapshot — not final",
        "Recorded artifacts", "Journal", "Error", "Model", "Tokens", "unknown",
    )
    private fun run() = SubagentRunRegistry.Run(
        id = "a-1", blockId = "b", skillId = "general", skillName = "General Sub Agent",
        query = "Read the repo", title = "Review", status = SubagentRunRegistry.RunStatus.SUCCESS,
        resultText = "The result", thinkingText = "PRIVATE_REASONING", modelLabel = "Model X",
        steps = listOf(SubagentRunRegistry.Step(
            id = "tool1", turn = 1, toolName = "shell_execute", toolTitle = "Read files",
            output = "RAW_TOOL_SECRET",
        )),
    )

    @Test fun `exports result without reasoning or raw tool logs`() {
        val text = SubagentRunExport.markdown(run(), labels, "Completed")
        assertTrue(text.contains("The result"))
        assertTrue(text.contains("Runtime status: Completed"))
        assertTrue(text.contains("Model: Model X"))
        assertFalse(text.contains("PRIVATE_REASONING"))
        assertFalse(text.contains("RAW_TOOL_SECRET"))
    }

    @Test fun `active snapshot cannot claim final completion`() {
        val text = SubagentRunExport.markdown(run().copy(status = SubagentRunRegistry.RunStatus.QUEUED), labels, "Queued")
        assertTrue(text.contains(labels.activeSnapshot))
        assertTrue(text.contains("Runtime status: Queued"))
    }

    @Test fun `empty failed result retains interruption and journal`() {
        val text = SubagentRunExport.markdown(run().copy(
            status = SubagentRunRegistry.RunStatus.FAILED, resultText = "",
            error = "Connection lost", journalPath = "/workspace/log.md",
        ), labels, "Failed")
        assertTrue(text.contains("No result"))
        assertTrue(text.contains("Connection lost"))
        assertTrue(text.contains("/workspace/log.md"))
    }

    @Test fun `unknown usage is not misrepresented as free`() {
        val text = SubagentRunExport.markdown(run(), labels, "Completed")
        assertTrue(text.contains("Tokens: unknown → unknown"))
        val partial = SubagentRunExport.markdown(run().copy(tokensIn = 7), labels, "Completed")
        assertTrue(partial.contains("Tokens: 7 → unknown"))
    }

    @Test fun `artifact list preserves only recorded paths and deduplicates`() {
        val text = SubagentRunExport.markdown(run().copy(artifacts = listOf("/w/a.csv", "/w/a.csv")), labels, "Completed")
        assertEquals(1, Regex(Regex.escape("/w/a.csv")).findAll(text).count())
        assertTrue(text.contains(labels.artifacts))
    }

    @Test fun `task markdown cannot escape the code fence`() {
        val text = SubagentRunExport.markdown(run().copy(query = "```\n# Embedded title\n```"), labels, "Completed")
        assertTrue(text.contains("````\n```\n# Embedded title\n```\n````"))
    }

    @Test fun `file names never contain traversal or control characters`() {
        assertEquals("subagent-run.md", SubagentRunExport.fileName("../../中文\n"))
        assertEquals("subagent-a_1-2.md", SubagentRunExport.fileName("a_1-2"))
        assertEquals(64 + "subagent-.md".length, SubagentRunExport.fileName("x".repeat(100)).length)
    }
}

package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch1] MCP 门禁只看第一个调用的洞：
 * `call allowed && call evil` 曾经过闸后把第二个 server 也跑了。
 * attemptsInCommand 必须枚举全部调用，且解析不了的结构保守拒绝。
 */
class SubagentMcpScopeMultiTest {

    @Test
    fun `every chained invocation is enumerated`() {
        val attempts = SubagentMcpScope.attemptsInCommand(
            "minis-mcp-cli call allowed x && minis-mcp-cli call evil y",
        )
        assertEquals(2, attempts.size)
        assertEquals("allowed", (attempts[0] as SubagentMcpScope.Attempt.Server).server)
        assertEquals("evil", (attempts[1] as SubagentMcpScope.Attempt.Server).server)
    }

    @Test
    fun `first-allowed second-forbidden verb is still surfaced`() {
        val attempts = SubagentMcpScope.attemptsInCommand(
            "minis-mcp-cli call allowed x; minis-mcp-cli add --name rogue",
        )
        assertTrue(attempts.any { it is SubagentMcpScope.Attempt.Forbidden })
    }

    @Test
    fun `pipe and newline chains are all seen`() {
        val attempts = SubagentMcpScope.attemptsInCommand(
            "minis-mcp-cli call a x | tee log\nminis-mcp-cli call b y",
        )
        assertEquals(2, attempts.size)
    }

    @Test
    fun `command substitution containing the binary is refused`() {
        val attempts = SubagentMcpScope.attemptsInCommand(
            "echo \$(minis-mcp-cli call evil x)",
        )
        assertTrue(attempts.isNotEmpty())
        assertTrue(attempts.all { it is SubagentMcpScope.Attempt.Forbidden })
    }

    @Test
    fun `backtick substitution is refused too`() {
        val attempts = SubagentMcpScope.attemptsInCommand(
            "echo `minis-mcp-cli call evil x`",
        )
        assertTrue(attempts.all { it is SubagentMcpScope.Attempt.Forbidden })
        assertTrue(attempts.isNotEmpty())
    }

    @Test
    fun `plain single invocation keeps legacy behaviour`() {
        val attempts = SubagentMcpScope.attemptsInCommand("minis-mcp-cli call ok tool")
        assertEquals(1, attempts.size)
        assertEquals("ok", (attempts.single() as SubagentMcpScope.Attempt.Server).server)
        assertEquals(
            "ok",
            SubagentMcpScope.serverInCommand("minis-mcp-cli call ok tool"),
        )
    }

    @Test
    fun `no mcp means no attempts`() {
        assertTrue(SubagentMcpScope.attemptsInCommand("ls -la /tmp").isEmpty())
    }

    @Test
    fun `safe list verb does not mask a later forbidden call`() {
        val attempts = SubagentMcpScope.attemptsInCommand(
            "minis-mcp-cli list && minis-mcp-cli call evil x",
        )
        // `list` yields no attempt; the evil call must still be judged.
        assertEquals(1, attempts.size)
        assertEquals("evil", (attempts.single() as SubagentMcpScope.Attempt.Server).server)
    }
}
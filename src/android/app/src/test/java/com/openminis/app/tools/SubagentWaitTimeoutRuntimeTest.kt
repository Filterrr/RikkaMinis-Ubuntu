package com.openminis.app.tools

import com.openminis.app.ProductionSources
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class SubagentWaitTimeoutRuntimeTest {
    @Test fun `seconds conversion keeps both defaults in milliseconds`() {
        for (default in listOf(SubagentOrchestration.DEFAULT_JOIN_TIMEOUT_MS, SubagentOrchestration.DEFAULT_WAIT_ANY_TIMEOUT_MS)) {
            assertEquals(default, SubagentOrchestration.timeoutMillis(JSONObject("{}").optLong("timeout_sec", 0L), default))
            assertEquals(default, SubagentOrchestration.timeoutMillis(0, default))
            assertEquals(default, SubagentOrchestration.timeoutMillis(-1, default))
            assertEquals(default, SubagentOrchestration.timeoutMillis(Long.MIN_VALUE, default))
            assertEquals(42_000L, SubagentOrchestration.timeoutMillis(42, default))
            assertEquals(7_200_000L, SubagentOrchestration.timeoutMillis(Long.MAX_VALUE, default))
            assertEquals(7_200_000L, SubagentOrchestration.timeoutMillis(7201, default))
            assertEquals(7_200_000L, SubagentOrchestration.timeoutMillis(7200, default))
        }
        assertEquals(600_000L, SubagentOrchestration.DEFAULT_JOIN_TIMEOUT_MS)
        assertEquals(300_000L, SubagentOrchestration.DEFAULT_WAIT_ANY_TIMEOUT_MS)
    }

    @Test fun `deadline addition and remaining subtraction saturate rather than wrapping`() {
        assertEquals(Long.MAX_VALUE, SubagentOrchestration.deadlineMillis(100, Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, SubagentOrchestration.deadlineMillis(Long.MAX_VALUE - 10, 20))
        assertEquals(100L, SubagentOrchestration.deadlineMillis(100, -20))
        assertEquals(130L, SubagentOrchestration.deadlineMillis(100, 30))
        assertEquals(0L, SubagentOrchestration.remainingMillis(100, 110))
        assertEquals(Long.MAX_VALUE, SubagentOrchestration.remainingMillis(Long.MAX_VALUE, -10))
    }

    @Test fun `huge direct timeout does not instantly time out completed jobs`() = runBlocking {
        val job = SubagentOrchestration.SubagentJob("done", "skill", "skill", true)
        job.deferred.complete(SubagentOrchestration.JobOutcome("done", true, "done", "skill"))
        assertTrue(SubagentOrchestration.joinAll(listOf(job), Long.MAX_VALUE).single().success)
        assertEquals("done", SubagentOrchestration.waitAny(listOf(job), Long.MAX_VALUE, true)?.runId)
    }

    @Test fun `runner routes both tool defaults through seconds parser`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        for (name in listOf("JOIN", "WAIT_ANY")) {
            assertTrue(runner.contains("SubagentOrchestration.timeoutMillis(\n                    args.optLong(\"timeout_sec\", 0L),\n                    SubagentOrchestration.DEFAULT_${name}_TIMEOUT_MS,"))
        }
        assertFalse(runner.contains("_TIMEOUT_MS) * 1000L"))
    }
}

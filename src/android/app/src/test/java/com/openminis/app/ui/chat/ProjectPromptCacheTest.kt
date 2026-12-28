package com.openminis.app.ui.chat

import com.openminis.app.ProductionSources
import org.junit.Assert.*
import org.junit.Test

class ProjectPromptCacheTest {
    @Test fun `same run switches from A to B and unbinds without old context`() {
        val cache = ProjectPromptCache()
        val seen = mutableListOf<String?>()
        for (fragment in listOf("# Project A\n/var/minis/projects/A", "# Project B\n/var/minis/projects/B", null)) {
            seen += cache.current(fragment) { "stable head" + (fragment?.let { "\n$it" } ?: "") }
        }
        assertTrue(seen[0]!!.contains("projects/A"))
        assertTrue(seen[1]!!.contains("projects/B"))
        assertFalse(seen[1]!!.contains("projects/A"))
        assertEquals("stable head", seen[2])
    }

    @Test fun `unchanged fragment uses a byte stable prompt including null key`() {
        val cache = ProjectPromptCache()
        var builds = 0
        repeat(3) { assertNull(cache.current(null) { builds++; null }) }
        assertEquals(1, builds)
        val first = cache.current("B") { builds++; "B-$builds" }
        assertSame(first, cache.current("B") { error("must not rebuild unchanged project") })
        assertEquals(2, builds)
    }

    @Test fun `failed rebuild does not publish new key or return stale prompt`() {
        val cache = ProjectPromptCache()
        assertEquals("A", cache.current("a") { "A" })
        try {
            cache.current("b") { error("cannot build B") }
            fail("must propagate build failure")
        } catch (_: IllegalStateException) { }
        assertEquals("B", cache.current("b") { "B" })
        assertEquals("A2", cache.current("a") { "A2" })
    }

    @Test fun `memory or plan switch rebuilds even when project has not changed`() {
        val cache = ProjectPromptCache()
        assertEquals("memory", cache.current("A", true, false) { "memory" })
        assertEquals("no memory", cache.current("A", false, false) { "no memory" })
        assertEquals("plan", cache.current("A", false, true) { "plan" })
        assertEquals("plan", cache.current("A", false, true) { error("same key") })
    }

    @Test fun `same fragment after A B A still drops old memory`() {
        val cache = ProjectPromptCache()
        assertEquals("old", cache.current(null, epoch = 1) { "old" })
        assertEquals("new", cache.current(null, epoch = 3) { "new" })
    }

    @Test fun `loop refreshes current project before every provider attempt`() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val start = vm.indexOf("private suspend fun runAgentLoop(")
        val end = vm.indexOf("private fun finalizeAtRunLimit(", start)
        val loop = vm.substring(start, end)
        val signature = loop.substringBefore(") {")
        assertFalse("callers cannot freeze an old prompt", "systemPrompt:" in signature)
        assertTrue("per-run cache must be used", "ProjectPromptCache()" in loop)
        val request = loop.indexOf("streamChatTurnOffloaded(")
        val await = loop.lastIndexOf("awaitProjectContext()", request)
        val cached = loop.lastIndexOf("projectPromptCache.current(projectFragment, memoryOn, planMode, requestScope.bindingRevision)", request)
        assertTrue("must await refreshed context before reading cache", await >= 0 && cached > await && cached < request)
        assertTrue("builder uses the exact cache-key snapshot", "buildSystemPrompt(projectFragment, memoryOn, planMode, requestScope)" in loop)
        assertTrue("request must send refreshed prompt", "systemPrompt = requestSystemPrompt" in loop)
    }

    @Test fun `binding awaits context and tests real persistence instead of draft route`() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val start = vm.indexOf("private suspend fun executeProjectBindToolImpl(")
        val end = vm.indexOf("private suspend fun executeModelListTool(", start)
        val bind = vm.substring(start, end)
        assertTrue("promoted draft routes must hit database binding", "if (realSessionId.isEmpty())" in bind)
        assertFalse("isDraft stays true after promotion", "if (isDraft)" in bind)
        assertTrue("tool must await project refresh", "refreshProjectContext(targetId).await()" in bind)
        assertTrue("persisted sessions must really update DB", "store.bindSession(activeSessionId, targetId)" in bind)
    }
}

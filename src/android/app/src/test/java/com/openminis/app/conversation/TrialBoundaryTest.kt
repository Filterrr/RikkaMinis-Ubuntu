package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import com.openminis.app.data.repository.MemoryRepository
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** V31 counterexamples. The project and its legacy untimestamped file are disposable. */
class TrialBoundaryTest {
    private val scope = TurnScope("session", "AX91", 13)
    private val base = RankingPolicy.BASELINE

    @Test fun oneLineLegacyBindingIsVisibleEvenWithoutTimestamp() = runBlocking {
        val root = Files.createTempDirectory("trial-binding").toFile()
        try {
            val input = ProjectInput(scope, 1, "我说的设计思路是指原始方案", false, true, false, false)
            fun repository() = ProjectMemorySpace.access(root, "AX91") { MemoryRepository(it) }
            File(repository().memoryDirectory(), "2026-01-01.md").writeText("原始方案 ZX71 是蓝色。")
            val view = repository().listMemoryRecords().single()
            val binding = RecordBinding("AX91", view.record.id, view.record.scope, view.record.fingerprint, input.text)
            val auto = repository().loadTaskDailyMemoryFragment("设计思路",
                resolution = ProjectMemoryResolution.Bound(binding))!!
            assertTrue(auto.startsWith("Bound memory (") && auto.lines().size == 2 && auto.endsWith(view.original))
            assertTrue("project=AX91;" in auto)
            fun hit(marker: String): Boolean {
                val meter = ProjectTrial { 90L }
                assertTrue(meter.arm(scope, 1, base, false, marker))
                val t = meter.submit(scope, 90, 0)!!
                meter.bind(t, scope, scope, false, "row")
                meter.request(t, scope, "row", 0, base, auto)
                meter.finish(t, scope, 0, false)
                return meter.state.value!!.hit
            }
            assertFalse("header must not count", hit("AX91"))
            assertTrue("first line of an actual bound record must count", hit("ZX71"))
        } finally { root.deleteRecursively() }
    }

    @Test fun preflightAndBothPickersCloseTheOriginalObservationBeforeResubmission() {
        val ui = ProductionSources.read("ui/chat/ChatScreen.kt").substringAfter("val sendNow:")
        val dialog = ProductionSources.read("ui/chat/ProjectActionDialogs.kt")
        val guard = ui.substringAfter("if (viewModel.clarifyBeforeSend(rawText))").substringBefore("return@handler")
        assertTrue("a local question must not leave a ticket armed for the next answer", "localTrial(" in guard)
        val pick = dialog.substringAfter("if (option != null)").substringBefore("else if (menu == null")
        assertTrue("topic picker", "localTrial(" in pick)
        val plan = dialog.substringAfter("result.selected() == null ->").substringBefore("else -> sendNow")
        assertTrue("plan picker", "localTrial(" in plan)
    }
}

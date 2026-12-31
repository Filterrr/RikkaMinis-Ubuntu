package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

/** Source drift guards only: not a Compose/device or live-DB integration test. */
class ProjectPreferenceWiringTest {
    @Test fun allChoicesHaveExplicitLocalizedUiLabelsAndTaskScopes() {
        val ui = ProductionSources.read("ui/chat/ProjectLessonLabels.kt")
        val labelBlock = ui.substringAfter("private fun ReplyChoice.label() = when (this) {").substringBefore("\n}")
        val entries = Regex("ReplyChoice\\.([A-Z_]+) -> R\\.string\\.([a-z_]+)")
            .findAll(labelBlock).associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(ReplyChoice.entries.map { it.name }.toSet(), entries.keys)
        val main = ProductionSources.mainRoot()!!
        val res = main.parentFile.parentFile.parentFile.parentFile.resolve("res")
        fun resources(locale: String): Map<String, String> {
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File(res, "$locale/strings.xml"))
            val nodes = document.getElementsByTagName("string")
            return (0 until nodes.length).associate { index ->
                val item = nodes.item(index)
                item.attributes.getNamedItem("name").nodeValue to item.textContent
            }
        }
        for (locale in listOf("values", "values-zh")) {
            val strings = resources(locale)
            val steps = Regex("AnalysisStep\\.([A-Z_]+) -> R\\.string\\.([a-z_]+)").findAll(ui)
                .associate { it.groupValues[1] to it.groupValues[2] }
            assertEquals(AnalysisStep.entries.map { it.name }.toSet(), steps.keys)
            for (key in steps.values + listOf("analysis_order", "analysis_source_count", "learn_order", "learn_order_send", "learn_order_count", "learn_order_example"))
                assertFalse("$locale/$key", strings[key].isNullOrBlank())
            for (key in entries.values) assertFalse("$locale/$key", strings[key].isNullOrBlank())
            for (choice in listOf(ReplyChoice.YESTERDAY_REVIEW, ReplyChoice.LATEST_REVIEW,
                ReplyChoice.PRIMARY_SOURCES, ReplyChoice.REQUIREMENTS_FIRST)) {
                val label = strings.getValue(entries.getValue(choice.name))
                assertTrue(label, if (locale == "values-zh") "仅" in label else "only:" in label)
            }
        }
    }

    @Test fun dialogShowsExactCandidateReplacementAndEachSavedValueBeforeApply() {
        val src = ProductionSources.read("ui/chat/ProjectActionDialogs.kt")
        assertTrue(src.contains("R.string.reply_ask, proposal.choice.displayLabel()"))
        assertTrue(src.contains("R.string.reply_replace, old.displayLabel()"))
        assertTrue(src.contains("Text(value.displayLabel())"))
        val labels = ProductionSources.read("ui/chat/ProjectLessonLabels.kt")
        assertTrue(labels.contains("is ReplyChoice -> stringResource(label())"))
        assertTrue(labels.contains("is AnalysisOrder -> stringResource(R.string.analysis_order, localizedSteps"))
        assertTrue(src.contains("onClick = { apply(null) }"))
        assertTrue(src.contains("onClick = { apply(key) }"))
        assertTrue(src.contains("pending is ProjectDialog.Preferences) actions.dismiss(pending)"))
        assertTrue(src.contains("actions.apply(pending, key)"))
    }

    @Test fun viewModelKeepsBothMemoryGatesBindingAndArchiveChecks() {
        val src = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val active = src.substringAfter("private suspend fun activeReplyProject(")
            .substringBefore("// Re-read at each request")
        for (token in listOf("scope.projectId ?: return null", "!memoryEnabled.value", "row.projectId != id",
            "row.memoryEnabled == 0", "row.isChild", "!project.isArchived", "project.memoryOn", "scope == turnScope()"))
            assertTrue(token, active.contains(token))
        val defaults = src.substringAfter("private suspend fun projectDefaults(")
            .substringBefore("// Main-thread draft state")
        assertTrue(defaults.contains("activeReplyProject(scope, draft = false) == null"))
        assertTrue(defaults.contains("ProjectReplies.read(root, id)"))
        assertTrue(src.contains("val hints = defaults.takeIf { memoryOn }"))
        assertTrue(src.contains("(memoryOn && !memoryAllowed(requestScope))"))
        assertTrue(src.contains("committed?.forRequest(history, requestScope, hints?.replies"))
    }

    @Test fun businessStorageAndTaskHintsCannotDispatchToolsOrWriteOtherMemoryStores() {
        val src = ProductionSources.read("conversation/ProjectReplies.kt")
        for (token in listOf("MemoryRepository", "ProjectLessons", "ProjectRanking", "executeTool", "streamChat", "provider"))
            assertFalse(token, src.contains(token))
        assertTrue(src.contains("ByteBuffer.allocate(128)"))
        assertTrue(src.contains("check(it.size < 128)"))
        assertTrue(src.contains("Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)"))
    }
}

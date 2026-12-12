package com.openminis.app.backup

import org.junit.Assert.assertTrue
import org.junit.Test
import com.openminis.app.ProductionSources

/**
 * [feat/extended-backup] The WebDAV document must actually carry the four
 * fork-owned sections.
 *
 * ## Why this test reads source instead of calling the object
 *
 * [ConfigBackup.export] takes a `ProviderRepository` and walks the live
 * [com.openminis.app.config.ConfigRegistry]; both need Android. The JVM harness
 * that runs this suite cannot compile it, and a test that only runs in CI is a
 * test nobody consults while editing. So the WIRING is pinned here by source,
 * and the BEHAVIOUR of each section is pinned by
 * [BackupExtendedSectionsTest] against the same pure functions the exporter
 * and importer both call.
 *
 * The bug being guarded: `BackupScope.keysFor` did not know these four
 * categories, so `export(categories = keysFor(selection))` produced a
 * byte-identical payload no matter what the user ticked — the reported "WebDAV
 * upload changed nothing".
 */
class ConfigBackupExtendedWiringTest {

    // [T-source-grep-cwd] Read through ProductionSources, which walks up from
    // whatever directory the runner started in. A hand-rolled relative path
    // worked in the local harness (cwd = repo root) and failed under Gradle
    // (cwd = the app module), which is how these 22 tests turned the build red
    // while every one of them passed here.
    private val src: String by lazy { ProductionSources.read("backup/ConfigBackup.kt") }
    private val sink: String by lazy { ProductionSources.read("backup/ExtendedBackupSink.kt") }
    private val source: String by lazy { ProductionSources.read("backup/ExtendedBackupSource.kt") }

    private fun keysForBody(): String =
        src.substringAfter("fun keysFor(categories: Set<BackupCategory>)")
            .substringBefore("return out")

    // -- The mapping ---------------------------------------------------------

    @Test
    fun `keysFor maps all four fork categories`() {
        val body = keysForBody()
        for (marker in listOf(
            "BackupCategory.PROJECTS",
            "BackupCategory.WORKFLOWS",
            "BackupCategory.SUB_AGENTS",
            "BackupCategory.SCHEDULED_TASKS",
        )) {
            assertTrue("keysFor must map $marker — otherwise ticking it changes nothing", body.contains(marker))
        }
    }

    @Test
    fun `the four section keys are declared and listed`() {
        for (key in listOf(
            "const val PROJECTS = \"projects\"",
            "const val WORKFLOWS = \"workflows\"",
            "const val SUB_AGENTS = \"subAgents\"",
            "const val SCHEDULED_TASKS = \"scheduledTasks\"",
        )) {
            assertTrue("missing declaration: $key", src.contains(key))
        }
        // ALL is the document's section order; a key missing from it is easy
        // to forget and makes the "every section" path drop it.
        val all = src.substringAfter("val ALL: List<String> = listOf(")
            .substringBefore(")")
        for (key in listOf("PROJECTS", "WORKFLOWS", "SUB_AGENTS", "SCHEDULED_TASKS")) {
            assertTrue("$key must be in BackupScope.ALL", all.contains(key))
        }
    }

    @Test
    fun `shared files still maps to nothing`() {
        assertTrue(
            "SHARED_FILES has no file tree in this document",
            !keysForBody().contains("SHARED_FILES"),
        )
    }

    // -- Export side ---------------------------------------------------------

    @Test
    fun `export takes an optional source and writes every section`() {
        assertTrue("export must accept an ExtendedBackupSource", src.contains("extendedSource: ExtendedBackupSource? = null"))
        for (section in listOf("\"projects\"", "\"workflowTemplates\"", "\"subAgents\"", "\"scheduledTasks\"")) {
            assertTrue("export must write $section", src.contains("put($section"))
        }
        // Workflow versions ride with the templates: a template row without its
        // versions cannot be opened at all.
        assertTrue(src.contains("put(\"workflowVersions\""))
    }

    /**
     * The suspend-inside-`apply` trap: `JSONObject.apply` is inline but its
     * receiver is not a suspend context for INTERFACE methods, so reading the
     * sections inside it does not compile. They must be read first.
     */
    @Test
    fun `export reads the sections before building the document`() {
        val readsAt = src.indexOf("val extProjects =")
        val applyAt = src.indexOf("val payload = JSONObject().apply")
        assertTrue("extProjects must exist", readsAt > 0)
        assertTrue("the document must be built after the sections are read", applyAt > readsAt)
    }

    @Test
    fun `an absent source leaves the payload unchanged`() {
        // Everything the four sections write is behind the read-above results,
        // which are emptyList when no source was supplied.
        assertTrue(src.contains("if (extendedSource != null && wanted(BackupScope.PROJECTS))"))
        assertTrue(src.contains("if (extendedSource != null && wanted(BackupScope.SCHEDULED_TASKS))"))
    }

    // -- Import side ---------------------------------------------------------

    @Test
    fun `import takes an optional sink and runs it last`() {
        assertTrue("import must accept an ExtendedBackupSink", src.contains("extendedSink: ExtendedBackupSink? = null"))
        assertTrue(src.contains("extendedSink.restore(root, skipped)"))
        val stage9 = src.indexOf("Stage 9: fork-owned sections")
        // [T-source-grep-cwd] Match the catch by its statement, not by a
        // multi-line literal: an indentation or wrapping change would break a
        // whitespace-exact needle while the code is still correct.
        val catchAt = src.indexOf("fatal = t.message ?: \"import failed\"")
        assertTrue("stage 9 must exist", stage9 > 0)
        assertTrue("the fatal catch must exist", catchAt > 0)
        assertTrue("stage 9 must run before the fatal catch", catchAt > stage9)
    }

    @Test
    fun `the sink restores all four sections`() {
        for (call in listOf(
            "restoreProjects(root, skipped)",
            "restoreWorkflows(root, skipped)",
            "restoreSubAgents(root, skipped)",
            "restoreScheduledTasks(root, skipped)",
        )) {
            assertTrue("sink must call $call", sink.contains(call))
        }
    }

    /**
     * Versions are immutable: a restore that REPLACEs an existing
     * (template, version) row changes the definition an in-flight run is
     * executing. The sink must guard on absence.
     */
    @Test
    fun `the sink never overwrites an existing workflow version`() {
        assertTrue(
            "must check getVersion before insertVersion",
            sink.contains("if (dao.getVersion(row.id, v.version) == null)"),
        )
    }

    /**
     * Acceptance checks are keyed by version NUMBER, so two templates sharing
     * version 1 collide in that table — the sink must rebuild them per
     * template from definition_json, never copy rows.
     */
    @Test
    fun `the sink rebuilds acceptance checks from the definition`() {
        assertTrue(sink.contains("WorkflowCodec.decode(v.definitionJson)"))
        assertTrue(
            "the check id must be prefixed with the template id",
            sink.contains("/v\${v.version}") || sink.contains("templateVersion = v.version"),
        )
    }

    /** Run results belong to the source device; the config document must not carry them either. */
    @Test
    fun `the sink drops scheduled task run state`() {
        assertTrue(
            "restored tasks must come from scheduledTaskFromRecord, which clears run state",
            sink.contains("scheduledTaskFromRecord("),
        )
        assertTrue(
            "alarms are not persisted — a restore that skips this leaves never-firing tasks",
            sink.contains("ScheduledTaskScheduler.rescheduleAll(context)"),
        )
    }

    @Test
    fun `the source strips built-in sub agents`() {
        assertTrue(
            "the built-in must never be exported",
            source.contains("BackupSubAgentMapping.exportable("),
        )
    }
}

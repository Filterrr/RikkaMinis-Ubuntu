package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [batch2] Journal commit integrity + checkpoint v2 handoff package.
 *
 * Pins:
 *  - a torn/empty journal (no commit marker) must NOT hide the checkpoint;
 *  - checkpoint v2 carries the FULL task (pipes included), workspace and
 *    artifacts, and survives a JSON round-trip;
 *  - legacy v1 checkpoints still parse;
 *  - the Runner only sweeps the checkpoint when the journal committed.
 */
class SubagentCheckpointIntegrityTest {

    private fun tmpDir(): File =
        java.nio.file.Files.createTempDirectory("ckpt-integrity").toFile()

    private fun run(id: String = "r1") = SubagentRunRegistry.Run(
        id = id, blockId = "b", skillId = "s", skillName = "skill",
        query = "审查 a | b 管道任务", title = "t", maxTurns = 10,
    )

    @Test
    fun `v2 checkpoint round-trips full task with pipes`() {
        val dir = tmpDir()
        val r = run()
        val note = SubagentCheckpointFormat.resumeNote(
            SubagentCheckpointFormat.HEADER_PREFIX_V2 + "\n" +
                org.json.JSONObject()
                    .put("v", 2).put("runId", r.id)
                    .put("skillId", r.skillId).put("skillName", r.skillName)
                    .put("query", r.query)
                    .put("workspaceDir", "/var/minis/workspace/subagents/r1")
                    .put("turns", 3).put("maxTurns", 10)
                    .put("artifacts", org.json.JSONArray(listOf("/w/a.md")))
                    .put("lastTextPreview", "partial findings")
                    .toString(),
        )
        assertTrue(note!!.contains("审查 a | b 管道任务"))
        assertTrue(note.contains("/var/minis/workspace/subagents/r1"))
        assertTrue(note.contains("/w/a.md"))
        assertTrue(note.contains("turn 3 completed"))
        assertTrue(note.contains("INTERRUPTED scene"))
        dir.deleteRecursively()
    }

    @Test
    fun `legacy v1 checkpoint still parses`() {
        val note = SubagentCheckpointFormat.resumeNote(
            "ckpt-v1|s|skill|old task\nt2|2026-01-01T00:00:00Z|preview",
        )
        assertTrue(note!!.contains("old task"))
        assertTrue(note.contains("skill"))
    }

    @Test
    fun `malformed checkpoint yields null`() {
        assertNull(SubagentCheckpointFormat.resumeNote(null))
        assertNull(SubagentCheckpointFormat.resumeNote(""))
        assertNull(SubagentCheckpointFormat.resumeNote("garbage"))
        assertNull(SubagentCheckpointFormat.resumeNote("ckpt-v2\nnot-json"))
    }

    @Test
    fun `torn journal without commit marker does not hide checkpoint`() {
        val dir = tmpDir()
        File(dir, "r1.ckpt").writeText(
            "ckpt-v2\n" + org.json.JSONObject()
                .put("skillId", "s").put("skillName", "skill")
                .put("query", "task").put("turns", 1).put("maxTurns", 5)
                .toString(),
        )
        // Torn journal: exists but no commit marker.
        File(dir, "r1.md").writeText("# Sub-agent run: t\n- run id: r1\n(truncated")
        val found = SubagentCheckpointFormat.scanDirectory(dir)
        assertEquals("torn journal must not suppress recovery", 1, found.size)
        // Committed journal: marker present → checkpoint suppressed.
        File(dir, "r1.md").appendText("\n${SubagentCheckpointFormat.JOURNAL_COMMIT_MARKER}\n")
        assertEquals(0, SubagentCheckpointFormat.scanDirectory(dir).size)
        dir.deleteRecursively()
    }

    @Test
    fun `empty journal file does not hide checkpoint`() {
        val dir = tmpDir()
        File(dir, "r2.ckpt").writeText(
            "ckpt-v1|s|skill|task\nt1|ts|preview",
        )
        File(dir, "r2.md").writeText("")
        assertEquals(1, SubagentCheckpointFormat.scanDirectory(dir).size)
        dir.deleteRecursively()
    }

    @Test
    fun `commit marker constant is stable and non-empty`() {
        assertTrue(SubagentCheckpointFormat.JOURNAL_COMMIT_MARKER.isNotBlank())
        assertEquals("<!-- journal-complete -->", SubagentCheckpointFormat.JOURNAL_COMMIT_MARKER)
    }

    // ── Runner wiring guards (Android file, source-level) ────────────────

    @Test
    fun `runner sweeps checkpoint only when journal committed`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(
            "sweep must be guarded by a non-null journal path",
            runner.contains("if (path != null) {") &&
                runner.contains("SubagentRunCheckpoint.sweep(run.id"),
        )
        assertTrue(
            "a failed journal write must log and keep the checkpoint",
            runner.contains("checkpoint KEPT as recovery anchor"),
        )
    }

    @Test
    fun `runner passes workspace and artifacts into checkpoint write`() {
        val runner = ProductionSources.read("tools/SubagentRunner.kt")
        assertTrue(
            runner.contains("workspaceDir = artifactsDir,") &&
                runner.contains("artifacts = artifacts.toList(),"),
        )
    }

    @Test
    fun `journal write uses atomic temp plus commit marker`() {
        val src = ProductionSources.read("tools/SubagentRunJournal.kt")
        assertTrue(src.contains("COMMIT_MARKER"))
        assertTrue(src.contains(".tmp"))
        assertTrue(src.contains("renameTo(file)"))
        assertTrue(
            "the journal marker must alias the pure format constant",
            src.contains("SubagentCheckpointFormat.JOURNAL_COMMIT_MARKER"),
        )
    }
}

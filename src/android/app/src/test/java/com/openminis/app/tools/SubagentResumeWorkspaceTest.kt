package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch2] Workspace persistence across chained resumes + relative-path
 * unification for file_write / file_edit.
 *
 * Two bugs pinned here:
 *
 *  1. A→B→C resume drift: B inherits A's artifacts directory, but neither
 *     the registry run nor the on-disk archive recorded the ACTUAL
 *     directory — C re-derived it from B's run id and got an empty dir,
 *     splitting the deliverable. Fix: Run.workspaceDir + Snapshot
 *     .workspaceDir, stamped by executeLoop and read by resolveResumeSource.
 *
 *  2. Relative-path split-brain: the raw args went to the file tool (PRoot
 *     dropped a relative path into the rootfs) while the write log
 *     canonicalised against the artifacts dir — write one place, register
 *     another. Fix: normalise the args BEFORE execution, register the same
 *     path, with the run's ACTUAL dir as the base.
 *
 * The pure halves (archive serialisation, registry field, canonicalize)
 * run on the JVM here; the Runner seams are Android-dependent, so they get
 * source-level wiring guards — same technique as SubagentBatch1WiringTest.
 */
class SubagentResumeWorkspaceTest {

    // ── Pure: archive workspaceDir round-trip + legacy fallback ─────────

    private fun snapshot(workspaceDir: String = "") = SubagentResumeArchive.Snapshot(
        runId = "run-b",
        skillId = "general-agent",
        skillName = "general-agent",
        status = "TIMED_OUT",
        error = "",
        turns = 5,
        maxTurns = 40,
        report = "partial",
        artifacts = listOf("/var/minis/workspace/subagents/run-a/notes.md"),
        workspaceDir = workspaceDir,
    )

    @Test
    fun `workspaceDir survives the archive round-trip`() {
        val inherited = "/var/minis/workspace/subagents/run-a"
        val parsed = SubagentResumeArchive.parse(
            SubagentResumeArchive.toJson(snapshot(workspaceDir = inherited)),
        )
        assertNotNull(parsed)
        assertEquals(inherited, parsed!!.workspaceDir)
        // The full snapshot must round-trip unchanged, not just the field.
        assertEquals(snapshot(workspaceDir = inherited), parsed)
    }

    @Test
    fun `an archive written before workspaceDir keeps reading with an empty fallback`() {
        // Incremental field: an old file must still resume — the caller
        // falls back to artifactsDirFor(runId), NOT a version refusal.
        val legacy = """{"v":1,"runId":"run-old","skillId":"s","skillName":"s",""" +
            """"status":"SUCCESS","error":"","turns":3,"maxTurns":5,"report":"ok","artifacts":[]}"""
        val parsed = SubagentResumeArchive.parse(legacy)!!
        assertEquals("", parsed.workspaceDir)
        // And the documented fallback resolves to the run's own directory.
        assertEquals(
            SubagentSkill.artifactsDirFor("run-old"),
            parsed.workspaceDir.ifBlank { SubagentSkill.artifactsDirFor(parsed.runId) },
        )
    }

    @Test
    fun `a blank or whitespace workspaceDir reads back as empty, not as a path`() {
        val json = SubagentResumeArchive.toJson(snapshot()).let {
            JSONObject(it).put("workspaceDir", "   ").toString()
        }
        assertEquals("", SubagentResumeArchive.parse(json)!!.workspaceDir)
    }

    // ── Pure: registry field + setter ────────────────────────────────────

    @Test
    fun `the registry stamps and keeps the actual workspace dir`() {
        val registry = SubagentRunRegistry()
        val run = registry.register(
            blockId = "b1", skillId = "s", skillName = "s",
            query = "q", title = "t", maxTurns = 5,
        )
        assertEquals("", run.workspaceDir)
        val inherited = "/var/minis/workspace/subagents/run-a"
        registry.setWorkspaceDir(run.id, inherited)
        val updated = registry.runs.value.first { it.id == run.id }
        assertEquals(inherited, updated.workspaceDir)
        // Blank writes must not erase a stamped directory.
        registry.setWorkspaceDir(run.id, "  ")
        assertEquals(inherited, registry.runs.value.first { it.id == run.id }.workspaceDir)
        // A different dir (should not happen mid-run, but the setter is honest).
        registry.setWorkspaceDir(run.id, "/var/minis/workspace/subagents/run-z")
        assertNotEquals(inherited, registry.runs.value.first { it.id == run.id }.workspaceDir)
    }

    // ── Pure: canonicalize is the ONE base for write + registration ─────

    @Test
    fun `canonicalize resolves a relative path under the inherited dir, not the run-id dir`() {
        val inherited = "/var/minis/workspace/subagents/run-a"
        assertEquals(
            "$inherited/report.md",
            SubagentArtifactTruth.canonicalize("report.md", inherited),
        )
        assertEquals(
            "$inherited/report.md",
            SubagentArtifactTruth.canonicalize("./sub/../report.md", inherited),
        )
        // Absolute paths keep their own root regardless of the base.
        assertEquals(
            "/var/minis/shared/x.md",
            SubagentArtifactTruth.canonicalize("/var/minis/shared/x.md", inherited),
        )
    }

    /**
     * Port of the Runner's normalizeFileToolArgs decision (the production
     * function is Android-entangled). The wiring guard below pins the
     * production source so this port cannot drift silently.
     */
    private fun normalizeFileToolArgs(argsJson: String, baseDir: String): String = runCatching {
        val args = JSONObject(argsJson)
        val key = when {
            args.optString("path", "").isNotBlank() -> "path"
            args.optString("file_path", "").isNotBlank() -> "file_path"
            else -> return@runCatching argsJson
        }
        val canonical = SubagentArtifactTruth.canonicalize(args.optString(key, ""), baseDir)
        if (canonical.isEmpty() || canonical == args.optString(key, "")) argsJson
        else args.put(key, canonical).toString()
    }.getOrDefault(argsJson)

    @Test
    fun `relative path args are rewritten to the inherited absolute path, content preserved`() {
        val base = "/var/minis/workspace/subagents/run-a"
        val args = JSONObject().put("path", "report.md").put("content", "hello").toString()
        val out = JSONObject(normalizeFileToolArgs(args, base))
        assertEquals("$base/report.md", out.getString("path"))
        assertEquals("hello", out.getString("content"))
        // file_path alias works too.
        val alias = JSONObject().put("file_path", "notes.md").toString()
        assertEquals("$base/notes.md", JSONObject(normalizeFileToolArgs(alias, base)).getString("file_path"))
    }

    @Test
    fun `absolute, missing and malformed args pass through untouched`() {
        val base = "/var/minis/workspace/subagents/run-a"
        val absolute = JSONObject().put("path", "/var/minis/shared/x.md").toString()
        assertEquals(absolute, normalizeFileToolArgs(absolute, base))
        val noPath = JSONObject().put("content", "x").toString()
        assertEquals(noPath, normalizeFileToolArgs(noPath, base))
        assertEquals("not json", normalizeFileToolArgs("not json", base))
    }

    // ── Wiring guards: the Runner seams (Android-dependent file) ────────

    private val runner: String by lazy { ProductionSources.read("tools/SubagentRunner.kt") }

    @Test
    fun `resolveResumeSource reads the persisted workspaceDir before re-deriving it`() {
        assertTrue(
            "the live branch must prefer run.workspaceDir",
            runner.contains("workspaceDir = live.workspaceDir.ifBlank { SubagentSkill.artifactsDirFor(live.id) }"),
        )
        assertTrue(
            "the archive branch must prefer archive.workspaceDir",
            runner.contains(
                "workspaceDir = archived.workspaceDir.ifBlank { SubagentSkill.artifactsDirFor(archived.runId) }",
            ),
        )
    }

    @Test
    fun `executeLoop stamps the actual artifacts dir onto the registry run`() {
        assertTrue(
            "the ACTUAL dir (inherited on resume) must be stamped, not the run-id derivation",
            runner.contains("registry.setWorkspaceDir(run.id, artifactsDir)"),
        )
        // The stamp must come AFTER the resume-aware choice, not before.
        val choice = runner.indexOf("val artifactsDir = if (resumeArtifactsDir.isNotBlank())")
        val stamp = runner.indexOf("registry.setWorkspaceDir(run.id, artifactsDir)")
        assertTrue("choice and stamp must both exist", choice >= 0 && stamp >= 0)
        assertTrue("the stamp must follow the resume-aware choice", stamp > choice)
    }

    @Test
    fun `persistResumeArchive writes the actual workspaceDir into the archive`() {
        assertTrue(
            "the archive Snapshot must carry the run's stamped dir with a run-id fallback",
            runner.contains("workspaceDir = s.workspaceDir.ifBlank { SubagentSkill.artifactsDirFor(s.id) }"),
        )
        assertTrue(
            "the archive FILE must use the independent identity store, not the shared workspace",
            runner.contains("store.write(") &&
                runner.contains("SubagentResumeArchiveStore(it)") &&
                !runner.contains("resumeArchiveFile(runId, s.workspaceDir)"),
        )
    }

    @Test
    fun `file branch normalises relative args BEFORE executeFileTool and registers the same path`() {
        val branchStart = runner.indexOf("FileWriteTool.NAME, FileEditTool.NAME -> {")
        assertTrue("the file_write/file_edit branch must exist", branchStart >= 0)
        val branch = runner.substring(branchStart, runner.indexOf("else -> executeFileTool", branchStart))
        val norm = branch.indexOf("val effectiveArgs = normalizeFileToolArgs(argsJson, baseDir)")
        val exec = branch.indexOf("executeFileTool(name, effectiveArgs)")
        assertTrue("normalisation must exist in the branch", norm >= 0)
        assertTrue("the tool must execute the REWRITTEN args", exec >= 0)
        assertTrue("normalisation must run BEFORE execution", norm < exec)
        assertTrue(
            "the raw args must no longer reach the file tool in this branch",
            !branch.contains("executeFileTool(name, argsJson)"),
        )
        assertTrue(
            "the write log base must be the ACTUAL dir with a run-id fallback",
            branch.contains("val baseDir = artifactsDir.ifBlank { SubagentSkill.artifactsDirFor(runId) }"),
        )
        assertTrue(
            "registration must canonicalise against the SAME base, not artifactsDirFor(runId)",
            branch.contains("SubagentArtifactTruth.canonicalize(") &&
                branch.contains("baseDir,") &&
                !branch.contains("SubagentSkill.artifactsDirFor(runId),"),
        )
    }

    @Test
    fun `executeSubagentTool takes the actual artifactsDir and the loop passes it`() {
        assertTrue(
            "the dispatcher must accept the run's actual dir",
            runner.contains("artifactsDir: String = \"\","),
        )
        assertTrue(
            "the loop's call site must pass the resume-aware dir",
            runner.contains("artifactsDir = artifactsDir,"),
        )
        assertTrue(
            "the report reconciliation must use the actual dir too",
            runner.contains("artifactsDir = artifactsDir.ifBlank { SubagentSkill.artifactsDirFor(runId) },"),
        )
    }

    @Test
    fun `apply_patch registration stays on its own absolute paths`() {
        val branchStart = runner.indexOf("ApplyPatchTool.NAME -> {")
        assertTrue(branchStart >= 0)
        val branch = runner.substring(branchStart, runner.indexOf("\"agent_status\" -> {", branchStart))
        assertTrue(
            "apply_patch registers PatchEngine's absolute paths as-is",
            branch.contains("val path = changed.path") &&
                branch.contains("registry.addArtifact(runId, path,"),
        )
        assertTrue(
            "the relative-path rewrite must NOT touch apply_patch args",
            !branch.contains("normalizeFileToolArgs"),
        )
    }
}
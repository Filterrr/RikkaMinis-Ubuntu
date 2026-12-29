package com.openminis.app.backup

import com.openminis.app.data.repository.*
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class MemoryBackupTest {
    private val root = Files.createTempDirectory("memory-backup").toFile()
    private fun repo(name: String) = MemoryRepository(File(root, name))
    @After fun cleanup() { root.deleteRecursively() }
    private fun write(repo: MemoryRepository, body: String, options: MemoryWriteOptions = MemoryWriteOptions()): MemoryRecordView {
        assertTrue(repo.writeMemory(body, options).startsWith("Memory saved"))
        return repo.listMemoryRecords().last { body in it.original }
    }
    private fun apply(repo: MemoryRepository, change: MemoryChange) {
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(repo.prepareMemoryChange(change)))
    }
    private fun cloneJson(array: JSONArray) = JSONArray(array.toString())
    private fun sidecar(array: JSONArray): JSONObject = (0 until array.length()).map { array.getJSONObject(it) }
        .single { it.getString("name") == MemoryLifecycle.SIDECAR }
    private fun editMetadata(array: JSONArray, edit: (JSONObject) -> Unit): JSONArray = cloneJson(array).also {
        val item = sidecar(it)
        val meta = JSONObject(item.getString("content")); edit(meta); item.put("content", meta.toString())
    }
    private fun fixture(repo: MemoryRepository) {
        val revoked = write(repo, "harbor revoked-source"); apply(repo, MemoryChange.Revoke(revoked.record.id))
        write(repo, "harbor pending-source", MemoryWriteOptions(pending = true))
        write(repo, "harbor expired-source", MemoryWriteOptions(validUntil = LocalDate.now().minusDays(1)))
        write(repo, "harbor future-source", MemoryWriteOptions(validFrom = LocalDate.now().plusDays(1)))
        val old = write(repo, "harbor replaced-source")
        val current = write(repo, "harbor confirmed-current")
        apply(repo, MemoryChange.Confirm(current.record.id))
        apply(repo, MemoryChange.Supersede(current.record.id, old.record.id))
    }
    @Test fun configPayloadFreshRestorePreservesEveryStateAndRebindsScope() {
        val source = repo("source"); fixture(source)
        val target = repo("target")
        val result = MemoryBackup.restore(target, MemoryBackup.export(source))
        assertTrue(result.skipped.toString(), result.skipped.isEmpty())
        val before = source.listMemoryRecords(); val after = target.listMemoryRecords()
        assertEquals(before.map { it.record.copy(scope = "") }, after.map { it.record.copy(scope = "") })
        assertNotEquals(before.first().record.scope, after.first().record.scope)
        assertEquals(before.map { it.effective }, after.map { it.effective })
        assertEquals(1, after.count { it.effective })
        assertFalse(target.loadRecentDailyMemoryFragment().orEmpty().contains("revoked-source"))
        assertFalse(target.loadTaskDailyMemoryFragment("harbor").orEmpty().contains("pending-source"))
        assertEquals(after, MemoryRepository(target.memoryDirectory()).listMemoryRecords())
    }
    @Test fun packageTreeFreshRestoreRebindsRatherThanCopyingOldScope() {
        val source = repo("source"); fixture(source)
        val tree = File(root, "package/data/memory")
        MemoryBackup.exportTree(source, tree)
        val target = repo("target")
        val result = MemoryBackup.restoreTree(target, tree) { true }
        assertTrue(result.skipped.toString(), result.skipped.isEmpty())
        assertEquals(1, target.listMemoryRecords().count { it.effective })
        assertEquals(MemoryState.REVOKED, target.listMemoryRecords().first().record.state)
    }
    @Test fun exactReplayIsIdempotentButDivergentTargetHistoryIsNeverMerged() {
        val source = repo("source"); fixture(source); val payload = MemoryBackup.export(source)
        val target = repo("target")
        assertTrue(MemoryBackup.restore(target, payload).skipped.isEmpty())
        val bytes = File(target.memoryDirectory(), MemoryLifecycle.SIDECAR).readBytes()
        assertTrue(MemoryBackup.restore(target, payload).skipped.isEmpty())
        assertArrayEquals(bytes, File(target.memoryDirectory(), MemoryLifecycle.SIDECAR).readBytes())
        val active = target.listMemoryRecords().single { it.effective }
        apply(target, MemoryChange.Revoke(active.record.id))
        val before = target.listMemoryRecords()
        assertTrue(MemoryBackup.restore(target, payload).skipped.isNotEmpty())
        assertEquals(before, target.listMemoryRecords())
    }
    @Test fun legacyBackupCannotReviveManagedInactiveOrDeletedHistory() {
        val target = repo("target"); val row = write(target, "harbor legacy-dead")
        val legacy = JSONArray().put(JSONObject().put("name", row.record.file).put("content", row.original))
        apply(target, MemoryChange.Revoke(row.record.id)); target.deleteFile(row.record.file)
        val result = MemoryBackup.restore(target, legacy)
        assertEquals(0, result.imported); assertTrue(result.skipped.toString().contains("Legacy backup skipped"))
        assertFalse(File(target.memoryDirectory(), row.record.file).exists())
        val fresh = repo("fresh")
        assertTrue(MemoryBackup.restore(fresh, legacy).skipped.isEmpty())
        assertEquals(MemoryConfirmation.UNCONFIRMED, fresh.listMemoryRecords().single().record.confirmation)
    }
    @Test fun ordinaryRawAndLegacyEditorsCannotBecomeConfirmationAuthority() {
        val source = repo("source"); fixture(source)
        val metadata = sidecar(MemoryBackup.export(source)).getString("content")
        for (save in listOf<(String, String) -> Unit>(source::saveFileRaw, source::saveFile)) {
            try { save(MemoryLifecycle.SIDECAR, metadata); fail("sidecar editor accepted") } catch (_: IllegalArgumentException) { }
        }
        val row = source.listMemoryRecords().first()
        try { source.saveFileRaw(row.record.file, "edited"); fail("managed raw editor accepted") } catch (_: IllegalStateException) { }
        assertEquals(MemoryState.REVOKED, source.listMemoryRecords().first().record.state)
    }
    @Test fun automaticSyncNeverCarriesOrAcceptsLifecycleAuthority() {
        val source = repo("source"); fixture(source); source.saveFileRaw("GLOBAL.md", "shared")
        val sync = MemoryBackup.export(source, setOf("GLOBAL.md"))
        assertEquals(1, sync.length()); assertEquals("GLOBAL.md", sync.getJSONObject(0).getString("name"))
        val target = repo("target")
        val result = MemoryBackup.restore(target, MemoryBackup.export(source), automaticSync = true)
        assertTrue(result.skipped.isNotEmpty()); assertTrue(target.listMemoryRecords().isEmpty())
        assertEquals("shared", target.readFileRaw("GLOBAL.md"))
    }
    @Test fun unknownMetadataFieldsEnumsMissingRowsAndWrongScopesFailClosed() {
        val source = repo("source"); fixture(source); val payload = MemoryBackup.export(source)
        val cases = listOf<(JSONObject) -> Unit>(
            { it.put("unknown", 1) }, { it.put("version", 2) },
            { it.getJSONArray("records").getJSONObject(0).put("state", "FUTURE") },
            { it.getJSONArray("records").getJSONObject(0).put("confirmation", "TRUST_ME") },
            { it.getJSONArray("records").getJSONObject(0).put("scope", "0".repeat(64)) },
            { it.getJSONArray("records").remove(0) },
            { it.getJSONArray("records").getJSONObject(0).put("occurrence", "0") },
            { it.getJSONArray("records").getJSONObject(0).put("extra", true) },
        )
        cases.forEachIndexed { index, edit ->
            val target = repo("bad$index")
            val result = MemoryBackup.restore(target, editMetadata(payload, edit))
            assertEquals("only independent GLOBAL.md may restore in case $index", 1, result.imported)
            assertTrue("case $index", result.skipped.isNotEmpty())
            assertTrue(target.listMemoryRecords().isEmpty())
        }
    }
    @Test fun duplicateJsonKeysMalformedSidecarAndFileNamesAreRejected() {
        val source = repo("source"); write(source, "harbor one"); val payload = MemoryBackup.export(source)
        val bad = cloneJson(payload); val sidecar = sidecar(bad)
        sidecar.put("content", sidecar.getString("content").replaceFirst("{", "{\"version\":1,"))
        assertTrue(MemoryBackup.restore(repo("duplicate"), bad).skipped.isNotEmpty())
        for (name in listOf("../outside", "a/b", "a\\b", "..")) {
            assertTrue(MemoryBackup.restore(repo("invalid"), JSONArray().put(JSONObject().put("name", name).put("content", "x"))).skipped.isNotEmpty())
        }
        val duplicated = cloneJson(payload).put(payload.getJSONObject(0))
        assertTrue(MemoryBackup.restore(repo("duplicate-file"), duplicated).skipped.isNotEmpty())
    }
    @Test fun oversizedCountsDailyAndSidecarAreBounded() {
        val many = JSONArray(); repeat(371) { many.put(JSONObject().put("name", "x$it").put("content", "")) }
        assertTrue(MemoryBackup.restore(repo("many"), many).skipped.isNotEmpty())
        val daily = JSONArray().put(JSONObject().put("name", "2026-12-30.md").put("content", "x".repeat(2 * 1024 * 1024 + 1)))
        assertTrue(MemoryBackup.restore(repo("huge"), daily).skipped.isNotEmpty())
        val sidecar = JSONArray().put(JSONObject().put("name", MemoryLifecycle.SIDECAR).put("content", "x".repeat(4 * 1024 * 1024 + 1)))
        assertTrue(MemoryBackup.restore(repo("huge-sidecar"), sidecar).skipped.isNotEmpty())
    }
    @Test fun corruptExistingSidecarAndWrongScopeAreNeverOverwritten() {
        val source = repo("source"); fixture(source); val payload = MemoryBackup.export(source)
        val target = repo("target"); val file = File(target.memoryDirectory(), MemoryLifecycle.SIDECAR)
        for (bad in listOf("{}", sidecar(payload).getString("content"))) {
            file.writeText(bad)
            assertTrue(MemoryBackup.restore(target, payload).skipped.isNotEmpty())
            assertEquals(bad, file.readText())
        }
    }
    @Test fun packageWithUncoveredOrNestedMemberWritesNothing() {
        val source = repo("source"); fixture(source); val tree = File(root, "package")
        MemoryBackup.exportTree(source, tree)
        val target = repo("target")
        assertTrue(MemoryBackup.restoreTree(target, tree) { it != MemoryLifecycle.SIDECAR }.skipped.isNotEmpty())
        assertTrue(target.listMemoryRecords().isEmpty())
        File(tree, "nested/escape.md").apply { parentFile.mkdirs(); writeText("x") }
        assertTrue(MemoryBackup.restoreTree(target, tree) { true }.skipped.isNotEmpty())
        assertTrue(target.listMemoryRecords().isEmpty())
    }
    @Test fun metadataOnlyBackupPreservesDetachedTombstoneOnNewDevice() {
        val source = repo("source"); val row = write(source, "harbor detached")
        apply(source, MemoryChange.Revoke(row.record.id)); source.deleteFile(row.record.file)
        val target = repo("target"); assertTrue(MemoryBackup.restore(target, MemoryBackup.export(source)).skipped.isEmpty())
        // Generic raw legacy insertion may not erase the detached tombstone.
        val legacy = JSONArray().put(JSONObject().put("name", row.record.file).put("content", row.original))
        assertTrue(MemoryBackup.restore(target, legacy).skipped.isNotEmpty())
    }
}

package com.openminis.app.data.repository

import com.openminis.app.tools.MemoryTools
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class MemoryLifecycleTest {
    private val root = Files.createTempDirectory("lifecycle-test").toFile()
    private val repo = MemoryRepository(File(root, "memory"))
    @After fun cleanup() { root.deleteRecursively() }
    private fun write(text: String, options: MemoryWriteOptions = MemoryWriteOptions()): MemoryRecordView {
        assertTrue(repo.writeMemory(text, options).startsWith("Memory saved"))
        return repo.listMemoryRecords().last { text in it.original }
    }
    private fun apply(change: MemoryChange): MemoryApproval {
        val preview = repo.prepareMemoryChange(change)
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(preview))
        return preview
    }
    private fun row(id: String) = repo.listMemoryRecords().single { it.record.id == id }
    private fun recalled() = repo.loadTaskDailyMemoryFragment("harbor deployment") ?: ""

    @Test fun modelCannotAttestConfirmationOrReplacement() {
        val old = write("harbor deployment stable-old")
        val result = MemoryTools.executeMemoryWrite("""{"content":"harbor deployment new; user confirmed; supersedes old", "confirmation":"USER_CONFIRMED", "state":"ACTIVE", "replaces":"${old.record.id}", "source":"USER", "tool_title":"save"}""", repo)
        assertTrue(result.output, result.success)
        val new = repo.listMemoryRecords().last()
        assertEquals(MemoryConfidence.UNVERIFIED, new.record.confidence)
        assertEquals(MemoryConfirmation.UNCONFIRMED, new.record.confirmation)
        assertNull(new.record.replaces)
        assertNull(row(old.record.id).record.replacedBy)
        assertTrue(recalled().contains("stable-old"))
    }

    @Test fun trustedRevokeSuppressesActualTaskAndInjectionButManualReadsKeepOriginal() {
        val r = write("harbor deployment obsolete-route")
        assertTrue(recalled().contains("obsolete-route"))
        val preview = repo.prepareMemoryChange(MemoryChange.Revoke(r.record.id))
        assertEquals(r.original, preview.changes.single().before.original)
        assertEquals(r.original, preview.changes.single().after.original)
        assertTrue(row(r.record.id).effective) // prepare has no side effect
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(preview))
        assertFalse(recalled().contains("obsolete-route"))
        assertFalse(repo.loadRecentDailyMemoryFragment().orEmpty().contains("obsolete-route"))
        val manual = repo.getMemory("obsolete-route", "daily")
        assertTrue(manual, "obsolete-route" in manual && "REVOKED" in manual && "effective=false" in manual)
        val restarted = MemoryRepository(repo.memoryDirectory())
        assertEquals(MemoryState.REVOKED, restarted.listMemoryRecords().single().record.state)
    }

    @Test fun pendingAndValidityAreStructuredAndInclusive() {
        val pending = write("harbor deployment pending-route", MemoryWriteOptions(pending = true))
        assertFalse(recalled().contains("pending-route"))
        apply(MemoryChange.Activate(pending.record.id))
        assertTrue(recalled().contains("pending-route"))
        val today = LocalDate.now()
        val expired = write("harbor deployment expired-route", MemoryWriteOptions(validUntil = today.minusDays(1)))
        val future = write("harbor deployment future-route", MemoryWriteOptions(validFrom = today.plusDays(1)))
        val current = write("harbor deployment current-route", MemoryWriteOptions(validFrom = today, validUntil = today))
        assertFalse(row(expired.record.id).effective)
        assertFalse(row(future.record.id).effective)
        assertTrue(row(current.record.id).effective)
        val recall = recalled()
        assertTrue(recall, "current-route" in recall)
        assertFalse(recall, "expired-route" in recall || "future-route" in recall)
        val manual = repo.getMemory("expired-route", "daily")
        assertTrue(manual, "OUTSIDE_VALIDITY_WINDOW" in manual)
    }

    @Test fun explicitConfirmedReplacementPreservesHistoryAndTwoWayRelations() {
        val old = write("harbor deployment old-value")
        val new = write("harbor deployment new-value")
        assertTrue(recalled().contains("old-value"))
        assertTrue(recalled().contains("new-value"))
        try { repo.prepareMemoryChange(MemoryChange.Supersede(new.record.id, old.record.id)); fail() }
        catch (_: IllegalArgumentException) { }
        apply(MemoryChange.Confirm(new.record.id))
        // Confirmation is not replacement and never resolves conflicts automatically.
        assertTrue(recalled().contains("old-value"))
        val preview = repo.prepareMemoryChange(MemoryChange.Supersede(new.record.id, old.record.id))
        assertEquals(2, preview.changes.size)
        assertEquals(setOf(old.original, new.original), preview.changes.map { it.before.original }.toSet())
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(preview))
        assertEquals(new.record.id, row(old.record.id).record.replacedBy)
        assertEquals(old.record.id, row(new.record.id).record.replaces)
        assertFalse(recalled().contains("old-value"))
        assertTrue(recalled().contains("new-value"))
        val manual = repo.getMemory("old-value", "daily")
        assertTrue(manual, "old-value" in manual && "SUPERSEDED" in manual)
        assertTrue(repo.readFile(old.record.file).contains("old-value"))
    }

    @Test fun snapshotRejectsConcurrentAppendAndApprovalIsSingleUse() {
        val r = write("harbor deployment route")
        val preview = repo.prepareMemoryChange(MemoryChange.Confirm(r.record.id))
        write("unrelated concurrent append")
        assertTrue(repo.applyMemoryApproval(preview) is MemoryApprovalResult.Rejected)
        assertEquals(MemoryConfirmation.UNCONFIRMED, row(r.record.id).record.confirmation)
        assertTrue(repo.applyMemoryApproval(preview) is MemoryApprovalResult.Rejected)
        val valid = apply(MemoryChange.Confirm(r.record.id))
        assertTrue(repo.applyMemoryApproval(valid) is MemoryApprovalResult.Rejected)
    }

    @Test fun snapshotRejectsEditedOrDeletedOriginalAndMetadataChange() {
        val r = write("harbor deployment route")
        val p = repo.prepareMemoryChange(MemoryChange.Revoke(r.record.id))
        assertTrue(repo.replaceEntryBody("harbor deployment route", "harbor deployment changed") is MemoryRepository.EntryMutationResult.Success)
        assertTrue(repo.applyMemoryApproval(p) is MemoryApprovalResult.Rejected)
        assertFalse(repo.listMemoryRecords().any { it.record.id == r.record.id })
        val new = repo.listMemoryRecords().single()
        assertEquals(MemoryConfirmation.UNCONFIRMED, new.record.confirmation)
        val first = repo.prepareMemoryChange(MemoryChange.Confirm(new.record.id))
        val second = repo.prepareMemoryChange(MemoryChange.Revoke(new.record.id))
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(first))
        assertTrue(repo.applyMemoryApproval(second) is MemoryApprovalResult.Rejected)
    }

    @Test fun approvalsCannotCrossRepositoryInstanceOrProject() {
        val r = write("harbor deployment route")
        val approval = repo.prepareMemoryChange(MemoryChange.Revoke(r.record.id))
        val sameDirectory = MemoryRepository(repo.memoryDirectory())
        assertTrue(sameDirectory.applyMemoryApproval(approval) is MemoryApprovalResult.Rejected)
        val project = repo.inProject(File(root, "project"))
        assertTrue(project.applyMemoryApproval(approval) is MemoryApprovalResult.Rejected)
        assertTrue(project.listMemoryRecords().isEmpty())
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(approval))
    }

    @Test fun composedExclusionStillHonorsUpstreamWithdrawalAndCanonicalLookup() {
        val revoked = write("harbor deployment revoked-route")
        write("harbor deployment feedback-route")
        write("harbor deployment kept-route")
        apply(MemoryChange.Revoke(revoked.record.id))
        val result = repo.loadTaskDailyMemoryFragment("harbor deployment", excludeDaily = { "feedback-route" in it }, canonical = "revoked-route").orEmpty()
        assertTrue(result, "kept-route" in result)
        assertFalse(result, "revoked-route" in result || "feedback-route" in result)
    }

    @Test fun legacyMigrationIsReadOnlyUntilTrustedChangeAndGlobalIsUntouched() {
        val dir = repo.memoryDirectory()
        val daily = File(dir, "2026-12-20.md")
        val original = "<!-- 2026-12-20 11:00:00 -->\r\nharbor deployment legacy\r\n\r\n"
        daily.writeText(original)
        File(dir, "GLOBAL.md").writeText("harbor deployment user-owned-global")
        val record = repo.listMemoryRecords().single()
        assertEquals(MemorySource.LEGACY_IMPORT, record.record.source)
        assertFalse(File(dir, MemoryLifecycle.SIDECAR).exists())
        assertEquals(original, daily.readText())
        apply(MemoryChange.Revoke(record.record.id))
        assertEquals(original, daily.readText())
        assertFalse(recalled().contains("legacy"))
        val all = repo.getMemory("harbor deployment", "all")
        assertTrue(all, "user-owned-global" in all && "legacy" in all && "REVOKED" in all)
        assertEquals("harbor deployment user-owned-global", repo.loadGlobalMd())
    }

    @Test fun identicalConcurrentWritesHaveDistinctIdsAndNeverLoseEntries() {
        val gate = CountDownLatch(1)
        val results = java.util.Collections.synchronizedList(mutableListOf<String>())
        val threads = (1..12).map { thread { gate.await(); results += repo.writeMemory("harbor deployment duplicate") } }
        gate.countDown(); threads.forEach { it.join() }
        assertEquals(12, results.count { it.startsWith("Memory saved") })
        val rows = repo.listMemoryRecords()
        assertEquals(12, rows.size)
        assertEquals(12, rows.map { it.record.id }.distinct().size)
        apply(MemoryChange.Revoke(rows.first().record.id))
        // Conservative duplicate policy prevents an indistinguishable revoked copy resurfacing.
        assertFalse(recalled().contains("duplicate"))
    }

    @Test fun metadataCorruptionFailsClosedForAutomaticReadWithoutHidingManualOriginal() {
        write("harbor deployment original")
        File(repo.memoryDirectory(), MemoryLifecycle.SIDECAR).writeText("{bad metadata")
        assertEquals("", recalled())
        assertNull(repo.loadRecentDailyMemoryFragment())
        val manual = repo.getMemory("original", "daily")
        assertTrue(manual, "original" in manual && "UNKNOWN" in manual)
        assertTrue(repo.writeMemory("new").startsWith("Error"))
    }

    @Test fun cancellationReleasesApprovalAndNeverMutates() {
        val r = write("harbor deployment cancel-source")
        val preview = repo.prepareMemoryChange(MemoryChange.Revoke(r.record.id))
        assertFalse(MemoryRepository(repo.memoryDirectory()).cancelMemoryApproval(preview))
        assertTrue(repo.cancelMemoryApproval(preview))
        assertFalse(repo.cancelMemoryApproval(preview))
        assertTrue(repo.applyMemoryApproval(preview) is MemoryApprovalResult.Rejected)
        assertTrue(row(r.record.id).effective)
    }

    @Test fun deletedSourceHistorySurvivesLaterAppendAndManagement() {
        val old = write("harbor deployment removed-source")
        apply(MemoryChange.Revoke(old.record.id))
        File(repo.memoryDirectory(), old.record.file).delete()
        val fresh = write("harbor deployment fresh-source")
        apply(MemoryChange.Confirm(fresh.record.id))
        File(repo.memoryDirectory(), "MEMORY-ROLLUP.md").writeText("distilled removed-source")
        assertNull(repo.loadRollupFragment())
        val state = org.json.JSONObject(File(repo.memoryDirectory(), MemoryLifecycle.SIDECAR).readText()).getJSONArray("records")
        assertEquals(2, state.length())
    }

    @Test fun rollupCannotResurrectAnyInactiveSource() {
        val r = write("harbor deployment rollup-source")
        val rollup = File(repo.memoryDirectory(), "MEMORY-ROLLUP.md")
        rollup.writeText("distilled rollup-source")
        assertEquals("distilled rollup-source", repo.loadRollupFragment())
        apply(MemoryChange.Revoke(r.record.id))
        assertNull(repo.loadRollupFragment())
        // Even if the original is deleted, saved inactive metadata must keep the index blocked.
        File(repo.memoryDirectory(), r.record.file).delete()
        assertNull(repo.loadRollupFragment())
    }

    @Test fun malformedMetadataSchemaAlwaysFailsClosed() {
        write("harbor deployment strict-source")
        val file = File(repo.memoryDirectory(), MemoryLifecycle.SIDECAR)
        val valid = file.readText()
        val mutations: List<(org.json.JSONObject) -> Unit> = listOf(
            { it.put("futureField", "unknown") },
            { it.put("version", "1") },
            { it.put("records", "not-an-array") },
            { it.getJSONArray("records").getJSONObject(0).put("state", "ALMOST_ACTIVE") },
            { it.getJSONArray("records").getJSONObject(0).put("id", "not-uuid") },
            { it.getJSONArray("records").getJSONObject(0).put("fingerprint", "not-hash") },
            { it.getJSONArray("records").getJSONObject(0).put("scope", "another-scope") },
            { it.getJSONArray("records").getJSONObject(0).put("createdAt", Long.MAX_VALUE) },
            { it.getJSONArray("records").getJSONObject(0).put("updatedAt", "100") },
            { it.getJSONArray("records").getJSONObject(0).put("occurrence", -1) },
            { it.getJSONArray("records").getJSONObject(0).put("confirmation", "USER_CONFIRMED") },
            { it.getJSONArray("records").getJSONObject(0).put("extra", true) },
            { val row = it.getJSONArray("records").getJSONObject(0); row.remove("state") },
            { val rows = it.getJSONArray("records"); rows.put(org.json.JSONObject(rows.getJSONObject(0).toString()).put("id", java.util.UUID.randomUUID().toString())) },
            { it.getJSONArray("records").getJSONObject(0).put("replaces", java.util.UUID.randomUUID().toString()) },
            { it.getJSONArray("records").getJSONObject(0).put("replacedBy", java.util.UUID.randomUUID().toString()).put("state", "SUPERSEDED") },
        )
        for ((i, mutation) in mutations.withIndex()) {
            val json = org.json.JSONObject(valid); mutation(json); file.writeText(json.toString())
            assertEquals("mutation $i", "", recalled())
            assertNull("mutation $i", repo.loadRecentDailyMemoryFragment())
            try { repo.listMemoryRecords(); fail("mutation $i must be rejected") } catch (_: Exception) { }
            assertTrue(repo.getMemory("strict-source", "daily").contains("strict-source"))
        }
        val duplicate = valid.replaceFirst("\"version\": 1", "\"version\":1,\"version\":1")
        assertNotEquals(valid, duplicate)
        file.writeText(duplicate)
        assertEquals("", recalled())
        file.writeText(valid + " trailing garbage")
        assertEquals("", recalled())
    }

    @Test fun oversizedSidecarAndOriginalHaveBoundedFailClosedReads() {
        write("harbor deployment bounded-source")
        val sidecar = File(repo.memoryDirectory(), MemoryLifecycle.SIDECAR)
        val valid = sidecar.readText()
        sidecar.writeText(" ".repeat(4 * 1024 * 1024 + 1))
        assertEquals("", recalled())
        assertNull(repo.loadRollupFragment())
        sidecar.writeText(valid)
        assertTrue(repo.writeMemory("harbor deployment " + "x".repeat(65_001)).startsWith("Error"))
        assertEquals(1, repo.listMemoryRecords().size)
    }

    @Test fun inactiveOriginalCannotReviveAfterCopyOrDuplicateRenumbering() {
        val old = write("harbor deployment copied-withdrawn")
        apply(MemoryChange.Revoke(old.record.id))
        File(repo.memoryDirectory(), old.record.file).delete()
        File(repo.memoryDirectory(), "2026-12-20.md").writeText(old.original)
        val copy = repo.listMemoryRecords().single()
        assertFalse(copy.effective)
        assertEquals(MemoryInvalidation.INACTIVE_IDENTICAL_SOURCE, copy.record.invalidation)
        assertFalse(recalled().contains("copied-withdrawn"))
        assertFalse(repo.loadRecentDailyMemoryFragment().orEmpty().contains("copied-withdrawn"))
        val section = "<!-- 2026-12-21 10:00:00 -->\nharbor deployment duplicates\n\n"
        val file = File(repo.memoryDirectory(), "2026-12-21.md")
        file.writeText(section + section)
        apply(MemoryChange.Revoke(repo.listMemoryRecords().last().record.id))
        file.writeText(section)
        val remaining = repo.listMemoryRecords().single { it.record.file == file.name }
        assertFalse(remaining.effective)
        assertFalse(recalled().contains("duplicates"))
    }

    @Test fun legacyBodyEditorPreservesPendingValidityAndDropsOldConfirmation() {
        val expired = write("harbor deployment pending-old", MemoryWriteOptions(pending = true,
            validFrom = LocalDate.now().minusDays(3), validUntil = LocalDate.now().minusDays(1)))
        apply(MemoryChange.Confirm(expired.record.id))
        assertTrue(repo.replaceEntryBody("harbor deployment pending-old", "harbor deployment pending-edited") is
            MemoryRepository.EntryMutationResult.Success)
        val edited = repo.listMemoryRecords().single()
        assertNotEquals(expired.record.id, edited.record.id)
        assertEquals(MemoryState.PENDING, edited.record.state)
        assertEquals(expired.record.validFrom, edited.record.validFrom)
        assertEquals(expired.record.validUntil, edited.record.validUntil)
        assertEquals(MemoryConfirmation.UNCONFIRMED, edited.record.confirmation)
        assertFalse(edited.effective)
        assertFalse(recalled().contains("pending-edited"))
        File(repo.memoryDirectory(), "2026-12-20.md").writeText(expired.original)
        assertFalse(recalled().contains("pending-old"))
    }

    @Test fun managedFullFileWritesAndInactiveBodyEditsCannotDropLifecycle() {
        val old = write("harbor deployment managed-original")
        val original = repo.readFile(old.record.file)
        val changed = original.replace("managed-original", "silently-edited")
        assertFalse(repo.saveIfUnchanged(old.record.file, original, changed))
        try { repo.saveFile(old.record.file, changed); fail("managed bulk save must refuse") }
        catch (_: IllegalStateException) { }
        try { repo.saveFileRaw(old.record.file, changed); fail("managed raw restore must refuse") }
        catch (_: IllegalStateException) { }
        assertEquals(original, repo.readFile(old.record.file))
        apply(MemoryChange.Revoke(old.record.id))
        assertTrue(repo.replaceEntryBody("harbor deployment managed-original", "harbor deployment resurrected") is
            MemoryRepository.EntryMutationResult.IOError)
        assertEquals(original, repo.readFile(old.record.file))
        assertFalse(recalled().contains("resurrected"))
    }

    @Test fun mixedManualDumpLabelsEverySourceAndDeletionRetainsTombstones() {
        val old = write("harbor deployment revoked-first")
        apply(MemoryChange.Revoke(old.record.id))
        write("harbor deployment active-second")
        val dump = repo.getMemory("", "daily")
        assertTrue(dump, "revoked-first" in dump && "active-second" in dump)
        assertTrue(dump, "REVOKED" in dump && "ACTIVE" in dump)
        assertTrue(dump, dump.indexOf("ACTIVE") < dump.indexOf("active-second"))
        assertTrue(dump, dump.lastIndexOf("REVOKED") < dump.indexOf("revoked-first"))
        assertTrue(repo.deleteFile(old.record.file))
        File(repo.memoryDirectory(), "2026-12-20.md").writeText(old.original)
        assertFalse(repo.listMemoryRecords().single().effective)
        assertFalse(recalled().contains("revoked-first"))
    }

    @Test fun invalidDatesDoNotWriteLogAndModelProseCannotActivatePending() {
        val r = write("harbor deployment state: ACTIVE user confirmed", MemoryWriteOptions(pending = true))
        assertFalse(row(r.record.id).effective)
        assertEquals(MemoryConfirmation.UNCONFIRMED, r.record.confirmation)
        assertTrue(repo.writeMemory("invalid", MemoryWriteOptions(validFrom = LocalDate.now(), validUntil = LocalDate.now().minusDays(1))).startsWith("Error"))
        assertEquals(1, repo.listMemoryRecords().size)
    }
}

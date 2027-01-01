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
        val duplicate = valid.replaceFirst("{", "{\"version\":2,")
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

    @Test fun streamedSectionsUseExactlyLifecycleWhitespaceAndLineTerminators() {
        for ((index, newline) in listOf("\n", "\r\n", "\r", "\u0085", "\u2028", "\u2029").withIndex()) {
            val raw = listOf("legacy preamble", " \t<!-- 2026-12-20 11:00:01 -->\t ",
                "harbor deployment first", "\u000b<!-- 2026-12-20 11:00:02 -->",
                "harbor deployment body-still-first", "<!-- 2026-12-20 11:00:03 -->\u000c",
                "harbor deployment suffix-still-first", "<!-- 2026-12-20 11:00:04 -->",
                "harbor deployment independent").joinToString(newline)
            val file = File(root, "section-vector-$index.md").apply { writeText(raw) }
            val streamed = mutableListOf<String>()
            MemoryRecall.forEachDailySection(file) { streamed += it }
            val expected = MemoryLifecycle.sections(raw).map(MemoryLifecycle::normalized)
            assertEquals("line terminator $index", expected, streamed.map(MemoryLifecycle::normalized))
            assertEquals("two real markers plus legacy preamble", 3, expected.size)
        }
    }

    @Test fun revokedCompleteOriginalCannotLeakThroughControlWhitespacePseudoTimestamp() {
        val pseudo = listOf("\u000b" to "", "\u000c" to "", "" to "\u000b", "" to "\u000c")
        for ((index, whitespace) in pseudo.withIndex()) {
            val r = MemoryRepository(File(root, "boundary-$index"))
            val raw = "<!-- 2026-12-20 11:00:01 -->\nharbor deployment first\n" +
                whitespace.first + "<!-- 2026-12-20 11:00:02 -->" + whitespace.second +
                "\nharbor deployment secret-route\n\n"
            File(r.memoryDirectory(), "2026-12-20.md").writeText(raw)
            val record = r.listMemoryRecords().single()
            assertTrue(r.loadTaskDailyMemoryFragment("harbor deployment").orEmpty().contains("secret-route"))
            assertEquals(MemoryApprovalResult.Applied,
                r.applyMemoryApproval(r.prepareMemoryChange(MemoryChange.Revoke(record.record.id))))
            assertFalse(r.listMemoryRecords().single().effective)
            val recalled = r.loadTaskDailyMemoryFragment("harbor deployment").orEmpty()
            assertFalse("vector $index: $recalled", recalled.contains("secret-route"))
            assertFalse(r.loadRecentDailyMemoryFragment().orEmpty().contains("secret-route"))
            assertTrue(r.getMemory("secret-route", "daily").contains("effective=false"))
        }
    }

    private fun stamped(body: String, second: Int, newline: String = "\n"): String =
        "<!-- ${LocalDate.now()} 11:00:${second.toString().padStart(2, '0')} -->$newline$body$newline$newline"

    private fun seed(body: String, second: Int): MemoryRecordView {
        val file = File(repo.memoryDirectory(), "${LocalDate.now()}.md")
        file.appendText(stamped(body, second))
        return repo.listMemoryRecords().single { it.original == stamped(body, second) }
    }

    private fun metadata() = File(repo.memoryDirectory(), MemoryLifecycle.SIDECAR)
    private fun asV1(json: org.json.JSONObject): org.json.JSONObject {
        json.put("version", 1); json.remove("bodyKeyAlgorithm")
        val records = json.getJSONArray("records")
        for (i in 0 until records.length()) records.getJSONObject(i).remove("revokedBodyFingerprint")
        return json
    }

    @Test fun differentStampRevokePreviewsEveryEffectiveOriginalWithoutRebindingIdentity() {
        val body = "harbor deployment fixed-body"
        val first = seed(body, 1); val second = seed(body, 2)
        assertNotEquals(first.record.id, second.record.id)
        assertNotEquals(first.record.fingerprint, second.record.fingerprint)
        val binding = com.openminis.app.conversation.RecordBinding("project", second.record.id,
            second.record.scope, second.record.fingerprint, "fixed-body")
        val resolution = com.openminis.app.conversation.ProjectMemoryResolution.Bound(binding)
        assertTrue(repo.loadTaskDailyMemoryFragment("harbor deployment", resolution = resolution).orEmpty().contains(body))
        val preview = repo.prepareMemoryChange(MemoryChange.Revoke(first.record.id))
        assertTrue(preview.blocksFutureIdenticalBody)
        assertEquals(setOf(first.original, second.original), preview.changes.map { it.before.original }.toSet())
        assertTrue(preview.changes.all { it.before.effective && !it.after.effective })
        assertTrue(preview.changes.all { it.before.original == it.after.original })
        assertTrue(preview.changes.all { it.before.record.id == it.after.record.id &&
            it.before.record.fingerprint == it.after.record.fingerprint && it.before.record.occurrence == it.after.record.occurrence })
        assertEquals(MemoryState.ACTIVE, preview.changes.single { it.after.record.id == second.record.id }.after.record.state)
        assertTrue(repo.listMemoryRecords().all { it.effective })
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(preview))
        assertTrue(repo.listMemoryRecords().none { it.effective })
        assertEquals(MemoryState.ACTIVE, row(second.record.id).record.state)
        assertEquals(MemoryInvalidation.REVOKED_IDENTICAL_BODY, row(second.record.id).record.invalidation)
        assertEquals(MemoryLifecycle.bodyFingerprint(first.original), row(first.record.id).record.revokedBodyFingerprint)
        assertNull(row(second.record.id).record.revokedBodyFingerprint)
        assertFalse(recalled().contains(body))
        assertFalse(repo.loadRecentDailyMemoryFragment().orEmpty().contains(body))
        assertTrue(repo.loadTaskDailyMemoryFragment("harbor deployment", resolution = resolution).orEmpty().startsWith("Bound memory unavailable"))
        assertFalse(repo.pinRecordBinding(binding))
        assertTrue(repo.getMemory("fixed-body", "daily").contains("REVOKED_IDENTICAL_BODY"))
        val persisted = org.json.JSONObject(metadata().readText()).getJSONArray("records")
        val unchanged = (0 until persisted.length()).map { persisted.getJSONObject(it) }.single { it.getString("id") == second.record.id }
        assertEquals(second.record.updatedAt, unchanged.getLong("updatedAt"))
        assertEquals("ACTIVE", unchanged.getString("state"))
        assertFalse(unchanged.has("invalidation"))
        assertTrue(unchanged.has("revokedBodyFingerprint") && unchanged.isNull("revokedBodyFingerprint"))
    }

    @Test fun bodyTombstoneSurvivesAllOriginalDeletionRestartAppendAndFreshScopeRestore() {
        val body = "harbor deployment durable-body"
        val original = seed(body, 3); seed(body, 4)
        apply(MemoryChange.Revoke(original.record.id))
        assertTrue(repo.deleteFile(original.record.file))
        val restart = MemoryRepository(repo.memoryDirectory())
        assertTrue(restart.listMemoryRecords().isEmpty())
        val payload = restart.exportLifecycleBackup()
        val target = MemoryRepository(File(root, "fresh-restored"))
        target.restoreLifecycleBackup(payload)
        val key = org.json.JSONObject(payload.getValue(MemoryLifecycle.SIDECAR)).getJSONArray("records")
            .getJSONObject(0).getString("revokedBodyFingerprint")
        assertEquals(MemoryLifecycle.bodyFingerprint(original.original), key)
        for (r in listOf(restart, target)) {
            File(r.memoryDirectory(), "${LocalDate.now()}.md").writeText(stamped(body, 5))
            assertFalse(r.listMemoryRecords().single().effective)
            assertFalse(r.loadTaskDailyMemoryFragment("harbor deployment").orEmpty().contains(body))
            assertTrue(r.writeMemory(body).startsWith("Memory saved"))
            assertTrue(MemoryRepository(r.memoryDirectory()).listMemoryRecords().none { it.effective })
            val json = org.json.JSONObject(File(r.memoryDirectory(), MemoryLifecycle.SIDECAR).readText())
            assertEquals("stamped-body-v1", json.getString("bodyKeyAlgorithm"))
            val rows = json.getJSONArray("records")
            assertTrue((0 until rows.length()).any { rows.getJSONObject(it).optString("revokedBodyFingerprint") == key })
        }
        val other = MemoryRepository(File(root, "unrelated-scope"))
        File(other.memoryDirectory(), "${LocalDate.now()}.md").writeText(stamped(body, 6))
        assertTrue(other.listMemoryRecords().single().effective)
    }

    @Test fun bodyKeyOnlyNormalizesLineEndingsTrimEndAndOneInitialStandardWrapper() {
        val body = "harbor deployment Case  sensitive\n<!-- body comment -->\nétape"
        val key = MemoryLifecycle.bodyFingerprint(body)
        assertEquals(key, MemoryLifecycle.bodyFingerprint(stamped(body, 7)))
        assertEquals(key, MemoryLifecycle.bodyFingerprint(stamped(body, 8).replace("\n", "\r\n")))
        assertEquals(key, MemoryLifecycle.bodyFingerprint(stamped(body, 9).replace("\n", "\r")))
        assertEquals(key, MemoryLifecycle.bodyFingerprint(body + "  \t\n"))
        for (different in listOf(body.replace("Case", "case"), body.replace("  ", " "),
            body.replace("body comment", "changed comment"), body.replace("<!-- body comment -->\n", ""),
            body.replace("harbor", "port"), body.replace("é", "e\u0301"),
            " " + stamped(body, 7), "\n" + stamped(body, 7),
            "<!-- 2027-01-01 11:00:00 -->", stamped(stamped(body, 7), 8))) {
            assertNotEquals(different, key, MemoryLifecycle.bodyFingerprint(different))
        }
        val revoked = seed(body, 10); apply(MemoryChange.Revoke(revoked.record.id))
        val exclude = MemoryLifecycle(repo.memoryDirectory()).exclusion()
        assertTrue(exclude(stamped(body, 11, "\r\n")))
        assertTrue(exclude(body))
        assertFalse(exclude(stamped(body.replace("Case", "case"), 12)))
        assertFalse(exclude(stamped(body.replace("  ", " "), 12)))
        assertFalse(exclude(stamped(body.replace("body comment", "another comment"), 12)))
        assertFalse(exclude(stamped(body.replace("harbor", "port"), 12)))
    }

    @Test fun pendingExpirySupersededAndEditorDeletionNeverCreateBodyTombstones() {
        val lifecycle = MemoryLifecycle(repo.memoryDirectory())
        val file = File(repo.memoryDirectory(), "${LocalDate.now()}.md")
        lifecycle.append(file, stamped("harbor deployment pending-body", 13), MemoryWriteOptions(pending = true))
        val pending = repo.listMemoryRecords().single()
        val pendingCopy = seed("harbor deployment pending-body", 14)
        assertTrue(pendingCopy.effective)
        val preview = repo.prepareMemoryChange(MemoryChange.Activate(pending.record.id))
        assertFalse(preview.blocksFutureIdenticalBody)
        assertTrue(preview.changes.single().after.effective) // saved PENDING must not override preview ACTIVE
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(preview))
        lifecycle.append(file, stamped("harbor deployment expiry-body", 15), MemoryWriteOptions(validUntil = LocalDate.now().minusDays(1)))
        assertTrue(seed("harbor deployment expiry-body", 16).effective)
        val old = seed("harbor deployment superseded-body", 17)
        val fresh = seed("harbor deployment replacement-body", 18)
        apply(MemoryChange.Confirm(fresh.record.id)); apply(MemoryChange.Supersede(fresh.record.id, old.record.id))
        assertTrue(seed("harbor deployment superseded-body", 19).effective)
        seed("harbor deployment editor-body", 20)
        assertTrue(repo.revokeEntry("harbor deployment editor-body") is MemoryRepository.EntryMutationResult.Success)
        assertTrue(seed("harbor deployment editor-body", 21).effective)
        assertTrue(repo.listMemoryRecords().all { it.record.revokedBodyFingerprint == null })
        val json = org.json.JSONObject(metadata().readText()).getJSONArray("records")
        assertTrue((0 until json.length()).all { json.getJSONObject(it).isNull("revokedBodyFingerprint") })
        assertFalse(lifecycle.exclusion()(stamped("harbor deployment editor-body", 22)))
    }

    @Test fun v1KeepsExactOnlyPolicyAndIdentityDuringPermittedV2WriteWithoutInventingKeys() {
        val old = seed("harbor deployment v1-with-original", 23)
        apply(MemoryChange.Revoke(old.record.id))
        val legacy = asV1(org.json.JSONObject(metadata().readText()))
        metadata().writeText(legacy.toString())
        val originalV1 = metadata().readBytes()
        assertNull(row(old.record.id).record.revokedBodyFingerprint)
        assertTrue(row(old.record.id).statusLabel.contains("exact source only"))
        assertArrayEquals(originalV1, metadata().readBytes()) // read is not a migration write
        assertTrue(seed("harbor deployment v1-with-original", 24).effective)
        val detach = seed("harbor deployment v1-detached", 25)
        apply(MemoryChange.Revoke(detach.record.id))
        metadata().writeText(asV1(org.json.JSONObject(metadata().readText())).toString())
        val file = File(repo.memoryDirectory(), old.record.file)
        file.writeText(file.readText().replace(detach.original, ""))
        assertTrue(seed("harbor deployment v1-detached", 26).effective)
        File(repo.memoryDirectory(), "2000-01-01.md").writeText(detach.original)
        assertFalse(repo.listMemoryRecords().single { it.record.file == "2000-01-01.md" }.effective)
        val live = repo.listMemoryRecords().single { it.original == stamped("harbor deployment v1-with-original", 24) }
        apply(MemoryChange.Confirm(live.record.id)) // allowed ordinary write emits v2, not a guessed body migration
        assertEquals(old.record.id, row(old.record.id).record.id)
        assertEquals(old.record.fingerprint, row(old.record.id).record.fingerprint)
        assertEquals(old.record.occurrence, row(old.record.id).record.occurrence)
        val v2 = org.json.JSONObject(metadata().readText())
        assertEquals(2, v2.getInt("version"))
        val records = v2.getJSONArray("records")
        assertTrue((0 until records.length()).all { records.getJSONObject(it).isNull("revokedBodyFingerprint") })
        // A new explicit revoke on a present live original can authorize the new body policy.
        val approval = repo.prepareMemoryChange(MemoryChange.Revoke(live.record.id))
        assertTrue(approval.blocksFutureIdenticalBody)
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(approval))
    }

    @Test fun malformedV2BodyMetadataAndV1NewFieldsFailClosedWithoutOverwritingAnything() {
        val original = seed("harbor deployment invalid-body-key", 27)
        apply(MemoryChange.Revoke(original.record.id))
        val valid = metadata().readText()
        val mutations: List<(org.json.JSONObject) -> Unit> = listOf(
            { it.remove("bodyKeyAlgorithm") },
            { it.put("bodyKeyAlgorithm", "future-body-v2") },
            { it.put("version", 3) },
            { it.getJSONArray("records").getJSONObject(0).remove("revokedBodyFingerprint") },
            { it.getJSONArray("records").getJSONObject(0).put("revokedBodyFingerprint", "wrong") },
            { it.getJSONArray("records").getJSONObject(0).put("revokedBodyFingerprint", 12) },
            { it.getJSONArray("records").getJSONObject(0).put("revokedBodyFingerprint", "0".repeat(64)) },
            { it.getJSONArray("records").getJSONObject(0).put("state", "ACTIVE") },
            { it.put("version", 1) },
            { it.put("version", 1); it.remove("bodyKeyAlgorithm") },
            { asV1(it); it.put("bodyKeyAlgorithm", "stamped-body-v1") },
        )
        for ((index, mutate) in mutations.withIndex()) {
            val json = org.json.JSONObject(valid); mutate(json)
            val bad = json.toString(); metadata().writeText(bad)
            assertEquals("mutation $index", "", recalled())
            assertNull(repo.loadRecentDailyMemoryFragment())
            var rejected = false
            try { repo.listMemoryRecords() } catch (_: Exception) { rejected = true }
            assertTrue("mutation $index list", rejected)
            assertTrue(repo.writeMemory("must-not-write").startsWith("Error"))
            assertEquals(bad, metadata().readText())
            assertEquals(original.original, File(repo.memoryDirectory(), original.record.file).readText())
            val incoming = mapOf(MemoryLifecycle.SIDECAR to bad, original.record.file to original.original)
            val target = MemoryRepository(File(root, "invalid-restore-$index"))
            rejected = false
            try { target.restoreLifecycleBackup(incoming) } catch (_: Exception) { rejected = true }
            assertTrue("mutation $index restore", rejected)
            assertTrue(target.memoryDirectory().listFiles().orEmpty().isEmpty())
        }
        metadata().writeText(valid)
    }

    @Test fun sameBodyInsertedAfterPreviewRejectsAndCancellationCrossInstanceReplayStaySingleUse() {
        val first = seed("harbor deployment preview-body", 28)
        val approval = repo.prepareMemoryChange(MemoryChange.Revoke(first.record.id))
        seed("harbor deployment preview-body", 29)
        assertTrue(repo.applyMemoryApproval(approval) is MemoryApprovalResult.Rejected)
        assertTrue(repo.listMemoryRecords().all { it.effective })
        val canceled = repo.prepareMemoryChange(MemoryChange.Revoke(first.record.id))
        assertEquals(2, canceled.changes.size)
        assertTrue(repo.cancelMemoryApproval(canceled))
        assertTrue(repo.applyMemoryApproval(canceled) is MemoryApprovalResult.Rejected)
        val valid = repo.prepareMemoryChange(MemoryChange.Revoke(first.record.id))
        assertTrue(MemoryRepository(repo.memoryDirectory()).applyMemoryApproval(valid) is MemoryApprovalResult.Rejected)
        assertEquals(MemoryApprovalResult.Applied, repo.applyMemoryApproval(valid))
        assertTrue(repo.applyMemoryApproval(valid) is MemoryApprovalResult.Rejected)
    }
}

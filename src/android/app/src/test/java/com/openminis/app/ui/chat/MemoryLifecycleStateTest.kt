package com.openminis.app.ui.chat

import com.openminis.app.ProductionSources
import com.openminis.app.conversation.TurnScope
import com.openminis.app.data.repository.MemoryApprovalResult
import com.openminis.app.data.repository.MemoryChange
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.data.repository.MemoryState
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Real state gate/repository tests; source assertions below are drift guards, not UI tests. */
class MemoryLifecycleStateTest {
    private val root = Files.createTempDirectory("memory-ui-approval").toFile()
    private val repo = MemoryRepository(root.resolve("memory"))
    private val scope = TurnScope("session", "project", 4L)
    private var now = 1_000L
    private val gate = MemoryLifecycleApprovalGate { now }
    private val cancelled = AtomicInteger()
    private val applied = AtomicInteger()
    private val row by lazy {
        assertTrue(repo.writeMemory("harbor deployment original-route").startsWith("Memory saved"))
        repo.listMemoryRecords().single()
    }
    @After fun cleanup() { gate.close(); root.deleteRecursively() }

    private fun candidate(): PendingMemoryLifecycle {
        val approval = repo.prepareMemoryChange(MemoryChange.Revoke(row.record.id))
        return PendingMemoryLifecycle(MemoryLifecyclePreview(scope, approval, now),
            apply = { applied.incrementAndGet(); repo.applyMemoryApproval(approval) },
            cancel = { cancelled.incrementAndGet(); repo.cancelMemoryApproval(approval) })
    }
    private fun install(): PendingMemoryLifecycle {
        val ticket = requireNotNull(gate.begin())
        return candidate().also { assertTrue(gate.install(ticket, it)) }
    }
    private fun active() = repo.listMemoryRecords().single().record.state == MemoryState.ACTIVE

    @Test fun approvedPreviewConsumesOriginalRepositoryCapabilityOnlyOnce() {
        val pending = install()
        assertTrue(active())
        val consumed = gate.consume(pending.preview)
        assertSame(pending, consumed)
        assertNull(gate.consume(pending.preview))
        assertEquals(MemoryApprovalResult.Applied, gate.execute(consumed!!))
        assertFalse(active())
        assertTrue(repo.applyMemoryApproval(pending.preview.approval) is MemoryApprovalResult.Rejected)
    }

    @Test fun clearInvalidatesVisibleAndInFlightPreparation() {
        val ticket = requireNotNull(gate.begin())
        val preparing = candidate()
        gate.clear()
        assertFalse(gate.install(ticket, preparing))
        assertTrue(repo.applyMemoryApproval(preparing.preview.approval) is MemoryApprovalResult.Rejected)
        assertTrue(active())
        val shown = install()
        gate.clear()
        assertNull(gate.consume(shown.preview))
        assertTrue(repo.applyMemoryApproval(shown.preview.approval) is MemoryApprovalResult.Rejected)
    }

    @Test fun newerRequestRejectsLateOlderResultWithoutDroppingCurrentPreview() {
        val oldTicket = requireNotNull(gate.begin())
        val old = candidate()
        val newTicket = requireNotNull(gate.begin())
        val current = candidate()
        assertTrue(gate.install(newTicket, current))
        assertFalse(gate.install(oldTicket, old))
        gate.clear(old.preview)
        assertSame(current, gate.consume(current.preview))
        current.cancel()
        assertTrue(active())
    }

    @Test fun previewIdentityCannotBeReconstructedFromSameFields() {
        val shown = install()
        val forged = MemoryLifecyclePreview(shown.preview.scope, shown.preview.approval, shown.preview.createdAt)
        assertNull(gate.consume(forged))
        assertSame(shown, gate.consume(shown.preview))
        shown.cancel()
        assertTrue(active())
    }

    @Test fun expiredAndClockReversedApprovalsAreCancelled() {
        val old = install()
        now += MEMORY_LIFECYCLE_APPROVAL_TTL_MILLIS + 1L
        assertNull(gate.consume(old.preview))
        assertTrue(repo.applyMemoryApproval(old.preview.approval) is MemoryApprovalResult.Rejected)
        val reversed = install()
        now--
        assertNull(gate.consume(reversed.preview))
        assertTrue(repo.applyMemoryApproval(reversed.preview.approval) is MemoryApprovalResult.Rejected)
        assertTrue(active())
    }

    @Test fun expiryBoundaryIsInclusiveAndLateInstallIsRejected() {
        val exact = install()
        now += MEMORY_LIFECYCLE_APPROVAL_TTL_MILLIS
        assertSame(exact, gate.consume(exact.preview))
        exact.cancel()
        val ticket = requireNotNull(gate.begin())
        val delayed = candidate()
        now += MEMORY_LIFECYCLE_APPROVAL_TTL_MILLIS + 1L
        assertFalse(gate.install(ticket, delayed))
        assertTrue(repo.applyMemoryApproval(delayed.preview.approval) is MemoryApprovalResult.Rejected)
    }

    @Test fun closingGatePermanentlyRejectsPendingAndFutureRequests() {
        val ticket = requireNotNull(gate.begin())
        val delayed = candidate()
        gate.close()
        assertFalse(gate.install(ticket, delayed))
        assertNull(gate.begin())
        gate.close()
        assertTrue(active())
    }

    @Test fun preparationTicketIsSingleUse() {
        val ticket = requireNotNull(gate.begin())
        val current = candidate()
        assertTrue(gate.install(ticket, current))
        val replay = candidate()
        assertFalse(gate.install(ticket, replay))
        assertSame(current, gate.consume(current.preview))
        current.cancel()
        assertTrue(active())
    }

    @Test fun racingConsumersCannotApplyTwice() {
        val shown = install()
        val start = CountDownLatch(1)
        val workers = (1..12).map {
            thread {
                start.await()
                gate.consume(shown.preview)?.let { pending ->
                    try { assertEquals(MemoryApprovalResult.Applied, gate.execute(pending)) }
                    finally { gate.release(pending) }
                }
            }
        }
        start.countDown()
        workers.forEach { it.join() }
        assertEquals(1, applied.get())
        assertFalse(active())
    }

    @Test fun clearAfterClickBeforeIoApplyStillCancelsTheWrite() {
        val shown = install()
        val waiting = requireNotNull(gate.consume(shown.preview))
        gate.clear(shown.preview)
        assertTrue(gate.execute(waiting) is MemoryApprovalResult.Rejected)
        assertEquals(0, applied.get())
        assertTrue(active())
    }

    @Test fun supersedingRequestAndTimeoutAlsoInvalidateAnAlreadyClaimedPreview() {
        val first = install()
        val old = requireNotNull(gate.consume(first.preview))
        val next = install()
        assertTrue(gate.execute(old) is MemoryApprovalResult.Rejected)
        val waiting = requireNotNull(gate.consume(next.preview))
        now += MEMORY_LIFECYCLE_APPROVAL_TTL_MILLIS + 1L
        assertTrue(gate.execute(waiting) is MemoryApprovalResult.Rejected)
        assertEquals(0, applied.get())
        assertTrue(active())
    }

    @Test fun aClaimedApprovalExecutesAtMostOnceAndReleaseIsIdempotent() {
        val shown = install()
        val waiting = requireNotNull(gate.consume(shown.preview))
        assertEquals(MemoryApprovalResult.Applied, gate.execute(waiting))
        assertTrue(gate.execute(waiting) is MemoryApprovalResult.Rejected)
        gate.release(waiting)
        gate.release(waiting)
        assertEquals(1, applied.get())
        assertFalse(active())
    }

    @Test fun applicationShellHasExplicitCloseScopeAndForegroundGuards() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val prepare = vm.substringAfter("internal suspend fun prepareMemoryLifecycle(")
            .substringBefore("internal suspend fun confirmMemoryLifecycle(")
        for (required in listOf("memoryLifecycleApprovals.begin()", "memoryLifecycleApprovals.install(ticket, pending)",
            "if (!memoryAllowed(scope)) return null", "if (!installed) candidate?.cancel?.invoke()"))
            assertTrue(required, required in prepare)
        val confirm = vm.substringAfter("internal suspend fun confirmMemoryLifecycle(")
            .substringBefore("internal suspend fun saveMemoryFile(")
        assertEquals(2, Regex("memoryAllowed\\(scope\\)").findAll(confirm).count())
        assertTrue("withMemory(scope) { memoryLifecycleApprovals.execute(pending) }" in confirm)
        assertTrue("memoryLifecycleApprovals.release(pending)" in confirm)
        assertTrue("memoryLifecycleApprovals.close()" in vm.substringAfter("override fun onCleared()"))
        assertTrue("discardMemoryLifecycle()" in vm.substringAfter("private fun toggleMemoryEnabled()")
            .substringBefore("viewModelScope.launch"))
        assertTrue("discardMemoryLifecycle()" in vm.substringAfter("private fun refreshProjectContext(")
            .substringBefore("pendingProjectId = projectId"))
        val ext = ProductionSources.read("ui/chat/ChatViewModelUiStateExt.kt")
        assertTrue("discardMemoryLifecycle()" in ext.substringAfter("internal fun ChatViewModel.dismissMemorySheet()")
            .substringBefore("internal fun ChatViewModel.addAttachment"))
        val panel = ProductionSources.read("ui/chat/MemoryLifecyclePanel.kt")
        for (required in listOf("Lifecycle.Event.ON_PAUSE", "Lifecycle.Event.ON_STOP", "Lifecycle.Event.ON_DESTROY",
            "vm.discardMemoryLifecycle(shown)", "change.before.original", "current.approval.changes", "reviewed && !busy"))
            assertTrue(required, required in panel)
    }
}

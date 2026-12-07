package com.openminis.app.tools

import com.openminis.app.ui.subagent.SubagentDocumentOperation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

/** Real coroutine probes: a UI collector is disposable, its retained owner/job is not. */
class SubagentDocumentOperationTest {
    @Test fun `worker finishes while old composition is gone and new collector receives result once`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val operation = SubagentDocumentOperation<String>(owner)
            val gate = CompletableDeferred<Unit>()
            var delivered = 0
            val oldComposition = launch { operation.state.collect { if (it.completion != null) delivered++ } }
            yield()
            val job = operation.start { gate.await(); "imported draft" }!!
            assertTrue(operation.state.value.busy)
            assertNull(operation.start { "must not start twice" })
            oldComposition.cancel()
            gate.complete(Unit)
            job.join()
            assertEquals(0, delivered)
            assertFalse(operation.state.value.busy)
            val completion = operation.state.value.completion!!
            assertEquals("imported draft", (completion.outcome as SubagentDocumentOperation.Outcome.Success).value)
            // A new composition can observe state without any replay channel or rerunning the IO.
            val recreatedComposition = launch {
                operation.state.collect { state ->
                    state.completion?.let { delivered++; operation.consume(it.id) }
                }
            }
            yield()
            recreatedComposition.cancel()
            assertEquals(1, delivered)
            assertNull(operation.state.value.completion)
            operation.consume(completion.id)
            assertNull(operation.state.value.completion)
        } finally { owner.cancel() }
    }

    @Test fun `failed document write stays pending until consumed then a retry is possible`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val operation = SubagentDocumentOperation<Unit>(owner)
            operation.start { throw java.io.IOException("write failed") }!!.join()
            val failed = operation.state.value.completion!!
            assertTrue(failed.outcome is SubagentDocumentOperation.Outcome.Failure)
            assertNull(operation.start { })
            operation.consume(failed.id)
            operation.start { }!!.join()
            val success = operation.state.value.completion!!
            assertTrue(success.outcome is SubagentDocumentOperation.Outcome.Success)
            operation.consume(failed.id) // stale callback must not consume a different request
            assertEquals(success.id, operation.state.value.completion!!.id)
        } finally { owner.cancel() }
    }

    @Test fun `cancelled work never becomes a successful document export`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val operation = SubagentDocumentOperation<Unit>(owner)
            val job = operation.start { CompletableDeferred<Unit>().await() }!!
            job.cancel()
            job.join()
            assertEquals(SubagentDocumentOperation.Outcome.Cancelled, operation.state.value.completion!!.outcome)
            assertFalse(operation.state.value.busy)
        } finally { owner.cancel() }
    }

    @Test fun `different retained owners do not deliver another runs result`() = runBlocking {
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val first = SubagentDocumentOperation<String>(owner)
            val second = SubagentDocumentOperation<String>(owner)
            first.start { "run A" }!!.join()
            assertNull(second.state.value.completion)
            second.start { "run B" }!!.join()
            first.consume(first.state.value.completion!!.id)
            assertEquals("run B", (second.state.value.completion!!.outcome as SubagentDocumentOperation.Outcome.Success).value)
        } finally { owner.cancel() }
    }
}

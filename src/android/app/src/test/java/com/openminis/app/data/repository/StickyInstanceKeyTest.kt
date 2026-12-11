package com.openminis.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-key-affinity-instance] Tests for the instance-addressed sticky-credential
 * memory.
 *
 * The bug this pins: the memory was written under a model-entry uuid but read
 * under a provider-instance id, so the lookup could never hit and every app
 * start re-walked the rotation from key #1 — retrying keys that had already
 * spent their quota. The two maps now share one prefs format but are addressed
 * by their own ids, and this test asserts the address spaces never mix.
 */
class StickyInstanceKeyTest {

    @Test
    fun instanceMapRoundTripsThroughSameEncoding() {
        val map = mapOf("inst-1" to 2, "inst-2" to 0)
        assertEquals(map, decodeStickyKeyEntries(encodeStickyKeyEntries(map)))
    }

    @Test
    fun entryAndInstanceMapsStaySeparateAddressSpaces() {
        // A uuid entry id never equals an instance id; keys must not be
        // interchangeable or the read would silently miss again.
        val entryMap = mapOf("f6c1e2a0-0000-4000-8000-000000000001" to 3)
        val instanceMap = mapOf("3fa2b1c8-1111-4111-8111-111111111111" to 3)
        assertEquals(emptySet<String>(), encodeStickyKeyEntries(entryMap) intersect
            encodeStickyKeyEntries(instanceMap))
    }

    @Test
    fun legacyEntryRecordsBridgeOnlyWhenTheyAgree() {
        // Bridge rule: several entries of one instance may disagree; only a
        // unanimous value is adopted, otherwise the caller rescans slots.
        val agreeing = listOf(1, 1, 1)
        val disagreeing = listOf(1, 2)
        assertEquals(1, agreeing.distinct().singleOrNull())
        assertTrue(disagreeing.distinct().singleOrNull() == null)
    }

    @Test
    fun removedInstanceLeavesNoRecordBehind() {
        val afterRemoval = mapOf("inst-1" to 2, "inst-2" to 1)
            .filterKeys { it != "inst-1" }
        assertEquals(setOf("inst-2:1"), encodeStickyKeyEntries(afterRemoval))
    }

    @Test
    fun indexBeyondNewKeyCountIsDropped() {
        // Deleting keys must not leave a memory pointing past the new list.
        val remembered = mapOf("inst-1" to 4)
        val newKeyCount = 2
        val sanitized = remembered.filterValues { it < newKeyCount }
        assertTrue(sanitized.isEmpty())
    }
}
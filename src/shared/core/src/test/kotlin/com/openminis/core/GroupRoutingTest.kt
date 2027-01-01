package com.openminis.core

import com.openminis.core.GroupRouting.Member
import com.openminis.core.GroupRouting.Strategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GroupRoutingTest {
    private val members = listOf(Member("a"), Member("b", 0), Member("c", 0), Member("d", 2))
    private val ids = members.map { it.id }

    @Test fun strategyWireNamesAreExact() {
        assertEquals(Strategy.FALLBACK, Strategy.parse("fallback"))
        assertEquals(Strategy.LOAD_BALANCE, Strategy.parse("loadBalance"))
        assertEquals(Strategy.CHEAPEST_FIRST, Strategy.parse("cheapestFirst"))
        assertNull(Strategy.parse("LOAD_BALANCE"))
        assertNull(Strategy.parse(""))
    }

    @Test fun emptyAndSingletonGroups() {
        for (strategy in Strategy.entries) {
            assertNull(GroupRouting.select(strategy, emptyList(), "a", "b"))
            assertEquals("a", GroupRouting.select(strategy, members.take(1), stickyId = "a"))
            for (group in listOf(emptyList(), listOf("a"))) {
                assertEquals(emptyList<String>(), GroupRouting.fallbackOrder(strategy, group, "a", "m", { null }))
            }
        }
    }

    @Test fun preferenceOverridesStrategyEvenWhenBindingIsStale() {
        for (strategy in Strategy.entries) {
            assertEquals("d", GroupRouting.select(strategy, members, "d", "a"))
            assertEquals("a", GroupRouting.select(strategy, members, "stale", "a"))
        }
    }

    @Test fun onlyLoadBalanceRotatesAfterStickyMember() {
        assertEquals("a", GroupRouting.select(Strategy.FALLBACK, members, stickyId = "b"))
        assertEquals("c", GroupRouting.select(Strategy.LOAD_BALANCE, members, stickyId = "b"))
        for (sticky in listOf("d", "missing", null)) {
            assertEquals("a", GroupRouting.select(Strategy.LOAD_BALANCE, members, stickyId = sticky))
        }
    }

    @Test fun activeEntryWinsOverDuplicateModelAndOrderWraps() {
        for (strategy in listOf(Strategy.FALLBACK, Strategy.LOAD_BALANCE)) {
            val models = mapOf("b" to "same", "c" to "same")
            fun order(active: String?, model: String) =
                GroupRouting.fallbackOrder(strategy, ids, active, model, models::get)
            assertEquals(listOf("d", "a", "b"), order("c", "same"))
            assertEquals(listOf("c", "d", "a"), order("stale", "same"))
            assertEquals(listOf("b", "c", "d"), order(null, "unknown"))
        }
    }

    @Test fun cheapestIsStableWithUnknownCostsLastAndOnlyActiveSkipped() {
        val strategy = Strategy.CHEAPEST_FIRST
        val costs = members.associate { it.id to it.costTier }
        assertEquals("b", GroupRouting.select(strategy, members, stickyId = "b"))
        fun order(active: String?) = GroupRouting.fallbackOrder(strategy, ids, active, "same", { "same" }, costs::get)
        assertEquals(listOf("b", "c", "d", "a"), order(null))
        assertEquals(listOf("c", "d", "a"), order("b"))
    }
}

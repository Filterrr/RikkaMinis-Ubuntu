package com.openminis.app.data.routing

import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ModelGroup
import com.openminis.app.data.model.RoutingStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for GroupRouter (Phase 1) — behavior snapshot of the
 * selection / fallback-ordering decisions extracted from ChatViewModel, plus
 * the pure MemberHealth semantics. Zero Android dependencies; time driven by
 * an injectable clock.
 */
class GroupRouterTest {

    // ─── helpers ───────────────────────────────────────────────────────────

    private fun member(id: String, modelId: String = "model-$id", costTier: Int? = null) = ModelEntry(
        providerInstanceId = "inst-$id",
        baseModel = LLMModel(modelId, "Model $id", "Test"),
        // ModelEntry.id is derived from uuid — must pin it so select() returns
        // the id the tests assert on (default uuid would be a random UUID).
        uuid = id,
        costTier = costTier,
    )

    private fun group(vararg ids: String, strategy: RoutingStrategy = RoutingStrategy.fallback) = ModelGroup(
        id = "g1",
        name = "Test Group",
        memberEntryIds = ids.toMutableList(),
        strategy = strategy,
    )

    private fun routerWithClock(nowMs: () -> Long = { 1000L }) = GroupRouter(clock = nowMs)

    // ─── multi-credential group eligibility ────────────────────────────────

    @Test fun multiKey_keyZeroFailures_doNotHideHealthySiblingFromSelection() {
        for (outcome in listOf(RouteOutcome.QuotaExhausted, RouteOutcome.AuthError, RouteOutcome.RateLimited(5_000L))) {
            val router = routerWithClock()
            router.recordResult(router.routeId("a", 0), outcome)
            assertEquals(1, router.preferredCredential("a", 2))
            assertTrue(router.isEntryUsable("a", 2))
            assertEquals("a", router.select(group("a"), listOf(member("a")), keyCountOf = { 2 }))
        }
    }

    @Test fun multiKey_endpointCircuit_mustBlockHealthySibling() {
        val router = routerWithClock()
        repeat(GroupRouter.CIRCUIT_FAILURE_THRESHOLD) {
            router.recordResult("a", RouteOutcome.ServerError)
        }
        assertFalse(router.isEntryUsable("a", 2))
    }

    private fun usableFallbacks(router: GroupRouter, keyCount: Int): List<String> =
        router.fallbackOrder(group("primary", "a"), "primary", "model-primary", { "model-$it" })
            .filter { router.isEntryUsable(it, keyCount) }

    @Test fun multiKey_fallbackAcceptsHealthySiblingForEachKeyZeroFailure() {
        for (outcome in listOf(RouteOutcome.QuotaExhausted, RouteOutcome.AuthError, RouteOutcome.RateLimited(5_000L))) {
            val router = routerWithClock()
            router.recordResult(router.routeId("a", 0), outcome)
            assertEquals(listOf("a"), usableFallbacks(router, 2))
            assertEquals(1, router.preferredCredential("a", 2))
        }
    }

    @Test fun multiKey_allCredentialsFail_selectionAndFallbackSkipUntilCooldownExpires() {
        var now = 1_000L
        val router = routerWithClock { now }
        router.recordResult(router.routeId("a", 0), RouteOutcome.QuotaExhausted)
        router.recordResult(router.routeId("a", 1), RouteOutcome.RateLimited(5_000L))
        assertNull(router.select(group("a"), listOf(member("a")), keyCountOf = { 2 }))
        assertTrue(usableFallbacks(router, 2).isEmpty())
        now = 5_999L
        assertFalse(router.isEntryUsable("a", 2))
        now = 6_000L
        assertEquals("a", router.select(group("a"), listOf(member("a")), keyCountOf = { 2 }))
        assertEquals(listOf("a"), usableFallbacks(router, 2))
        assertEquals(1, router.preferredCredential("a", 2))
        assertEquals(MemberHealth.Exhausted, router.healthOf("a"))
    }

    @Test fun multiKey_endpointCircuitSkipsWholeMemberAndRecoversAtExpiry() {
        var now = 1_000L
        val router = routerWithClock { now }
        repeat(GroupRouter.CIRCUIT_FAILURE_THRESHOLD - 1) {
            router.recordEndpointResult("a", RouteOutcome.ServerError)
            assertTrue(router.isEntryUsable("a", 2))
        }
        router.recordEndpointResult("a", RouteOutcome.ServerError)
        assertFalse(router.isEntryUsable("a", 2))
        assertNull(router.select(group("a"), listOf(member("a")), keyCountOf = { 2 }))
        assertTrue(usableFallbacks(router, 2).isEmpty())
        now += GroupRouter.CIRCUIT_OPEN_MS - 1
        assertFalse(router.isEntryUsable("a", 2))
        now++
        assertEquals("a", router.select(group("a"), listOf(member("a")), keyCountOf = { 2 }))
        assertEquals(listOf("a"), usableFallbacks(router, 2))
        router.recordEndpointResult("a", RouteOutcome.ServerError)
        assertFalse(router.isEntryUsable("a", 2))
        router.recordEndpointResult("a", RouteOutcome.Success)
        router.recordEndpointResult("a", RouteOutcome.ServerError)
        assertTrue(router.isEntryUsable("a", 2)) // Success resets the counter.
    }

    @Test fun multiKey_endpointHealthDoesNotOverwriteKeyZeroOrGetClearedByCredentialSuccess() {
        val router = routerWithClock()
        router.recordResult(router.routeId("a", 0), RouteOutcome.QuotaExhausted)
        repeat(GroupRouter.CIRCUIT_FAILURE_THRESHOLD) {
            router.recordEndpointResult("a", RouteOutcome.ServerError)
        }
        router.recordResult(router.routeId("a", 1), RouteOutcome.Success)
        assertFalse(router.isEntryUsable("a", 2))
        assertEquals(MemberHealth.Exhausted, router.healthOf("a"))
        router.recordEndpointResult("a", RouteOutcome.Success)
        assertTrue(router.isEntryUsable("a", 2))
        assertEquals(1, router.preferredCredential("a", 2))
        assertEquals(MemberHealth.Exhausted, router.healthOf("a"))
    }

    @Test fun multiKey_mixedMemberCountsRespectStrategiesAndPreferredBinding() {
        for (strategy in RoutingStrategy.values()) {
            val router = routerWithClock()
            router.recordResult("a", RouteOutcome.AuthError)
            router.recordResult("b", RouteOutcome.AuthError)
            val members = listOf(member("a", costTier = 0), member("b", costTier = 1))
            val counts: (ModelEntry) -> Int = { if (it.id == "a") 2 else 1 }
            assertEquals("a", router.select(group("a", "b", strategy = strategy), members,
                preferredEntryId = "b", keyCountOf = counts))
        }
    }

    @Test fun defaultSingleKeySelectionAndFallbackRetainLegacyBehavior() {
        val router = routerWithClock()
        router.recordResult("a", RouteOutcome.AuthError)
        assertNull(router.select(group("a"), listOf(member("a"))))
        assertTrue(usableFallbacks(router, 1).isEmpty())
        assertFalse(router.isEntryUsable("a", 0))
        router.clearHealth()
        repeat(GroupRouter.CIRCUIT_FAILURE_THRESHOLD) {
            router.recordEndpointResult("a", RouteOutcome.ServerError)
        }
        assertFalse(router.isUsable("a"))
        assertNull(router.select(group("a"), listOf(member("a"))))
        router.clearHealth()
        assertEquals("a", router.select(group("a"), listOf(member("a"))))
    }

    // ─── select: fallback strategy ─────────────────────────────────────────

    @Test fun fallbackStrategy_returnsFirstMember() {
        val router = routerWithClock()
        val g = group("a", "b", "c")
        assertEquals("a", router.select(g, listOf(member("a"), member("b"), member("c"))))
    }

    @Test fun fallbackStrategy_preferredEntry_isHonoredWhenPresent() {
        val router = routerWithClock()
        val g = group("a", "b", "c")
        val members = listOf(member("a"), member("b"), member("c"))
        assertEquals("b", router.select(g, members, preferredEntryId = "b"))
    }

    @Test fun fallbackStrategy_preferredEntry_absent_fallsBackToFirst() {
        val router = routerWithClock()
        val g = group("a", "b", "c")
        // preferred id no longer in the (enabled) members — session proceeds on first
        assertEquals("a", router.select(g, listOf(member("a"), member("b")), preferredEntryId = "z"))
    }

    @Test fun select_emptyMembers_returnsNull() {
        val router = routerWithClock()
        assertNull(router.select(group("a"), emptyList()))
    }

    // ─── select: loadBalance rotation ──────────────────────────────────────

    @Test fun loadBalance_rotatesOneStepPastStickyAnchor() {
        val router = routerWithClock()
        val g = group("a", "b", "c", strategy = RoutingStrategy.loadBalance)
        val members = listOf(member("a"), member("b"), member("c"))
        // anchor b -> next is c
        assertEquals("c", router.select(g, members, stickyEntryId = "b"))
        // anchor c -> next is a (wraps)
        assertEquals("a", router.select(g, members, stickyEntryId = "c"))
    }

    @Test fun loadBalance_noAnchor_startsAtFirst() {
        val router = routerWithClock()
        val g = group("a", "b", "c", strategy = RoutingStrategy.loadBalance)
        // stickyEntryId null -> indexOfFirst = -1 -> (-1 + 1) % 3 = 0
        assertEquals("a", router.select(g, listOf(member("a"), member("b"), member("c"))))
    }

    @Test fun loadBalance_anchorNotInMembers_startsAtFirst() {
        val router = routerWithClock()
        val g = group("a", "b", "c", strategy = RoutingStrategy.loadBalance)
        val members = listOf(member("a"), member("b"), member("c"))
        assertEquals("a", router.select(g, members, stickyEntryId = "ghost"))
    }

    @Test fun loadBalance_preferredEntry_takesPrecedence() {
        val router = routerWithClock()
        val g = group("a", "b", "c", strategy = RoutingStrategy.loadBalance)
        val members = listOf(member("a"), member("b"), member("c"))
        // explicit pick wins over rotation
        assertEquals("b", router.select(g, members, preferredEntryId = "b", stickyEntryId = "a"))
    }

    // ─── fallbackOrder ─────────────────────────────────────────────────────

    @Test fun fallbackOrder_startsAfterActiveEntry_cycles() {
        val router = routerWithClock()
        val g = group("a", "b", "c", "d")
        assertEquals(
            listOf("c", "d", "a"),
            router.fallbackOrder(g, activeEntryId = "b", primaryModelId = "m", modelIdOf = { null }),
        )
    }

    @Test fun fallbackOrder_activeAtEnd_wrapsToStart() {
        val router = routerWithClock()
        val g = group("a", "b", "c")
        assertEquals(
            listOf("a", "b"),
            router.fallbackOrder(g, activeEntryId = "c", primaryModelId = "m", modelIdOf = { null }),
        )
    }

    @Test fun fallbackOrder_activeNotInGroup_modelIdMatchAnchors() {
        val router = routerWithClock()
        val g = group("a", "b", "c")
        // active entry "x" not in group; modelId "model-b" matches entry b
        val modelIdOf: (String) -> String? = { id -> "model-$id" }
        assertEquals(
            listOf("c", "a"),
            router.fallbackOrder(g, activeEntryId = "x", primaryModelId = "model-b", modelIdOf = modelIdOf),
        )
    }

    @Test fun fallbackOrder_noAnchorNoMatch_startsFromIndexOne() {
        val router = routerWithClock()
        val g = group("a", "b", "c")
        assertEquals(
            listOf("b", "c"),
            router.fallbackOrder(g, activeEntryId = null, primaryModelId = "unknown", modelIdOf = { null }),
        )
    }

    @Test fun fallbackOrder_singleMemberGroup_empty() {
        val router = routerWithClock()
        val g = group("a")
        assertTrue(router.fallbackOrder(g, activeEntryId = "a", primaryModelId = "m", modelIdOf = { null }).isEmpty())
    }

    // ─── health transitions (Phase 2: recordResult demotes/promotes) ──────

    @Test fun noHealthRecorded_alwaysUsable() {
        val router = routerWithClock()
        assertTrue(router.isUsable("any-entry"))
        assertEquals(MemberHealth.Healthy, router.healthOf("any-entry"))
    }

    @Test fun rateLimited_recorded_becomesCoolingWithRetryAfter() {
        var now = 1000L
        val router = routerWithClock { now }
        router.recordResult("a", RouteOutcome.RateLimited(retryAfterMs = 300_000))
        assertEquals(MemberHealth.Cooling(untilMs = 301_000L), router.healthOf("a"))
        assertFalse(router.isUsable("a"))
        now = 301_000L
        assertTrue(router.isUsable("a"))          // cooldown expired -> auto recovery
    }

    @Test fun rateLimited_withoutRetryAfter_usesDefaultCooldown() {
        var now = 1000L
        val router = routerWithClock { now }
        router.recordResult("a", RouteOutcome.RateLimited(retryAfterMs = null))
        assertEquals(
            MemberHealth.Cooling(untilMs = 1000L + GroupRouter.RATE_LIMIT_COOLDOWN_DEFAULT_MS),
            router.healthOf("a"),
        )
    }

    @Test fun serverErrors_countTowardCircuit_thenOpen() {
        var now = 1000L
        val router = routerWithClock { now }
        router.recordResult("a", RouteOutcome.ServerError)   // 1
        assertTrue(router.isUsable("a"))                     // below threshold, still usable
        router.recordResult("a", RouteOutcome.ServerError)   // 2
        assertTrue(router.isUsable("a"))
        router.recordResult("a", RouteOutcome.ServerError)   // 3 -> circuit opens
        assertFalse(router.isUsable("a"))
        assertEquals(
            MemberHealth.OpenCircuit(untilMs = 1000L + GroupRouter.CIRCUIT_OPEN_MS, failures = 3),
            router.healthOf("a"),
        )
        now += GroupRouter.CIRCUIT_OPEN_MS
        assertTrue(router.isUsable("a"))                     // circuit closed -> half-open probe eligible
    }

    @Test fun authError_isDeadUntilCleared() {
        var now = 1000L
        val router = routerWithClock { now }
        router.recordResult("a", RouteOutcome.AuthError)
        assertEquals(MemberHealth.Dead, router.healthOf("a"))
        assertFalse(router.isUsable("a"))
        now = Long.MAX_VALUE / 2
        assertFalse(router.isUsable("a"))                    // Dead never expires on its own
        router.clearHealth()
        assertTrue(router.isUsable("a"))                     // explicit selection / re-auth clears it
    }

    @Test fun success_clearsDemotion() {
        var now = 1000L
        val router = routerWithClock { now }
        router.recordResult("a", RouteOutcome.AuthError)
        assertFalse(router.isUsable("a"))
        router.recordResult("a", RouteOutcome.Success)       // half-open probe succeeded
        assertTrue(router.isUsable("a"))
        assertEquals(MemberHealth.Healthy, router.healthOf("a"))
    }

    @Test fun success_resetsCircuitCounter() {
        var now = 1000L
        val router = routerWithClock { now }
        router.recordResult("a", RouteOutcome.ServerError)   // 1
        router.recordResult("a", RouteOutcome.ServerError)   // 2
        router.recordResult("a", RouteOutcome.Success)       // recovery resets the count
        router.recordResult("a", RouteOutcome.ServerError)   // back to 1, not 3
        assertTrue(router.isUsable("a"))
    }

    @Test fun select_skipsUnhealthyMembers() {
        var now = 1000L
        val router = routerWithClock { now }
        val g = group("a", "b", "c")
        val members = listOf(member("a"), member("b"), member("c"))
        router.recordResult("a", RouteOutcome.RateLimited(retryAfterMs = 5000))
        // preferred "a" is cooling -> falls through to the first healthy member
        assertEquals("b", router.select(g, members, preferredEntryId = "a"))
        now += 5000L
        // cooldown expired -> "a" usable again, preferred honored once more
        assertEquals("a", router.select(g, members, preferredEntryId = "a"))
    }

    @Test fun select_allMembersUnhealthy_returnsNull() {
        var now = 1000L
        val router = routerWithClock { now }
        val g = group("a", "b")
        val members = listOf(member("a"), member("b"))
        router.recordResult("a", RouteOutcome.AuthError)
        router.recordResult("b", RouteOutcome.RateLimited(retryAfterMs = 5000))
        assertNull(router.select(g, members, preferredEntryId = "a"))
    }

    @Test fun loadBalance_rotationSkipsCoolingMember() {
        var now = 1000L
        val router = routerWithClock { now }
        val g = group("a", "b", "c", strategy = RoutingStrategy.loadBalance)
        val members = listOf(member("a"), member("b"), member("c"))
        router.recordResult("b", RouteOutcome.RateLimited(retryAfterMs = 5000))
        // sticky "a" -> rotation would land on "b", but "b" is cooling ->
        // rotates among the usable pool [a, c] instead, landing on "c"
        assertEquals("c", router.select(g, members, stickyEntryId = "a"))
    }

    @Test fun clearHealth_forgetsAllDemotions() {
        var now = 1000L
        val router = routerWithClock { now }
        router.recordResult("a", RouteOutcome.AuthError)
        router.recordResult("b", RouteOutcome.ServerError)
        router.recordResult("c", RouteOutcome.RateLimited(retryAfterMs = 5000))
        router.clearHealth()
        assertTrue(router.isUsable("a"))
        assertTrue(router.isUsable("b"))
        assertTrue(router.isUsable("c"))
        assertEquals(MemberHealth.Healthy, router.healthOf("a"))
    }

    // ─── MemberHealth.isUsable pure semantics ──────────────────────────────

    @Test fun healthy_alwaysUsable() {
        assertTrue(MemberHealth.Healthy.isUsable(0L))
        assertTrue(MemberHealth.Healthy.isUsable(Long.MAX_VALUE))
    }

    @Test fun cooling_expired_usable_notExpired_not() {
        val now = 1000L
        val cooling = MemberHealth.Cooling(untilMs = 1500L)
        assertFalse(cooling.isUsable(now))
        assertTrue(cooling.isUsable(1500L))        // boundary inclusive
        assertTrue(cooling.isUsable(2000L))        // expired -> auto recovery
    }

    @Test fun openCircuit_expired_usable() {
        val circuit = MemberHealth.OpenCircuit(untilMs = 2000L, failures = 3)
        assertFalse(circuit.isUsable(1000L))
        assertTrue(circuit.isUsable(2000L))
    }

    @Test fun dead_neverUsable() {
        assertFalse(MemberHealth.Dead.isUsable(0L))
        assertFalse(MemberHealth.Dead.isUsable(Long.MAX_VALUE))
    }

    // ─── cheapestFirst strategy (cost tier routing) ────────────────────────

    @Test fun cheapestFirst_selectsLowestCostTierFirst() {
        val router = routerWithClock()
        val g = group("a", "b", "c", strategy = RoutingStrategy.cheapestFirst)
        val members = listOf(
            member("a", costTier = 3),   // expensive
            member("b", costTier = 0),   // free
            member("c", costTier = 1),   // cheap
        )
        assertEquals("b", router.select(g, members))
    }

    @Test fun cheapestFirst_unannotatedSortsLast() {
        val router = routerWithClock()
        val g = group("a", "b", "c", strategy = RoutingStrategy.cheapestFirst)
        val members = listOf(
            member("a"),                 // unannotated → most expensive
            member("b", costTier = 1),
            member("c", costTier = 2),
        )
        assertEquals("b", router.select(g, members))
        // All unannotated: keeps group order.
        val allUnannotated = listOf(member("x"), member("y"))
        assertEquals("x", router.select(group("x", "y", strategy = RoutingStrategy.cheapestFirst), allUnannotated))
    }

    @Test fun cheapestFirst_preferredEntryWinsOverCost() {
        val router = routerWithClock()
        val g = group("a", "b", strategy = RoutingStrategy.cheapestFirst)
        val members = listOf(member("a", costTier = 3), member("b", costTier = 0))
        assertEquals("a", router.select(g, members, preferredEntryId = "a"))
    }

    @Test fun cheapestFirst_skipsUnhealthyMembers() {
        val router = routerWithClock()
        router.recordResult("a", RouteOutcome.AuthError) // Dead (clock = 1000L)
        val g = group("a", "b", strategy = RoutingStrategy.cheapestFirst)
        val members = listOf(member("a", costTier = 0), member("b", costTier = 2))
        assertEquals("b", router.select(g, members))
    }

    @Test fun cheapestFirst_fallbackOrderAscendsByCostAndSkipsActive() {
        val router = routerWithClock()
        val g = group("a", "b", "c", strategy = RoutingStrategy.cheapestFirst)
        val members = listOf(
            member("a", costTier = 2),
            member("b", costTier = 0),
            member("c", costTier = 1),
        )
        val costTierOf: (String) -> Int? = { id -> members.find { it.id == id }?.costTier }
        // Active member "a" failed → fallback should try cheapest non-active first.
        val order = router.fallbackOrder(g, activeEntryId = "a", primaryModelId = "model-a", modelIdOf = { it }, costTierOf = costTierOf)
        assertEquals(listOf("b", "c"), order)
        // Active member "b" failed → try "c" (1) then "a" (2).
        val order2 = router.fallbackOrder(g, activeEntryId = "b", primaryModelId = "model-b", modelIdOf = { it }, costTierOf = costTierOf)
        assertEquals(listOf("c", "a"), order2)
    }

    @Test fun cheapestFirst_fallbackOrderUnannotatedLast() {
        val router = routerWithClock()
        val g = group("a", "b", "c", strategy = RoutingStrategy.cheapestFirst)
        val members = listOf(member("a", costTier = 1), member("b"), member("c", costTier = 0))
        val costTierOf: (String) -> Int? = { id -> members.find { it.id == id }?.costTier }
        val order = router.fallbackOrder(g, activeEntryId = "b", primaryModelId = "model-b", modelIdOf = { it }, costTierOf = costTierOf)
        assertEquals(listOf("c", "a"), order)
    }
}

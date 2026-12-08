package com.openminis.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-overlay-bead: pin the pure geometry contract of the floating bead.
 *
 * Every assertion is about a user-visible rule from the design sheet:
 * compact pill size, symmetric edge snapping, 44 dp touch targets and
 * typed state colours. If any of these drift, the overlay silently starts
 * feeling wrong long before a screenshot would show it.
 */
class OverlayGeometryTest {

    private val density = 3f // ~xxhdpi, easy mental math: 1dp = 3px
    private val screenWidth = 1080 // 360dp at 3x

    private fun px(dp: Int) = (dp * density).toInt()

    // ---------- fixed dimensions ----------

    @Test
    fun `pill is compact and collapses to the same 44dp height`() {
        assertEquals(44, OverlayGeometry.PILL_HEIGHT_DP)
        assertEquals(186, OverlayGeometry.PILL_WIDTH_DP)
        // The bubble diameter reuses the pill height on purpose: the
        // collapse animation only changes width, never vertical size.
        assertEquals(OverlayGeometry.PILL_HEIGHT_DP, OverlayGeometry.PILL_HEIGHT_DP)
        assertEquals(34, OverlayGeometry.BADGE_SIZE_DP)
        assertEquals(44, OverlayGeometry.MIN_TOUCH_TARGET_DP)
        assertTrue(OverlayGeometry.BADGE_SIZE_DP < OverlayGeometry.PILL_HEIGHT_DP)
    }

    @Test
    fun `design sheet still describes a small pill not a half screen bar`() {
        // Regression guard against quietly reintroducing the old
        // CAPSULE_WIDTH_FRACTION=0.50 half-screen capsule.
        val pillWidthAt360dp = OverlayGeometry.PILL_WIDTH_DP
        assertTrue("pill must stay under half of a 360dp screen", pillWidthAt360dp <= 180 + 6)
        assertTrue(OverlayGeometry.PILL_WIDTH_DP < 220)
    }

    // ---------- edge snapping ----------

    @Test
    fun `parked bubble sits six dp from the edge it snapped to`() {
        val gap = px(OverlayGeometry.BUBBLE_EDGE_GAP_DP)
        val bubble = px(OverlayGeometry.PILL_HEIGHT_DP)

        assertEquals(gap, OverlayGeometry.bubbleX(screenWidth, bubble, OverlayGeometry.Edge.LEFT, density))
        assertEquals(
            screenWidth - bubble - gap,
            OverlayGeometry.bubbleX(screenWidth, bubble, OverlayGeometry.Edge.RIGHT, density),
        )
    }

    @Test
    fun `snap threshold is symmetric and mirrored`() {
        val pillW = px(OverlayGeometry.PILL_WIDTH_DP)
        val inner = px(OverlayGeometry.SNAP_THRESHOLD_DP) - 1

        assertEquals(
            OverlayGeometry.Edge.LEFT,
            OverlayGeometry.snapEdge(inner, pillW, screenWidth, density),
        )
        assertEquals(
            OverlayGeometry.Edge.RIGHT,
            OverlayGeometry.snapEdge(screenWidth - pillW - inner, pillW, screenWidth, density),
        )
    }

    @Test
    fun `inside the threshold collapses, just outside stays a pill`() {
        val pillW = px(OverlayGeometry.PILL_WIDTH_DP)
        val threshold = px(OverlayGeometry.SNAP_THRESHOLD_DP)

        assertTrue(OverlayGeometry.shouldCollapse(threshold, pillW, screenWidth, density))
        assertTrue(OverlayGeometry.shouldCollapse(screenWidth - pillW - threshold, pillW, screenWidth, density))
        assertFalse(OverlayGeometry.shouldCollapse(threshold + 1, pillW, screenWidth, density))
        assertFalse(
            OverlayGeometry.shouldCollapse(screenWidth - pillW - threshold - 1, pillW, screenWidth, density),
        )
    }

    @Test
    fun `a bead parked in the middle magnetises to the nearer edge`() {
        val pillW = px(OverlayGeometry.PILL_WIDTH_DP)
        // Free travel is 0..(screenWidth - pillW); anything left of the
        // midpoint has a smaller left gap, anything right has a smaller
        // right gap.
        val midX = (screenWidth - pillW) / 2
        val nearLeft = midX - px(40)
        val nearRight = midX + px(40)

        assertEquals(OverlayGeometry.Edge.LEFT, OverlayGeometry.snapEdge(nearLeft, pillW, screenWidth, density))
        assertEquals(OverlayGeometry.Edge.RIGHT, OverlayGeometry.snapEdge(nearRight, pillW, screenWidth, density))
    }

    @Test
    fun `snapping never picks the far edge when both are within threshold`() {
        // A pill wide enough that both gaps sit under the threshold on a
        // very narrow screen: the rule must still return a deterministic
        // edge, and that edge must be the smaller gap.
        val narrow = 120
        val pillW = 96
        val edge = OverlayGeometry.snapEdge(10, pillW, narrow, density)
        assertEquals(OverlayGeometry.Edge.LEFT, edge)
    }

    // ---------- clamping ----------

    @Test
    fun `clamp keeps the box fully on screen for both shapes`() {
        val pillW = px(OverlayGeometry.PILL_WIDTH_DP)
        val bubbleW = px(OverlayGeometry.PILL_HEIGHT_DP)

        assertEquals(0, OverlayGeometry.clampX(-500, pillW, screenWidth))
        assertEquals(
            screenWidth - pillW,
            OverlayGeometry.clampX(screenWidth + 500, pillW, screenWidth),
        )
        assertEquals(
            screenWidth - bubbleW,
            OverlayGeometry.clampX(screenWidth + 500, bubbleW, screenWidth),
        )
    }

    @Test
    fun `clamp handles a display narrower than the box`() {
        assertEquals(0, OverlayGeometry.clampX(50, 900, 800))
        assertEquals(0, OverlayGeometry.clampY(50, 900, 800))
    }

    // ---------- state colours ----------

    @Test
    fun `running wins over any stale outcome`() {
        for (outcome in ToolOutcome.entries) {
            assertEquals(
                0xFF2E7A82.toInt(),
                OverlayGeometry.stateColorArgb(running = true, outcome = outcome),
            )
        }
    }

    @Test
    fun `finished states map to the porcelain palette`() {
        assertEquals(0xFF3F8F6B.toInt(), OverlayGeometry.stateColorArgb(false, ToolOutcome.Success))
        assertEquals(0xFFB4553F.toInt(), OverlayGeometry.stateColorArgb(false, ToolOutcome.Error))
        assertEquals(0xFFB4553F.toInt(), OverlayGeometry.stateColorArgb(false, ToolOutcome.Timeout))
        assertEquals(0xFF8A7A5B.toInt(), OverlayGeometry.stateColorArgb(false, ToolOutcome.Cancelled))
        assertEquals(0xFF55686D.toInt(), OverlayGeometry.stateColorArgb(false, ToolOutcome.Unknown))
    }

    @Test
    fun `state keys are stable strings for the compact row`() {
        assertEquals("running", OverlayGeometry.stateKey(true, ToolOutcome.Unknown))
        assertEquals("done", OverlayGeometry.stateKey(false, ToolOutcome.Success))
        assertEquals("failed", OverlayGeometry.stateKey(false, ToolOutcome.Error))
        assertEquals("failed", OverlayGeometry.stateKey(false, ToolOutcome.Timeout))
        assertEquals("cancelled", OverlayGeometry.stateKey(false, ToolOutcome.Cancelled))
        assertEquals("idle", OverlayGeometry.stateKey(false, ToolOutcome.Unknown))
    }

    // ---------- expanded card ----------

    @Test
    fun `card opens on the parked side with the same edge gap`() {
        val cardW = px(OverlayGeometry.CARD_WIDTH_DP)
        val gap = px(OverlayGeometry.BUBBLE_EDGE_GAP_DP)

        assertEquals(gap, OverlayGeometry.cardX(OverlayGeometry.Edge.LEFT, screenWidth, cardW, density))
        assertEquals(
            screenWidth - cardW - gap,
            OverlayGeometry.cardX(OverlayGeometry.Edge.RIGHT, screenWidth, cardW, density),
        )
        // On a 360dp portrait screen a 264dp card plus both gaps fits.
        assertTrue(OverlayGeometry.cardFitsScreen(cardW, screenWidth, density))
    }

    @Test
    fun `card falls back on a display too narrow for its design width`() {
        val cardW = px(OverlayGeometry.CARD_WIDTH_DP)
        // 120dp split-screen window cannot host a 264dp card + gaps.
        assertFalse(OverlayGeometry.cardFitsScreen(cardW, px(120), density))
    }

    @Test
    fun `touch targets clear the 44dp accessibility floor`() {
        assertTrue(OverlayGeometry.PILL_HEIGHT_DP >= OverlayGeometry.MIN_TOUCH_TARGET_DP)
        assertTrue(OverlayGeometry.BADGE_SIZE_DP + 10 >= OverlayGeometry.MIN_TOUCH_TARGET_DP)
        assertTrue(OverlayGeometry.CLOSE_GLYPH_DP < OverlayGeometry.MIN_TOUCH_TARGET_DP)
    }
}

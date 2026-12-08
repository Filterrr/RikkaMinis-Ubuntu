package com.openminis.app.service

import kotlin.math.abs

/**
 * T-overlay-bead: pure geometry for the "floating bead" task overlay.
 *
 * The bead is a small pill that collapses into a round bubble whenever it
 * is dragged near a screen edge. This file owns ONLY the numbers and the
 * pure decisions (snap target, bubble bounds, state colour); every Android
 * view is built in [ToolOverlayController]. Keeping it JVM-pure means the
 * snap rules are unit-testable without an emulator.
 *
 * Dimensions follow the porcelain design sheet:
 *   - pill   186 x 44 dp, 22 dp pill radius
 *   - bubble 44 dp circle, 6 dp from the edge it snapped to
 *   - badge  34 dp circle inside the pill, 20 dp gull inside the badge
 *
 * The old controller used half the screen width (CAPSULE_WIDTH_FRACTION);
 * that is exactly what this redesign replaces: a fixed compact pill
 * carries the label, and a 44 dp bubble keeps only the icon while parked.
 */
object OverlayGeometry {

    /** Compact pill height; also the diameter of the collapsed bubble. */
    const val PILL_HEIGHT_DP = 44

    /** Compact pill width. Content ellipsizes inside this envelope. */
    const val PILL_WIDTH_DP = 186

    /** Gap between the collapsed bubble and the screen edge it sits on. */
    const val BUBBLE_EDGE_GAP_DP = 6

    /** Distance from an edge that triggers "collapse to bubble" on release. */
    const val SNAP_THRESHOLD_DP = 24

    /** Circular badge behind the gull glyph inside the pill. */
    const val BADGE_SIZE_DP = 34

    /** Gull glyph size inside the pill badge. */
    const val GULL_SIZE_DP = 20

    /** Gull glyph size in the collapsed bubble (a touch larger). */
    const val BUBBLE_GLYPH_SIZE_DP = 22

    /** Visual size of the trailing close glyph. */
    const val CLOSE_GLYPH_DP = 14

    /** Minimum touch target; the close glyph pads its hit area out to this. */
    const val MIN_TOUCH_TARGET_DP = 44

    /** Expanded mini-card width / corner radius. */
    const val CARD_WIDTH_DP = 264
    const val CARD_CORNER_DP = 20

    /** Movement below this stays a tap (matches the legacy DRAG_SLOP_DP). */
    const val DRAG_SLOP_DP = 8

    /** Snap-back animation duration, shared by pill <-> bubble <-> card. */
    const val SNAP_DURATION_MS = 240L

    /** Which edge the bead is parked against. */
    enum class Edge { LEFT, RIGHT }

    /**
     * Where the bead sits when parked: a bubble hugging [edge].
     *
     * `screenWidthPx` is the full display width, `bubbleWidthPx` the
     * bubble diameter (44 dp), `density` the display density used to turn
     * the 6 dp design gap into pixels. The returned x is the window x;
     * callers add no extra margin because the gap is baked in here.
     */
    fun bubbleX(
        screenWidthPx: Int,
        bubbleWidthPx: Int,
        edge: Edge,
        density: Float,
    ): Int {
        val gapPx = (BUBBLE_EDGE_GAP_DP * density).toInt()
        return when (edge) {
            Edge.LEFT -> gapPx
            Edge.RIGHT -> (screenWidthPx - bubbleWidthPx - gapPx).coerceAtLeast(0)
        }
    }

    /**
     * Decide which edge the overlay should park against after the user
     * lets go at [xPx] (window x) with box width [widthPx] on a display
     * of [screenWidthPx].
     *
     * The rule is symmetric and margin-based, not "which half is closer":
     * within [SNAP_THRESHOLD_DP] of an edge snaps to that edge; otherwise
     * the bead settles to the nearer edge. Using a threshold (rather than
     * always snapping) keeps a deliberately centered bead where the user
     * put it, which the earlier always-snap prototype got wrong.
     */
    fun snapEdge(
        xPx: Int,
        widthPx: Int,
        screenWidthPx: Int,
        density: Float,
    ): Edge {
        val thresholdPx = (SNAP_THRESHOLD_DP * density).toInt().coerceAtLeast(1)
        val rightEdgeX = screenWidthPx - widthPx - xPx
        val leftGap = xPx
        val rightGap = rightEdgeX
        if (leftGap <= thresholdPx && leftGap <= rightGap) return Edge.LEFT
        if (rightGap <= thresholdPx && rightGap < leftGap) return Edge.RIGHT
        // No edge inside the threshold: behave like a magnet and take the
        // nearer side so the bubble never ends up floating in the middle.
        return if (leftGap <= rightGap) Edge.LEFT else Edge.RIGHT
    }

    /**
     * True when the bead should collapse into a bubble rather than stay a
     * pill. [snapEdge] always returns an edge, so this predicate is the
     * gate that distinguishes "parked" from "still a pill".
     */
    fun shouldCollapse(
        xPx: Int,
        widthPx: Int,
        screenWidthPx: Int,
        density: Float,
    ): Boolean {
        val thresholdPx = (SNAP_THRESHOLD_DP * density).toInt().coerceAtLeast(1)
        val rightGap = screenWidthPx - widthPx - xPx
        return xPx <= thresholdPx || rightGap <= thresholdPx
    }

    /**
     * Clamp an arbitrary drag position so the bead can never leave the
     * display. [widthPx] / [heightPx] are the current box size, which
     * changes between pill and bubble — the caller passes the live value.
     */
    fun clampX(xPx: Int, widthPx: Int, screenWidthPx: Int): Int =
        xPx.coerceIn(0, (screenWidthPx - widthPx).coerceAtLeast(0))

    fun clampY(yPx: Int, heightPx: Int, screenHeightPx: Int): Int =
        yPx.coerceIn(0, (screenHeightPx - heightPx).coerceAtLeast(0))

    /**
     * Status tint for the ring / dot, derived from the typed outcome so
     * the overlay never sniffs a free-form status string.
     *
     * Running is intentionally NOT derived from [ToolOutcome] (it is a
     * separate boolean at the call site): callers pass [running] first.
     */
    fun stateColorArgb(running: Boolean, outcome: ToolOutcome): Int = when {
        running -> 0xFF2E7A82.toInt() // porcelain teal — "working"
        outcome == ToolOutcome.Success -> 0xFF3F8F6B.toInt() // green ✓
        outcome == ToolOutcome.Error || outcome == ToolOutcome.Timeout -> 0xFFB4553F.toInt() // brick red
        outcome == ToolOutcome.Cancelled -> 0xFF8A7A5B.toInt() // muted sand
        else -> 0xFF55686D.toInt() // idle grey
    }

    /**
     * Human-readable state key for the compact status row. Pure so the
     * tests can pin the vocabulary without inflating the controller.
     */
    fun stateKey(running: Boolean, outcome: ToolOutcome): String = when {
        running -> "running"
        outcome == ToolOutcome.Success -> "done"
        outcome == ToolOutcome.Error || outcome == ToolOutcome.Timeout -> "failed"
        outcome == ToolOutcome.Cancelled -> "cancelled"
        else -> "idle"
    }

    /**
     * Left inset of the collapsed bubble's gull glyph, so the icon stays
     * optically centred when the bubble tucks into the edge it snapped
     * to. The bubble is symmetric; this returns the glyph box (dp) so the
     * view layer does not hard-code a second set of numbers.
     */
    fun bubbleGlyphSizeDp(): Int = BUBBLE_GLYPH_SIZE_DP

    /**
     * Expanded mini-card window x. The card opens on the same side the
     * bead parked on, inset by the same 6 dp edge gap, so opening never
     * shifts the eye to the other side of the screen.
     */
    fun cardX(
        anchorEdge: Edge,
        screenWidthPx: Int,
        cardWidthPx: Int,
        density: Float,
    ): Int {
        val gapPx = (BUBBLE_EDGE_GAP_DP * density).toInt()
        return when (anchorEdge) {
            Edge.LEFT -> gapPx
            Edge.RIGHT -> (screenWidthPx - cardWidthPx - gapPx).coerceAtLeast(0)
        }
    }

    /**
     * True when a card of [cardWidthPx] can sit on screen with the design
     * edge gap on both sides. Very narrow / split-screen windows fall
     * below this and the view layer swaps to a narrower card.
     */
    fun cardFitsScreen(cardWidthPx: Int, screenWidthPx: Int, density: Float): Boolean {
        val gapPx = (BUBBLE_EDGE_GAP_DP * density).toInt()
        return cardWidthPx + gapPx * 2 <= screenWidthPx
    }
}

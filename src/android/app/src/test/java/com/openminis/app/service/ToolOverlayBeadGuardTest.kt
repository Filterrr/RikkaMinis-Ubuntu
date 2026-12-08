package com.openminis.app.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * T-overlay-bead: source-level guard that the compact bead actually
 * replaced the old half-screen capsule.
 *
 * The overlay lives in two files that CI compiles but plain JVM tests
 * cannot instantiate (WindowManager, Context, RemoteViews-free views).
 * So we pin the contract by reading the sources: the old
 * `CAPSULE_WIDTH_FRACTION = 0.50f` half-screen envelope and its
 * `fixedCapsuleWidthPx()` helper must be gone, every size in the new
 * controller must come from [OverlayGeometry], and the three visual
 * states must still be wired.
 *
 * These are cheap, deterministic, and catch the exact regression that
 * matters: someone "fixing" a layout nit by reintroducing a fixed
 * half-screen width.
 */
class ToolOverlayBeadGuardTest {

    private val repoRoot: File = run {
        // Tests run with cwd = module dir (app/) under Gradle; the
        // resolver in scripts/run_subagent_tests.sh also uses the repo
        // root. Walk up until we find the source tree.
        var dir = File(System.getProperty("user.dir"))
        val expected = File("src/android/app/src/main/java/com/openminis/app/service/ToolOverlayController.kt")
        repeat(6) {
            if (File(dir, expected.path).isFile) return@run dir
            dir = dir.parentFile ?: return@run File(System.getProperty("user.dir"))
        }
        dir
    }

    private fun controllerSource(): String =
        File(repoRoot, "src/android/app/src/main/java/com/openminis/app/service/ToolOverlayController.kt")
            .readText()

    private fun geometrySource(): String =
        File(repoRoot, "src/android/app/src/main/java/com/openminis/app/service/OverlayGeometry.kt")
            .readText()

    private fun serviceSource(): String =
        File(repoRoot, "src/android/app/src/main/java/com/openminis/app/service/AgentForegroundService.kt")
            .readText()

    @Test
    fun `old half-screen capsule is gone`() {
        val src = controllerSource()
        assertFalse(
            "CAPSULE_WIDTH_FRACTION must not come back; the pill is a fixed 186dp",
            src.contains("CAPSULE_WIDTH_FRACTION"),
        )
        assertFalse(
            "fixedCapsuleWidthPx() was the half-screen envelope; it must not exist",
            src.contains("fixedCapsuleWidthPx"),
        )
        assertFalse(
            "widthPixels * 0.50 style half-screen math must not be reintroduced",
            src.contains("widthPixels * CAPSULE"),
        )
    }

    @Test
    fun `controller sizes everything through OverlayGeometry`() {
        val src = controllerSource()
        assertTrue(src.contains("OverlayGeometry.PILL_WIDTH_DP"))
        assertTrue(src.contains("OverlayGeometry.PILL_HEIGHT_DP"))
        assertTrue(src.contains("OverlayGeometry.BADGE_SIZE_DP"))
        assertTrue(src.contains("OverlayGeometry.CARD_WIDTH_DP"))
        assertTrue(src.contains("OverlayGeometry.SNAP_DURATION_MS"))
        // Hard-coded magic sizes in the controller are what let the old
        // capsule drift; all dimensions live in OverlayGeometry now.
        assertFalse(
            "no raw 186/44 literals in the controller",
            src.contains("186,") || src.contains("dp(44)"),
        )
    }

    @Test
    fun `three visual states are all built and switched`() {
        val src = controllerSource()
        assertTrue(src.contains("buildPill()"))
        assertTrue(src.contains("buildBubble()"))
        assertTrue(src.contains("buildCard()"))
        assertTrue(src.contains("enum class Shape { PILL, BUBBLE, CARD }"))
        assertTrue(src.contains("Shape.PILL ->"))
        assertTrue(src.contains("Shape.BUBBLE ->"))
        assertTrue(src.contains("Shape.CARD ->"))
    }

    @Test
    fun `snap decisions delegate to the tested geometry object`() {
        val src = controllerSource()
        assertTrue(src.contains("OverlayGeometry.snapEdge("))
        assertTrue(src.contains("OverlayGeometry.shouldCollapse("))
        assertTrue(src.contains("OverlayGeometry.bubbleX("))
        assertTrue(src.contains("OverlayGeometry.cardX("))
        assertTrue(src.contains("OverlayGeometry.clampX("))
        assertTrue(src.contains("OverlayGeometry.clampY("))
    }

    @Test
    fun `parked edge is persisted so the bead reopens on the same side`() {
        assertTrue(geometrySource().contains("enum class Edge { LEFT, RIGHT }"))
        assertTrue(
            "controller must persist the snapped edge",
            controllerSource().contains("setOverlayEdge("),
        )
        assertTrue(
            "controller must restore the snapped edge before first paint",
            controllerSource().contains("getOverlayEdge("),
        )
    }

    @Test
    fun `bubble carries no text and the pill carries the label`() {
        val src = controllerSource()
        // The collapsed bubble deliberately has zero TextViews: icon ring
        // only. Assert by checking buildBubble() body for TextView usage.
        val bubbleBody = src.substringAfter("private fun buildBubble").substringBefore("private fun buildCard")
        assertFalse(
            "collapsed bubble must not render text labels",
            bubbleBody.contains("TextView("),
        )
        val pillBody = src.substringAfter("private fun buildPill").substringBefore("private fun buildBubble")
        assertTrue("pill shows the tool label", pillBody.contains("pillTitle"))
        assertTrue("pill shows the status line", pillBody.contains("pillStatus"))
    }

    @Test
    fun `service still drives the controller through the same public API`() {
        val src = serviceSource()
        assertTrue(src.contains("ToolOverlayController(applicationContext)"))
        assertTrue(src.contains("controller.show("))
        assertTrue(src.contains("controller.hide()"))
        assertTrue(src.contains("onDismissByUser"))
        // Status must still come from the tracker snapshot fallback, not a
        // second source of truth invented by the new overlay.
        assertTrue(src.contains("lastToolStatus"))
        assertTrue(src.contains("lastToolOutcome"))
    }

    @Test
    fun `first paint applies the collapsed shape instead of only recording it`() {
        val src = controllerSource()
        // Regression: attach() used to set `shape = BUBBLE` and stop there,
        // leaving the window at the 186dp pill size until the user dragged
        // and released. The fix must apply the shape (and resize the window)
        // before renderContent().
        assertTrue(
            "attach() must call applyShape(openShape) on first paint",
            src.contains("applyShape(openShape)"),
        )
        val attachBody = src.substringAfter("private fun attach()").substringBefore("private fun buildPill")
        val applyIdx = attachBody.indexOf("applyShape(openShape)")
        val renderIdx = attachBody.indexOf("renderContent()")
        assertTrue("applyShape must happen before renderContent", applyIdx in 0 until renderIdx)
        assertTrue(
            "collapsed first paint must shrink the window to the bubble size",
            attachBody.contains("params.width = bead"),
        )
    }

    @Test
    fun `badge ships a trimmed gull asset that stays visible at night`() {
        val src = controllerSource()
        assertTrue(
            "glyph must use the trimmed overlay_gull asset, not the padded launcher foreground",
            src.contains("R.drawable.overlay_gull"),
        )
        assertFalse(
            "raw launcher foreground wastes ~60% of the badge on transparent padding",
            src.contains("R.mipmap.ic_launcher_foreground"),
        )
        assertTrue(
            "night mode tints the dark ink gull so it does not vanish on the dark badge",
            src.contains("PorterDuff.Mode.SRC_IN"),
        )
        val asset = File(
            repoRoot,
            "src/android/app/src/main/res/drawable-nodpi/overlay_gull.png",
        )
        assertTrue("trimmed gull asset must be committed", asset.isFile)
        assertTrue("gull asset must be a real png", asset.length() > 1000)
    }

    @Test
    fun `window is sized to the collapsed bead before addView`() {
        val src = controllerSource()
        val attachBody = src.substringAfter("private fun attach()").substringBefore("private fun buildPill")
        // Regression: WindowManager snapshots LayoutParams on addView, so
        // mutating width/height/x after the call is a no-op until an explicit
        // updateViewLayout. Sizing must happen before addView, otherwise the
        // 44dp bubble gets positioned by bubble-X inside a 186dp window and
        // only a sliver of it lands on screen.
        val sizeIdx = attachBody.indexOf("params.width = bead")
        val addIdx = attachBody.indexOf("windowManager.addView")
        assertTrue("bead size must be set in attach()", sizeIdx >= 0)
        assertTrue("bead size must be applied before addView", sizeIdx < addIdx)
        // Nothing may touch width/height/x after addView() unless it also
        // pushes an updateViewLayout — a bare field write is silently lost.
        val tail = attachBody.substringAfter("windowManager.addView")
        val mutatesSize = tail.contains("params.width =") || tail.contains("params.x =")
        assertFalse(
            "attach() must not mutate layout params after addView (WindowManager already snapshotted them)",
            mutatesSize,
        )
    }

    @Test
    fun `restored position is anchored to the edge instead of replaying raw x`() {
        val src = controllerSource()
        val attachBody = src.substringAfter("private fun attach()").substringBefore("private fun buildPill")
        // Regression: the saved x belongs to whatever width the window had
        // when it was written (a 44dp bubble at screenWidth-50). Replaying it
        // into a fresh 186dp pill parked the window almost entirely off the
        // right edge — the "only a sliver comes back after going home" bug.
        assertFalse(
            "attach() must not assign the stored x verbatim",
            attachBody.contains("x = savedX"),
        )
        assertTrue(
            "horizontal placement must be derived from the parked edge",
            attachBody.contains("OverlayGeometry.bubbleX("),
        )
        assertTrue(
            "vertical position is still restored",
            attachBody.contains("getOverlayY()"),
        )
    }

    @Test
    fun `touch targets clear the accessibility floor`() {
        val src = controllerSource()
        assertTrue(src.contains("OverlayGeometry.MIN_TOUCH_TARGET_DP"))
        assertTrue(src.contains("contentDescription = context.getString(R.string.overlay_dismiss)"))
        // The close glyph is visually small but wrapped in a 44dp target.
        assertTrue(src.contains("dp(OverlayGeometry.CLOSE_GLYPH_DP)"))
    }
}

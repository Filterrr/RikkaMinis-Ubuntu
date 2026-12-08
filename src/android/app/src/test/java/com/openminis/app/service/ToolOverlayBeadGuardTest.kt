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
    fun `touch targets clear the accessibility floor`() {
        val src = controllerSource()
        assertTrue(src.contains("OverlayGeometry.MIN_TOUCH_TARGET_DP"))
        assertTrue(src.contains("contentDescription = context.getString(R.string.overlay_dismiss)"))
        // The close glyph is visually small but wrapped in a 44dp target.
        assertTrue(src.contains("dp(OverlayGeometry.CLOSE_GLYPH_DP)"))
    }
}

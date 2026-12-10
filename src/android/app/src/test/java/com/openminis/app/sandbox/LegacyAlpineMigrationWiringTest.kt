package com.openminis.app.sandbox

import com.openminis.app.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-ubuntu-migration] SOURCE-GREP drift guard for the overwrite-install
 * cleanup wiring.
 *
 * The bug this pins: `cleanupLegacyAlpineRootfs()` was only reachable from the
 * SUCCESS TAIL of a fresh extraction. On an overwrite install (Alpine build ->
 * Ubuntu build, `ubuntu-rootfs` present, `.arch` valid) `installIfNeededUnlocked`
 * takes the `isInstalled` early return and never reaches the tail — so the old
 * `alpine-rootfs` tree, `apk-world.txt` and the dead `*.alpine` mirror keys
 * survived forever. The comment on the old call site claimed "runs only AFTER
 * the Ubuntu rootfs is fully extracted", which was true but useless: the path
 * users actually take never gets there.
 *
 * The assertion is textual because the cleanup needs a real Android Context
 * (filesDir + SharedPreferences) to execute. Comments are stripped before
 * matching so a doc line can't satisfy the guard.
 */
class LegacyAlpineMigrationWiringTest {

    private val src: String by lazy {
        stripComments(ProductionSources.read("sandbox/RootfsManager.kt"))
    }

    private fun stripComments(text: String): String =
        text.replace(Regex("(?s)/\\*.*?\\*/"), "")
            .lines()
            .joinToString("\n") { line ->
                val idx = line.indexOf("//")
                // Naive but adequate here: no string literal in this file
                // contains a bare `//` before the code we assert on.
                if (idx >= 0) line.substring(0, idx) else line
            }

    @Test
    fun `installed fast path also runs the legacy cleanup`() {
        val body = src.substringAfter("private suspend fun installIfNeededUnlocked() {")
            .substringBefore("try {", missingDelimiterValue = "")
        assertTrue(
            "installIfNeededUnlocked must call cleanupLegacyAlpineRootfs() on the " +
                "isInstalled early-return path, otherwise an overwrite install from the " +
                "Alpine build never cleans up. Body was:\n$body",
            body.contains("cleanupLegacyAlpineRootfs()"),
        )
    }

    @Test
    fun `cleanup sweeps the apk-era side files`() {
        val body = src.substringAfter("private fun cleanupLegacyAlpineRootfs() {")
            .substringBefore("\n    /**")
        assertTrue("cleanup must remove the old alpine-rootfs tree", body.contains("\"alpine-rootfs\""))
        assertTrue("cleanup must deal with apk-world.txt", body.contains("\"apk-world.txt\""))
        assertTrue("cleanup must deal with apk-world-failed.txt", body.contains("\"apk-world-failed.txt\""))
        assertTrue("cleanup must drop the dead mirror keys", body.contains("legacyMirrorKeysToDrop("))
    }

    @Test
    fun `apk world list is parked, not destroyed`() {
        // The apk package list is the only record of what the user had in the
        // old rootfs, and apk names do not map 1:1 to apt names — deleting it
        // would throw away a migration hint. MOVE keeps it as a sibling the
        // dpkg parser never reads.
        val body = src.substringAfter("private fun cleanupLegacyAlpineRootfs() {")
            .substringBefore("\n    /**")
        assertTrue(
            "apk-world.txt must be moved aside (parked), not deleted",
            body.contains("apk-world.migrated.txt") && body.contains("Files.move"),
        )
    }

    @Test
    fun `installed-rootfs path does not delete a healthy rootfs`() {
        // Guard against a future refactor turning the early return into a
        // reinstall: the fast path must not call rootfsDir.deleteRecursively().
        val body = src.substringAfter("private suspend fun installIfNeededUnlocked() {")
            .substringBefore("try {", missingDelimiterValue = "")
        assertTrue(
            "the isInstalled fast path must never wipe the live rootfs",
            !body.contains("rootfsDir.deleteRecursively()"),
        )
    }
}
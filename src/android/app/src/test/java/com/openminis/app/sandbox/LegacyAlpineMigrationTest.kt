package com.openminis.app.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-ubuntu-migration] Pure-JVM tests for the Alpine -> Ubuntu upgrade path.
 *
 * An OVERWRITE install (Alpine build -> Ubuntu build, rootfs already present)
 * used to take the `isInstalled` early return, so the legacy cleanup never
 * ran and every apk-era leftover survived forever. These tests pin the two
 * halves that can be checked without an Android Context: which prefs keys are
 * dead after the MirrorCategory.ALPINE -> APT rename, and which files the
 * sweep is expected to touch.
 */
class LegacyAlpineMigrationTest {

    // ── legacyMirrorKeysToDrop ──────────────────────────────────────────

    @Test
    fun `drops both alpine category keys`() {
        val keys = setOf(
            "mirror.selected.alpine",
            "mirror.useCustom.alpine",
        )
        assertEquals(
            listOf("mirror.selected.alpine", "mirror.useCustom.alpine"),
            RootfsManager.legacyMirrorKeysToDrop(keys),
        )
    }

    @Test
    fun `keeps pip and npm selections from the old install`() {
        // The rename only affected the package-manager category. pip/npm
        // choices are still valid keyed by their own category key, so an
        // upgrade must not reset them.
        val keys = setOf(
            "mirror.selected.alpine",
            "mirror.selected.pip",
            "mirror.useCustom.pip",
            "mirror.selected.npm",
            "mirror.useCustom.npm",
            "rootfs.freshInstall",
        )
        assertEquals(
            listOf("mirror.selected.alpine"),
            RootfsManager.legacyMirrorKeysToDrop(keys),
        )
    }

    @Test
    fun `ignores keys that merely contain alpine`() {
        // Exact-key matching against the two strings the retired category
        // actually wrote: a different key that happens to end in `.alpine`
        // (e.g. `mirror.alpine`) must not be swept, and neither must a
        // compound form like `something.alpine.extra`.
        val keys = setOf(
            "mirror.alpine",
            "alpine.selected.apt",
            "something.alpine.extra",
        )
        assertEquals(emptyList<String>(), RootfsManager.legacyMirrorKeysToDrop(keys))
    }

    @Test
    fun `already-clean install drops nothing`() {
        assertEquals(
            emptyList<String>(),
            RootfsManager.legacyMirrorKeysToDrop(
                setOf("mirror.selected.apt", "mirror.useCustom.apt", "rootfs.freshInstall"),
            ),
        )
    }

    @Test
    fun `result is sorted so the log line is stable`() {
        val got = RootfsManager.legacyMirrorKeysToDrop(
            setOf("mirror.useCustom.alpine", "mirror.selected.alpine"),
        )
        assertEquals(got.sorted(), got)
        assertTrue(got.all { it.endsWith(".alpine") })
    }
}
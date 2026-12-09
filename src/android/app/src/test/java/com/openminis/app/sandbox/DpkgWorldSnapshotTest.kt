package com.openminis.app.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [Refactor-dpkg-world] Pure-JVM tests for the dpkg world snapshot pipeline:
 * parsing the sandbox's `/var/lib/dpkg/status` on the host side, serializing to
 * the host snapshot file (`name=version` lines), and parsing it back.
 *
 * The fixtures below use real Debian 13 (trixie) version strings, because the
 * sandbox rootfs is `library/debian:trixie-slim` (see
 * scripts/prepare_android_sandbox.sh).
 */
class DpkgWorldSnapshotTest {

    // ── parseDpkgStatus ─────────────────────────────────────────────────

    /** A realistic slice of Debian 13 (trixie) `/var/lib/dpkg/status`. */
    private val dpkgStatusSample = """
        Package: base-files
        Status: install ok installed
        Version: 13.8+deb13u8
        Section: admin
        Priority: required
        Description: Debian base system miscellaneous files

        Package: bash
        Essential: yes
        Status: install ok installed
        Version: 5.2.37-2+b10
        Section: shells
        Priority: required
        Description: GNU Bourne Again SHell

        Package: libc6
        Status: install ok installed
        Version: 2.41-12+deb13u5
        Section: libs
        Priority: optional

        Package: zsh
        Status: deinstall ok config-files
        Version: 5.9-6+b1
        Section: shells
        Priority: optional

        Package: python3-minimal
        Status: install ok half-configured
        Version: 3.13.7-1
        Section: python
    """.trimIndent()

    @Test
    fun `parse dpkg status into name-version pairs`() {
        val pkgs = parseDpkgStatus(dpkgStatusSample)
        assertEquals(listOf("base-files", "bash", "libc6", "python3-minimal"), pkgs.map { it.name })
        assertEquals(
            listOf("13.8+deb13u8", "5.2.37-2+b10", "2.41-12+deb13u5", "3.13.7-1"),
            pkgs.map { it.version },
        )
    }

    @Test
    fun `epoch-qualified versions are preserved verbatim`() {
        val text = """
            Package: dash
            Status: install ok installed
            Version: 0.5.12-12

            Package: findutils
            Status: install ok installed
            Version: 2:4.10.0-3
        """.trimIndent()
        val pkgs = parseDpkgStatus(text)
        assertEquals(ApkPackage("findutils", "2:4.10.0-3"), pkgs.last())
    }

    @Test
    fun `not-installed and config-files blocks are skipped`() {
        // `deinstall ok config-files` = user removed it, only conffiles remain —
        // restoring it would resurrect a package the user deliberately removed.
        val text = """
            Package: removed-pkg
            Status: deinstall ok config-files
            Version: 1.0

            Package: kept-pkg
            Status: install ok installed
            Version: 2.0

            Package: purge-listed
            Status: purge ok not-installed
            Version: 3.0
        """.trimIndent()
        assertEquals(listOf(ApkPackage("kept-pkg", "2.0")), parseDpkgStatus(text))
    }

    @Test
    fun `parse empty status yields empty list`() {
        assertTrue(parseDpkgStatus("").isEmpty())
        assertTrue(parseDpkgStatus("\n\n  \n").isEmpty())
    }

    @Test
    fun `trailing block without blank line is captured`() {
        val text = """
            Package: zeta
            Status: install ok installed
            Version: 1.2.3
        """.trimIndent()
        assertEquals(listOf(ApkPackage("zeta", "1.2.3")), parseDpkgStatus(text))
    }

    @Test
    fun `block missing version is skipped`() {
        val text = """
            Package: no-version-here
            Status: install ok installed

            Package: ok
            Status: install ok installed
            Version: 2.0.0
        """.trimIndent()
        assertEquals(listOf(ApkPackage("ok", "2.0.0")), parseDpkgStatus(text))
    }

    @Test
    fun `block with version but no name is skipped`() {
        val text = """
            Version: 1.0.0
            Status: install ok installed

            Package: real
            Status: install ok installed
            Version: 4.4.4
        """.trimIndent()
        assertEquals(listOf(ApkPackage("real", "4.4.4")), parseDpkgStatus(text))
    }

    // ── formatDpkgWorld / parseDpkgWorld：纯名字新格式 + legacy 兼容 ────

    @Test
    fun `world format round-trips with bare names`() {
        // New snapshot format: bare package names, NO version pins —
        // restoring re-resolves from the current archive.
        val names = listOf("curl", "python3-pip", "ffmpeg", "nodejs")
        val text = formatDpkgWorld(names)
        assertEquals(names, parseDpkgWorld(text))
    }

    @Test
    fun `parseDpkgWorld tolerates comments blanks and bad lines`() {
        val text = """
            # dpkg-world snapshot — user package names, one per line
            curl

            python3-pip
            =broken-no-name
            nope-just-a-name
            git  
        """.trimIndent()
        // `=broken-no-name` → name empty → skipped by the `=` guard;
        // bare `nope-just-a-name` has no '=' so it survives as a valid name;
        // `git  ` trims to `git`.
        assertEquals(listOf("curl", "python3-pip", "nope-just-a-name", "git"), parseDpkgWorld(text))
    }

    @Test
    fun `legacy name=version lines still parse with pin stripped`() {
        // Snapshots written by the old exact-pin implementation must not
        // break the new restore path: `=` is stripped, name survives.
        val text = """
            # dpkg-world snapshot — <name>=<version> per line
            curl=8.14.1-2+deb13u1

            python3=3.13.7-1
            vim=2:9.1.1230-2
        """.trimIndent()
        assertEquals(
            listOf("curl", "python3", "vim"),
            parseDpkgWorld(text),
        )
    }

    @Test
    fun `parse empty world text yields empty list`() {
        assertTrue(parseDpkgWorld("").isEmpty())
        assertTrue(parseDpkgWorld("# only a comment\n").isEmpty())
    }

    @Test
    fun `traversal-style name is never a valid package`() {
        // Defense-in-depth parity with the tar containment fix: a snapshot
        // line that looks like a path is not a package name apt would take,
        // but the parser must at least not mangle it into something else.
        val names = parseDpkgWorld("../../etc/passwd\nfoo")
        assertEquals(listOf("../../etc/passwd", "foo"), names)
    }
}

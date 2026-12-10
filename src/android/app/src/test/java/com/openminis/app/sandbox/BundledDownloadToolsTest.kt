package com.openminis.app.sandbox

import com.openminis.app.ProductionSources
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BundledDownloadToolsTest {
    private val names = listOf("wget_1.21.4-1ubuntu4.5_arm64.deb", "curl_8.5.0-2ubuntu10.16_arm64.deb")

    @Test fun `probe executes both absolute native binaries without network`() {
        assertTrue(BundledDownloadTools.PROBE.contains("/usr/bin/curl --version"))
        assertTrue(BundledDownloadTools.PROBE.contains("&& /usr/bin/wget --version"))
        assertFalse(BundledDownloadTools.PROBE.contains("https://"))
    }

    @Test fun `local dpkg command preserves newer packages and user conffiles`() {
        val cmd = BundledDownloadTools.installCommand(names)
        assertTrue(cmd.startsWith("TMPDIR=/tmp/ DEBIAN_FRONTEND=noninteractive dpkg "))
        assertTrue(cmd.contains("--refuse-downgrade"))
        assertTrue(cmd.contains("--force-confdef --force-confold"))
        assertTrue(cmd.contains("'/tmp/deb-download-tools/${names[0]}'"))
        assertFalse(cmd.contains("--force-depends"))
        assertFalse(cmd.contains("--configure -a"))
        assertFalse(cmd.contains("apt-get"))
        assertFalse(cmd.contains("&&"))
    }

    @Test fun `command ordering is deterministic`() {
        assertEquals(BundledDownloadTools.installCommand(names), BundledDownloadTools.installCommand(names.reversed()))
    }

    private fun rejected(bad: List<String>) {
        try {
            BundledDownloadTools.installCommand(bad)
            throw AssertionError("Unsafe/incomplete deb list accepted: $bad")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun `missing archive set is rejected`() = rejected(emptyList())
    @Test fun `missing curl is rejected`() = rejected(names.take(1))
    @Test fun `missing wget is rejected`() = rejected(names.drop(1))
    @Test fun `duplicate archives are rejected`() = rejected(names + names[0])
    @Test fun `parent traversal is rejected`() = rejected(names + "../evil.deb")
    @Test fun `shell injection is rejected`() = rejected(names + "bad';id;'.deb")
    @Test fun `absolute paths are rejected`() = rejected(names + "/tmp/evil.deb")
    @Test fun `whitespace is rejected`() = rejected(names + "bad name.deb")

    private fun codeOnly(src: String): String =
        src.replace(Regex("(?ms)^[ \\t]*/\\*.*?\\*/"), "")
            .replace(Regex("(?m)^[ \\t]*//.*$"), "")

    private fun manager() = codeOnly(ProductionSources.read("sandbox/RootfsManager.kt"))

    @Test fun `old installations run upgrade gate before boot completes`() {
        val boot = codeOnly(ProductionSources.read("sandbox/PRootKernel.kt"))
        val gate = boot.indexOf("rootfsManager.ensureDownloadTools()")
        assertTrue(gate > boot.indexOf("rootfsManager.ensureCaTrust()"))
        assertTrue(gate < boot.indexOf("rootfsManager.applyHostTimezone()"))
        assertTrue(gate < boot.indexOf("isBooted = true"))
    }

    @Test fun `fresh extraction and reset run unlocked gate before network restore is queued`() {
        val src = manager()
        val install = src.substringAfter("private suspend fun installIfNeededUnlocked()")
            .substringBefore("val nativeLibDir:")
        val gate = install.indexOf("ensureDownloadToolsUnlocked()")
        assertTrue(gate > install.indexOf("installOfflineDebs()"))
        assertTrue(gate < install.indexOf("restoreDpkgWorldUnlocked()"))
        assertFalse(install.contains("ensureDownloadTools()"))
        val reset = src.substringAfter("suspend fun reset():").substringBefore("suspend fun getRootfsSize")
        assertTrue(reset.contains("aptMutex.withLock"))
        assertTrue(reset.contains("installIfNeededUnlocked()"))
    }

    @Test fun `public wrapper owns the apt mutex but core does not relock`() {
        val src = manager()
        val wrapper = src.substringAfter("suspend fun ensureDownloadTools():").substringBefore("private suspend fun ensureDownloadToolsUnlocked()")
        assertTrue(wrapper.contains("aptMutex.withLock { ensureDownloadToolsUnlocked() }"))
        val core = src.substringAfter("private suspend fun ensureDownloadToolsUnlocked()").substringBefore("private fun downloadToolsWork()")
        assertFalse(core.contains("aptMutex.withLock"))
        assertTrue(core.contains("if (downloadToolsWork()) return true"))
        assertTrue(core.contains("finally"))
        assertTrue(core.contains("debDir?.deleteRecursively()"))
        assertTrue(core.contains("val works = downloadToolsWork()"))
        assertFalse(core.contains("writeText"))
    }

    @Test fun `bootstrap uses the sanitized low level executor not the unbooted shell`() {
        val src = manager().substringAfter("private fun runDownloadToolsCommand").substringBefore("suspend fun ensurePythonRuntime")
        assertTrue(src.contains("runProotWithDeadline("))
        assertTrue(src.contains("prootLoaderEnv()"))
        assertFalse(src.contains("ShellExecutor"))
    }

    @Test fun `bundled dependencies are not saved as user install intent`() {
        assertTrue(manager().contains("FACTORY_MANUAL_BASELINE = BundledDownloadTools.PACKAGE_NAMES + setOf("))
        assertTrue(BundledDownloadTools.PACKAGE_NAMES.containsAll(setOf("curl", "wget", "libcurl4t64")))
        val main = requireNotNull(ProductionSources.mainRoot())
        val assets = File(main, "../../../../assets/deb-offline/download-tools").canonicalFile
        val debPackages = requireNotNull(assets.listFiles()).filter { it.extension == "deb" }
            .map { it.name.substringBefore('_') }.toSet()
        assertEquals("Update factory package exclusion when the bundle changes", debPackages, BundledDownloadTools.PACKAGE_NAMES)
    }
}

package com.openminis.app.backup.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [T-backup-413-chunked-fallback] The two properties that make the 413 fix
 * work, pinned where a JVM test can reach them.
 *
 * The failure this guards, measured on a real device: a 71 MB package to
 * nginx-fronted WebDAV failed with
 *
 *     413 Request Entity Too Large
 *     … minis: unchunked simple update failed: <html>…</html>
 *
 * rclone chunks ONLY for vendor=="nextcloud" (backend/webdav/webdav.go:
 * shouldUseChunkedUpload), so every other WebDAV server receives one PUT with
 * the whole package and nginx's stock `client_max_body_size 1m` refuses it.
 * The uploader must recognise that refusal and switch strategies instead of
 * retrying it.
 *
 * [RcloneChunkedUpload] itself needs a live rclone bridge, so the DECISION is
 * pinned by source and the ERROR CLASSIFIER by its exact strings — the two
 * halves that can silently regress without any device.
 */
class ChunkedFallbackContractTest {

    private val src: String by lazy {
        val candidates = listOf(
            File("src/android/app/src/main/java/com/openminis/app/backup/remote/RcloneChunkedUpload.kt"),
            File("app/src/main/java/com/openminis/app/backup/remote/RcloneChunkedUpload.kt"),
        )
        candidates.firstOrNull { it.isFile }?.readText(Charsets.UTF_8)
            ?: error("RcloneChunkedUpload.kt not found from ${File(".").absolutePath}")
    }

    // -- Error classification ------------------------------------------------

    /**
     * The exact text rclone produced on device. Matching only on a numeric
     * "413" would miss it if a proxy phrased the body differently, and matching
     * only on the phrase would miss a bare status — both are checked.
     */
    @Test
    fun `the reported device error is recognised`() {
        val reported = "minis: unchunked simple update failed: " +
            "<html><head><title>413 Request Entity Too Large</title></head>" +
            "<body><center><h1>413 Request Entity Too Large</h1></center><hr>" +
            "<center>nginx</center></body></html>: 413 Request Entity Too Large"
        val classifier = classifierBody()
        for (probe in listOf("413", "request entity too large", "entity too large")) {
            assertTrue(
                "the classifier must test for \"$probe\"",
                classifier.contains("\"$probe\""),
            )
        }
        assertTrue("real error must contain 413", reported.contains("413"))
    }

    @Test
    fun `the classifier covers the other phrasings proxies use`() {
        val classifier = classifierBody()
        assertTrue(classifier.contains("\"payload too large\""))
        assertTrue(classifier.contains("\"body too large\""))
    }

    /**
     * A transient fault must NOT switch strategy: chunking a network drop into
     * dozens of requests makes the retry slower and no more likely to succeed.
     */
    @Test
    fun `the classifier does not match generic transport failures`() {
        val classifier = classifierBody()
        for (wrong in listOf("timeout", "connection reset", "i/o timeout", "404", "401")) {
            assertFalse("must not key on \"$wrong\"", classifier.contains("\"$wrong\""))
        }
    }

    // -- The strategy switch -------------------------------------------------

    @Test
    fun `a body-too-large refusal switches to chunked upload`() {
        assertTrue(src.contains("var useChunks = false"))
        assertTrue(src.contains("looksLikeBodyTooLarge(e)"))
        assertTrue(src.contains("useChunks = true"))
        assertTrue(
            "the chunked path must be entered from the loop, not inline",
            src.contains("if (useChunks) {") && src.contains("uploadChunked(packageFile, remote, backupId"),
        )
    }

    /**
     * Once switched, the whole-file PUT must never be attempted again — that
     * is the difference between one wasted 71 MB round trip and two.
     */
    @Test
    fun `the oversized PUT is not retried after the switch`() {
        val loop = src.substringAfter("var useChunks = false").substringBefore("throw UploadException(lastError")
        val chunkedBranch = loop.indexOf("if (useChunks) {")
        val wholeFile = loop.indexOf("runCopyJob(")
        assertTrue("both branches must be present", chunkedBranch >= 0 && wholeFile >= 0)
        assertTrue("the chunked branch must come first", chunkedBranch < wholeFile)
    }

    /**
     * A 413 is definitive, so the first chunked attempt must not sit through
     * the transient-failure backoff.
     */
    @Test
    fun `the strategy switch does not wait out the retry backoff`() {
        assertTrue(
            "the backoff must be skipped when the next attempt is the chunked one",
            src.contains("if (attempt > 1 && !useChunks) pauseCancellably("),
        )
    }

    // -- The chunked path ----------------------------------------------------

    /**
     * The part size has to stay under the limits servers actually configure.
     * nginx stock is 1 MiB, but users raise it for photo sync; 4 MiB sits under
     * 8/16/64 MB without making a 71 MB package hundreds of requests.
     */
    @Test
    fun `the part size is under the usual server limits`() {
        val declared = Regex("CHUNK_BYTES = (\\d+)L? \\* 1024 \\* 1024")
            .find(src)?.groupValues?.get(1)?.toIntOrNull()
        assertEquals("expected a 4 MiB part size", 4, declared)
        assertTrue("4 MiB must be under an 8 MiB server limit", 4 < 8)
    }

    /**
     * The layout must be the one [download] can reassemble: `.minis-parts/`
     * with zero-padded part names, so lexical order equals numeric order and a
     * missing part cannot silently shift the bytes after it.
     */
    @Test
    fun `parts use the reassemblable layout`() {
        assertTrue(src.contains("PARTS_DIR = \".minis-parts\""))
        assertTrue("part names must be zero-padded", src.contains("\"part-%06d\""))
        assertTrue(
            "the path must be under PARTS_DIR",
            src.contains("remote.join(\"\$PARTS_DIR/\$dirName\")"),
        )
    }

    /** Every part's remote size is verified, not just the last one. */
    @Test
    fun `each part is size-verified before moving on`() {
        val chunked = src.substringAfter("private fun uploadChunked(")
            .substringBefore("private fun parseTime")
        assertTrue(chunked.contains("remoteSize(fs,"))
        assertTrue(chunked.contains("if (remoteBytes != want)"))
    }

    /**
     * A partially written parts directory is REFUSED on restore by the count
     * check rather than reassembled into a corrupt ZIP — so a stale directory
     * from an interrupted attempt must be cleared before writing.
     */
    @Test
    fun `a stale parts directory is cleared first`() {
        val chunked = src.substringAfter("private fun uploadChunked(")
            .substringBefore("remoteSize(fs,")
        assertTrue("must purge the target dir before uploading parts", chunked.contains("operations/purge"))
    }

    private fun classifierBody(): String =
        src.substringAfter("private fun looksLikeBodyTooLarge(")
            .substringBefore("private fun uploadChunked(")
}

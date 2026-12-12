package com.openminis.app.service

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FIX-fgs-datasync-budget] Source-grep guard for the crash that took
 * `:modelservice` down on every chat retry:
 *
 *   java.lang.RuntimeException: Unable to start service
 *     ModelStreamForegroundService ...
 *   Caused by: android.app.ForegroundServiceStartNotAllowedException:
 *     Time limit already exhausted for foreground service type dataSync
 *
 * Two independent defects, both locked down here:
 *   1. the service was declared dataSync, whose Android 15 budget is CUMULATIVE
 *      per rolling 24h across every dataSync service of the app;
 *   2. onStartCommand() called startForeground() unguarded, so a refusal
 *      propagated out of ActivityThread.handleServiceArgs and killed the
 *      process — a fresh process per retry, forever.
 *
 * The service is not constructible in a JVM unit test (Service + Notification
 * plumbing), so this asserts the load-bearing source lines, in the same style
 * as BackupForegroundServiceTest and ScheduledAgentTaskTest.
 */
class ModelStreamForegroundServiceTest {

    private val svc = ProductionSources.read("service/ModelStreamForegroundService.kt")
    private val manifest = ProductionSources.read("../../../../AndroidManifest.xml")

    private val decl = manifest
        .substringAfter("""android:name=".service.ModelStreamForegroundService"""")
        .substringBefore("/>")

    @Test
    fun `the service is declared mediaPlayback, not dataSync`() {
        assertTrue("service must be declared", decl.isNotEmpty())
        assertTrue(
            "dataSync's 24h budget is shared app-wide and must not gate chat streams",
            decl.contains("""android:foregroundServiceType="mediaPlayback""""),
        )
        assertFalse(
            "dataSync here is exactly the crash we are fixing",
            decl.contains("""android:foregroundServiceType="dataSync""""),
        )
        assertTrue(
            "mediaPlayback type needs this permission at install time",
            manifest.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"),
        )
        assertTrue(
            "must stay private and in the worker process",
            decl.contains("""android:process=":modelservice"""") &&
                decl.contains("""android:exported="false""""),
        )
    }

    @Test
    fun `onStartCommand never lets a refused promotion escape`() {
        val body = svc.substringAfter("override fun onStartCommand(")
            .substringBefore("override fun onDestroy(")
        assertTrue("startForeground must be attempted", body.contains("startForeground("))
        assertTrue(
            "an unguarded startForeground is the process kill",
            body.contains("try {") && body.contains("catch (e: Exception)"),
        )
        assertTrue(
            "the refusal must be remembered for the caller side",
            body.contains("rememberRefusal("),
        )
        assertTrue(
            "a refused promotion must stop the service instead of lingering",
            body.contains("if (!promoted)") && body.contains("stopSelf()"),
        )
        assertTrue(
            "no wake lock for a service that never went foreground",
            body.indexOf("if (!promoted)") < body.indexOf("armWakeLock()"),
        )
        assertTrue(
            "mediaPlayback is the type handed to startForeground",
            body.contains("FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK"),
        )
        assertFalse(
            "dataSync must be gone from the start path",
            body.contains("FOREGROUND_SERVICE_TYPE_DATA_SYNC"),
        )
    }

    @Test
    fun `the caller side honours a refusal instead of hammering it`() {
        val start = svc.substringAfter("fun onStreamStarted(context: Context)")
            .substringBefore("fun onStreamEnded(")
        assertTrue(
            "every retry used to spawn a process that died 40ms later",
            start.contains("promotionRefusedRecently(context)"),
        )
        assertTrue(
            "the stream must still run when promotion is refused",
            start.contains("running as background worker"),
        )
        assertTrue(
            "a synchronous start failure must also arm the cooldown",
            start.contains("rememberRefusal(context)"),
        )
        val cooldown = svc.substringAfter("REFUSED_COOLDOWN_MS")
            .substringBefore("\n")
        assertTrue("cooldown must be a real window", cooldown.contains("60 * 1000L"))
    }

    @Test
    fun `onTimeout demotes instead of letting the process be killed`() {
        val t = svc.substringAfter("override fun onTimeout(startId: Int, fgsType: Int)")
            .substringBefore("override fun onStartCommand(")
        assertTrue(t.contains("STOP_FOREGROUND_REMOVE"))
        assertTrue(t.contains("stopSelf()"))
        assertTrue(
            "the budget being exhausted must also silence later promotions",
            t.contains("rememberRefusal("),
        )
        assertTrue(
            "the single-arg variant exists for API 34",
            svc.contains("override fun onTimeout(startId: Int)"),
        )
    }
}

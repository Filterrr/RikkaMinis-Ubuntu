package com.openminis.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateReleaseParserTest {
    private val apk = "https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/download/v2.0/app-universal.apk"
    private fun release(tag: String, body: String = "", assets: String = "") =
        """{"tag_name":"$tag","name":"$tag","body":"$body","draft":false,"assets":[$assets]}"""
    private fun asset(name: String, url: String = apk) =
        """{"name":"$name","browser_download_url":"$url","size":123}"""
    private fun parse(vararg entries: String, name: String = "1.0.0", code: Long = 10) =
        UpdateReleaseParser.parse(entries.joinToString(prefix = "[", postfix = "]"), name, code)

    @Test fun fixtureParsesRollingWorkflowVersionAndCode() {
        val r = parse(release("android-latest", "- Version: `1.2.0-beta.2` (versionCode `12`)", asset("RikkaMinis-universal.apk")))
        assertTrue(r is UpdateReleaseParser.Outcome.Available)
        val actual = (r as UpdateReleaseParser.Outcome.Available).release
        assertEquals("1.2.0-beta.2", actual.versionName)
        assertEquals(12L, actual.versionCode)
    }

    @Test fun rollingEqualCodeDoesNotHideNewOrdinaryTag() {
        val result = parse(
            release("android-latest", "- Version: `1.0.0` (versionCode `10`)", asset("universal.apk")),
            release("v1.1.0", assets = asset("generic.apk")),
        )
        assertEquals("v1.1.0", (result as UpdateReleaseParser.Outcome.Available).release.tagName)
    }

    @Test fun rollingWithoutVersionCodeIsNotAReleaseVersion() {
        assertEquals(UpdateReleaseParser.Outcome.NoRelease,
            parse(release("android-latest", assets = asset("universal.apk"))))
    }

    @Test fun semverAndPrereleaseOrderingIsReliable() {
        val result = parse(release("v1.0.10", assets = asset("generic.apk")), name = "1.0.9")
        assertTrue(result is UpdateReleaseParser.Outcome.Available)
        assertEquals(UpdateReleaseParser.Outcome.UpToDate,
            parse(release("v2.0.0-beta.2", assets = asset("generic.apk")), name = "2.0.0-beta.10"))
        val beta10 = parse(release("v2.0.0-beta.10", assets = asset("generic.apk")), name = "2.0.0-beta.2")
        assertEquals("2.0.0-beta.10", (beta10 as UpdateReleaseParser.Outcome.Available).release.versionName)
    }

    @Test fun sameBetaNameCanStillHaveNewerRollingCode() {
        val result = parse(release("android-latest", "- Version: `1.2.0-beta.2` (versionCode `11`)", asset("universal.apk")), name = "1.2.0-beta.2", code = 10)
        assertTrue(result is UpdateReleaseParser.Outcome.Available)
    }

    @Test fun draftAndUnsupportedOrForeignAssetsAreIgnored() {
        val draft = release("v2.0.0", assets = asset("universal.apk")).replace("\"draft\":false", "\"draft\":true")
        assertEquals(UpdateReleaseParser.Outcome.NoRelease, parse(draft))
        val x86 = parse(release("v2.0.0", assets = asset("app-x86.apk")))
        assertEquals(UpdateReleaseParser.Outcome.NoApk("v2.0.0"), x86)
        val armeabi = parse(release("v2.0.0", assets = asset("app-armeabi-v7a.apk")))
        assertEquals(UpdateReleaseParser.Outcome.NoApk("v2.0.0"), armeabi)
        val generic = parse(release("v2.0.0", assets = asset("RikkaMinis.apk")))
        assertTrue(generic is UpdateReleaseParser.Outcome.Available)
        val foreign = parse(release("v2.0.0", assets = asset("app-universal.apk", "https://evil.example/file.apk")))
        assertEquals(UpdateReleaseParser.Outcome.NoApk("v2.0.0"), foreign)
    }

    @Test fun rejectWrongPathUserInfoAndPort() {
        for (url in listOf(
            "https://github.com.attacker/Filterrr/RikkaMinis-Ubuntu/releases/download/v2/app.apk",
            "https://user@github.com/Filterrr/RikkaMinis-Ubuntu/releases/download/v2/app.apk",
            "https://github.com:444/Filterrr/RikkaMinis-Ubuntu/releases/download/v2/app.apk",
            "https://github.com/Other/RikkaMinis-Ubuntu/releases/download/v2/app.apk"
        )) {
            assertEquals(UpdateReleaseParser.Outcome.NoApk("v2.0.0"),
                parse(release("v2.0.0", assets = asset("universal.apk", url))))
        }
    }

    @Test fun newerNoApkStillReturnsLowerNewerInstallableRelease() {
        val result = parse(
            release("v1.1.0", assets = asset("generic.apk")),
            release("v1.2.0"),
        )
        assertEquals("v1.1.0", (result as UpdateReleaseParser.Outcome.Available).release.tagName)
    }
}

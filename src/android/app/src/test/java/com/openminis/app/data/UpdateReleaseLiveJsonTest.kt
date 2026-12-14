package com.openminis.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用**真实抓下来的** GitHub Releases 报文跑解析器。
 *
 * fixture 是老子编的，线上报文是 workflow 发的 —— 长得像不代表解析得对。
 * 这里钉的是 2026-12-14 从
 * `api.github.com/repos/Filterrr/RikkaMinis-Ubuntu/releases?per_page=30`
 * 抓到的真实响应（滚动 tag `android-latest`，正文里带 Version/versionCode）。
 * 报文就内联在测试里，CI 也能跑到，不依赖任何本地文件。
 *
 * 若以后 workflow 改了 release 正文格式，这条会红 —— 那正是它存在的意义。
 */
class UpdateReleaseLiveJsonTest {

    private val liveJson = """
    [
      {
        "tag_name": "android-latest",
        "name": "RikkaMinis Android (latest build)",
        "body": "Automated Android build — always the newest commit on `main`.\n\n- Version: `1.0.0-beta.690` (versionCode `220000690`)\n- Commit: 06174d98ce57325faf9b78f7fe2cfebfbceed651\n- ABI: arm64-v8a\n- Release build (R8-minified, signed with the fixed debug key so\n  it installs over previous builds)\n\nDownload the `.apk` below and open it on your device to install.\n",
        "draft": false,
        "prerelease": true,
        "assets": [
          {
            "name": "RikkaMinis-arm64-v8a.apk",
            "size": 71585775,
            "browser_download_url": "https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/download/android-latest/RikkaMinis-arm64-v8a.apk"
          }
        ]
      }
    ]
    """.trimIndent()

    @Test fun liveRollingReleaseIsRecognizedAsNewer() {
        val newer = UpdateReleaseParser.parse(liveJson, "1.0.0", 22L)
        assertTrue("live android-latest must be recognized as newer, got $newer", newer is UpdateReleaseParser.Outcome.Available)
        val release = (newer as UpdateReleaseParser.Outcome.Available).release
        assertEquals("android-latest", release.tagName)
        assertEquals(220000690L, release.versionCode)
        assertEquals(71585775L, release.apkSizeBytes)
        assertTrue(
            "apk url must stay inside this repo's releases: ${release.apkUrl}",
            release.apkUrl!!.startsWith("https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/download/"),
        )
    }

    @Test fun sameBuildDoesNotNagForever() {
        // 用线上报文自己的版本当本地版本 → 必须"已最新"，否则每次开 App 都提示更新。
        assertEquals(
            UpdateReleaseParser.Outcome.UpToDate,
            UpdateReleaseParser.parse(liveJson, "1.0.0-beta.690", 220000690L),
        )
    }
}

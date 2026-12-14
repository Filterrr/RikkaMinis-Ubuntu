package com.openminis.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL

/** Pure GitHub-release decoding and version policy; deliberately Android-free. */
internal object UpdateReleaseParser {
    const val REPOSITORY_URL = "https://github.com/Filterrr/RikkaMinis-Ubuntu"
    const val RELEASES_URL = "$REPOSITORY_URL/releases"
    const val RELEASES_API_URL = "https://api.github.com/repos/Filterrr/RikkaMinis-Ubuntu/releases?per_page=30"

    data class Release(
        val tagName: String,
        val versionName: String,
        val versionCode: Long?,
        val releaseName: String,
        val changelog: String,
        val apkUrl: String?,
        val apkSizeBytes: Long,
        val rolling: Boolean,
    )

    sealed interface Outcome {
        data class Available(val release: Release) : Outcome
        data class NoApk(val tagName: String) : Outcome
        data object UpToDate : Outcome
        data object NoRelease : Outcome
    }

    fun isNewerVersion(candidate: String, current: String): Boolean {
        val a = parseVersion(candidate) ?: return false
        val b = parseVersion(current) ?: return false
        return compare(a, b) > 0
    }

    fun parse(json: String, localVersionName: String, localVersionCode: Long): Outcome {
        val arr = JSONArray(json)
        val releases = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::release) }
        if (releases.isEmpty()) return Outcome.NoRelease

        // The moving android-latest tag is never treated as a version: only its
        // body-declared versionName/versionCode can establish freshness.
        val local = parseVersion(localVersionName)
        val eligible = releases.filter { candidate ->
            if (candidate.rolling) candidate.versionCode != null && candidate.versionCode > localVersionCode
            else local != null && compare(parseVersion(candidate.versionName)!!, local) > 0
        }
        val byVersion = Comparator<Release> { a, b ->
            val result = compare(parseVersion(a.versionName)!!, parseVersion(b.versionName)!!)
            if (result != 0) result else (a.versionCode ?: -1L).compareTo(b.versionCode ?: -1L)
        }
        // An installable older release is useful when the newest lacks an APK.
        val installable = eligible.filter { it.apkUrl != null }.maxWithOrNull(byVersion)
        if (installable != null) return Outcome.Available(installable)
        eligible.maxWithOrNull(byVersion)?.let { return Outcome.NoApk(it.tagName) }
        val newest = releases.maxWithOrNull(byVersion)
        if (newest != null && newest.apkUrl == null) return Outcome.NoApk(newest.tagName)
        return Outcome.UpToDate
    }

    private fun release(r: JSONObject): Release? {
        if (r.optBoolean("draft", false)) return null
        val tag = r.optString("tag_name").trim().takeIf(String::isNotEmpty) ?: return null
        val rolling = tag == "android-latest"
        val body = r.optString("body", "")
        val declared = Regex("(?m)^\\s*-\\s*Version:\\s*`([^`]+)`\\s*\\(versionCode\\s*`(\\d+)`\\)")
            .find(body)
        val version = if (rolling) declared?.groupValues?.get(1)?.let(::cleanVersion)
            else cleanVersion(tag)
        val code = if (rolling) declared?.groupValues?.get(2)?.toLongOrNull() else null
        if (version == null || parseVersion(version) == null) return null
        val assets = r.optJSONArray("assets")
        val asset = (0 until (assets?.length() ?: 0)).mapNotNull { assets?.optJSONObject(it) }
            .filter { it.optString("name").endsWith(".apk", true) }
            .filter { isSupportedAsset(it.optString("name")) }
            .mapNotNull { a ->
                val url = a.optString("browser_download_url")
                if (isRepoAsset(url)) url to a.optLong("size", 0).coerceAtLeast(0) else null
            }.firstOrNull()
        return Release(tag, version, code, r.optString("name").ifBlank { tag }, body,
            asset?.first, asset?.second ?: 0, rolling)
    }

    private fun isSupportedAsset(name: String): Boolean {
        val n = name.lowercase()
        if (n.contains("x86") || n.contains("armeabi")) return false
        return n.contains("arm64-v8a") || n.contains("universal") || n.contains("通用") ||
            !listOf("arm", "abi").any(n::contains)
    }

    private fun isRepoAsset(value: String): Boolean = runCatching {
        val u = URL(value)
        u.protocol == "https" && u.host.equals("github.com", true) &&
            u.userInfo == null && u.port == -1 &&
            u.path.startsWith("/Filterrr/RikkaMinis-Ubuntu/releases/download/") &&
            u.path.split('/').let { it.size == 7 && it[5].isNotEmpty() && it[6].isNotEmpty() }
    }.getOrDefault(false)

    private fun cleanVersion(raw: String): String? = raw.trim().removePrefix("v").removePrefix("V")
        .takeIf { it.matches(Regex("\\d+(?:\\.\\d+)*(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?")) }

    private data class Version(val nums: List<Long>, val pre: List<String>?)
    private fun parseVersion(raw: String): Version? {
        val s = cleanVersion(raw) ?: return null
        val noBuild = s.substringBefore('+')
        val parts = noBuild.split('-', limit = 2)
        val nums = parts[0].split('.').map { it.toLongOrNull() ?: return null }
        return Version(nums, parts.getOrNull(1)?.split('.'))
    }

    private fun compare(a: Version, b: Version): Int {
        for (i in 0 until maxOf(a.nums.size, b.nums.size)) {
            val c = (a.nums.getOrElse(i) { 0 }).compareTo(b.nums.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        if (a.pre == null) return if (b.pre == null) 0 else 1
        if (b.pre == null) return -1
        for (i in 0 until maxOf(a.pre.size, b.pre.size)) {
            val x = a.pre.getOrNull(i) ?: return -1
            val y = b.pre.getOrNull(i) ?: return 1
            val xn = x.toLongOrNull(); val yn = y.toLongOrNull()
            val c = if (xn != null && yn != null) xn.compareTo(yn) else if (xn != null) -1 else if (yn != null) 1 else x.compareTo(y)
            if (c != 0) return c
        }
        return 0
    }
}

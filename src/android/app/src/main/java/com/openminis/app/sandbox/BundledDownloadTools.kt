package com.openminis.app.sandbox

/** Offline Noble arm64 downloads. No apt, network, global configure, or dependency bypass. */
internal object BundledDownloadTools {
    const val ASSET_DIR = "deb-offline/download-tools"
    const val PROBE = "/usr/bin/curl --version >/dev/null 2>&1 && /usr/bin/wget --version >/dev/null 2>&1"

    // These are shipped tools, not user install intent for dpkg-world restore.
    val PACKAGE_NAMES = setOf(
        "curl", "wget", "libbrotli1", "libcurl4t64", "libgssapi-krb5-2",
        "libk5crypto3", "libkeyutils1", "libkrb5-3", "libkrb5support0",
        "libldap2", "libnghttp2-14", "libpsl5t64", "librtmp1", "libsasl2-2",
        "libsasl2-modules-db", "libssh-4",
    )

    private val debName = Regex("[A-Za-z0-9][A-Za-z0-9.+_~%:-]*\\.deb")

    fun installCommand(names: List<String>): String {
        require(names.isNotEmpty() && names.distinct().size == names.size)
        require(names.all { debName.matches(it) })
        require(names.any { it.startsWith("curl_") } && names.any { it.startsWith("wget_") })
        val paths = names.sorted().joinToString(" ") { "'/tmp/deb-download-tools/$it'" }
        // Reinstall identical versions to repair missing libraries, but never
        // downgrade a user's newer packages. Preserve conffiles without a prompt.
        return "TMPDIR=/tmp/ DEBIAN_FRONTEND=noninteractive " +
            "dpkg --refuse-downgrade --force-confdef --force-confold -i $paths"
    }
}

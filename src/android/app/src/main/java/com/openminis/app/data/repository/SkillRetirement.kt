package com.openminis.app.data.repository

/**
 * Pure retirement policy for bundled sub-agent skills that no longer ship.
 *
 * The migration only removes a copy whose normalized on-disk SKILL.md matches
 * a released historical bundle byte-for-byte. A user-edited or re-imported
 * skill is kept. No Android imports so the policy is unit-testable on the JVM.
 */
object SkillRetirement {

    /**
     * Retired bundled sub-agent skills. These assets no longer ship, but
     * older installs may still have an untouched copy on disk. The
     * migration only removes a copy whose exact content matches a shipped
     * historical version — a user-edited or re-imported skill is kept.
     *
     * Fingerprints are SHA-256 of the normalized on-disk SKILL.md the
     * old installer wrote (frontmatter + body), covering every released
     * version of the two retired assets.
     */
    val RETIRED_BUNDLED_SKILL_FINGERPRINTS: Map<String, Set<String>> = mapOf(
        "general-agent" to setOf(
            "0e4719bc77a9b6113c3f373351c5738351d01eadd0a98f95297b74c5fe2942d7",
            "1babe9196c140c52e3d6ba023bbdfdda9f889f91da4b143d12894796b46242fb",
            "33244b4bd00f6944b84b8ab204bf15d5116be4aa6d05a2c5b015c2981ede2fd3",
            "6abd56bdc64054019c3cd17c1db050998b68463150f72f6cb6548dc657f2b2fe",
            "97d5763e4f46e8bbb142134bf2246bd4b5145ad736c674ef8bcefe2c57422eac",
            "9a17d4ab74d747673e96d7c405d9d4a34a4f9a76112d25cc09f8bc9998c29f8c",
            "9ae3e497872dcf60b06b257720939d52fc76bc0f4907c5893d5b64f16888619b",
            "a5cee01ffc8d2d29b2e57b83cb9af0ac74deb513531f9c67c5e98e6d085b44bf",
            "b2da7662bd819fa2822386a157e11d0d76da92aaedcae7f55f835207d3b43053",
            "b8fc2b1da05eadef9f5aeff76d81eaafd8aa8fc74f87dc36260ba5a0c67948f9",
            "c53bb67648314e2b667a7d858d0243c57fe3cb5b26a8e39c62dd87bbe5107f35",
            "d91696d325d5dc839bf61f012d8c0a7a097e82fc1ca0acd00b45e1fa480f44b6",
            "fcd8de08444aa866a07898ddc6c75e5b1b29e21c6c8cd98dd426290707276345",
        ),
        "read-only-researcher" to setOf(
            "04f896f1cf98ce0786c61350c464b6c4390dcadae3081dc173537db28a6ad771",
            "1647384bad5a422848b953de02a554cf123497526a8c76dca8b03986bc0a6039",
            "2525d7c1347ea41089a8e441c1cb27a4ed9d9249da91892f8c31de90a665dc40",
            "28a6a0ceaf61950e9e1bf64b5d5883ef053e8dd00f2115c08b84982635703ab3",
            "49b937974bdb655d05cbdef3e9e9965cf0cc77a89ee2753e628cd5eb43334f0f",
            "8461e01695ddc988ec4d1ebfff4ff118923e2b5d5b2896a59b65216d24686a32",
            "870fac9fc2a2eba2d1102b9c782a64ad5f816f87e4dd0ebe10e2cadf2a3f2030",
            "adcdd67c8b1ea54f8faeb0ceae893ae4fa6695bf70b39525ae25d3d058dd486e",
            "cf5475c0f9e8f893b25dc632acb48901f5ebb69068146035230f3ef0d22de42a",
            "eeee698f4e0f9f6b0b9fd776f900fc54b1cb5bc759265bcf5ea1c59cef194c48",
            "f7e3855c7b9ac46c72396e257436af0688f9d1dd2dd29eb8cb8bde8d1825d68e",
        ),
    )

    /**
     * True when [content] is a byte-for-byte normalized copy of a retired
     * bundled skill that shipped in an earlier release. Pure so the
     * migration can be unit-tested without Android.
     */
    fun isRetiredBundledSkillCopy(id: String, content: String): Boolean {
        val known = RETIRED_BUNDLED_SKILL_FINGERPRINTS[id] ?: return false
        val normalized = content.replace("\r\n", "\n").replace('\r', '\n').trimEnd('\n')
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return digest in known
    }
}

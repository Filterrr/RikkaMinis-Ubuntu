package com.openminis.app.icons

import com.openminis.app.ProductionSources
import java.io.DataInputStream
import java.io.File
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Pure-JVM regression guards for the selected B1 sailboat artwork and resources. */
class LauncherB1ResourceTest {
    private val mainRoot by lazy {
        requireNotNull(ProductionSources.mainRoot()) { "Production source root not found" }
    }
    private val res by lazy { File(mainRoot, "../../../../res").canonicalFile }
    private val repoRoot by lazy {
        generateSequence(mainRoot.canonicalFile) { it.parentFile }
            .firstOrNull { File(it, "src/android/app/src/main/res").canonicalFile == res }
            ?: error("Repository root not found from $mainRoot")
    }
    private val masters by lazy { File(repoRoot, "assets/launcher-p2") }
    private val b1 by lazy { File(masters, "b1") }
    private val densities = linkedMapOf(
        "mdpi" to (48 to 108), "hdpi" to (72 to 162),
        "xhdpi" to (96 to 216), "xxhdpi" to (144 to 324),
        "xxxhdpi" to (192 to 432),
    )
    private val androidNs = "http://schemas.android.com/apk/res/android"
    private val svgNs = "http://www.w3.org/2000/svg"
    private val allowedNames = setOf(
        "ic_launcher", "ic_launcher_foreground", "ic_launcher_background", "ic_launcher_monochrome",
    )

    @Test
    fun activeVariantAndAssetPointersSelectTheApprovedB1Masters() {
        val parent = json(File(masters, "manifest.json"))
        assertEquals("B1", parent.getString("active_variant"))
        val active = parent.getJSONObject("active_assets")
        assertEquals("b1/manifest.json", active.getString("manifest"))
        assertEquals("b1/b1_background_1536.png", active.getString("background"))
        assertEquals("b1/b1_preview_1024.png", active.getString("preview"))
        assertEquals("b1/b1_full_1536.png", active.getString("full"))

        val manifest = json(File(b1, "manifest.json"))
        assertEquals("B1", manifest.getString("selected"))
        assertEquals("P2", manifest.getString("base"))
        assertEquals(1536, manifest.getInt("native_pixels"))
        assertEquals(1024, manifest.getInt("preview_pixels"))
        assertEquals("帆影", manifest.getString("name"))
        assertEquals("B1", manifest.getJSONObject("vessel").getString("id"))
    }

    @Test
    fun allSixB1MastersAndTheRetainedP2ForegroundMatchApprovedDigests() {
        val approved = linkedMapOf(
            "b1.svg" to "9734b642fcc531971e6c1a8dcdc5ca36d062106596a98935895d36dc07646e68",
            "b1_background_1536.png" to "f2c85e19bf4b7e400f7199a2a28f0339fc6480d4d682cf57890c60ea4a5b413c",
            "b1_boat_1536.png" to "74a1d11f6863d753a82a40f459bbef9e7726b1ad4ad1b952ff0b6327baf5f674",
            "b1_boat_mask_1536.png" to "db8c89b631a323bbf54b31914a2f767ab60b1965a8637d05f9e4ceac50997380",
            "b1_full_1536.png" to "2486369493c5a45a0782bd7fd135f814dd47c49992c924d8c45269772ec4b7f2",
            "b1_preview_1024.png" to "10f12943d385c04c5d6b7ff2b55ffe9192c1939efc202bc0c9d3bb8382874790",
        )
        val manifest = json(File(b1, "manifest.json"))
        val reported = manifest.getJSONObject("native_files_sha256")
        assertEquals(approved.keys, reported.keys().asSequence().toSet())
        for ((name, digest) in approved) {
            val file = File(b1, name)
            assertEquals("Approved B1 file changed: $name", digest, sha256(file))
            assertEquals("Manifest checksum for $name", digest, reported.getString(name))
        }
        assertEquals(
            "d4accf86c3c018d07c2028ec59f14bfd1097c0e4cc34d6fde7355f6d68cee34f",
            sha256(File(masters, "p2_foreground_1536.png")),
        )
        assertEquals(manifest.getString("original_bird_sha256"), sha256(File(masters, "p2_foreground_1536.png")))
        assertEquals(
            "10f12943d385c04c5d6b7ff2b55ffe9192c1939efc202bc0c9d3bb8382874790",
            manifest.getString("source_preview_sha256"),
        )
    }

    @Test
    fun B1PngMastersHaveApprovedDimensionsAndPixelFormats() {
        assertPng(File(b1, "b1_background_1536.png"), 1536, 2)
        assertPng(File(b1, "b1_boat_1536.png"), 1536, 6)
        assertPng(File(b1, "b1_full_1536.png"), 1536, 6)
        // A single-channel grayscale mask is valid; it need not carry alpha.
        assertPng(File(b1, "b1_boat_mask_1536.png"), 1536, 0)
        assertPng(File(b1, "b1_preview_1024.png"), 1024, 6)
    }

    @Test
    fun B1SvgKeepsTheApprovedP2BirdAndManifestMatchedSixPartVessel() {
        val manifest = json(File(b1, "manifest.json"))
        val parent = json(File(masters, "manifest.json"))
        val svg = xml(File(b1, "b1.svg"))
        assertEquals("svg", svg.localName)
        assertEquals(svgNs, svg.namespaceURI)
        val scene = svg.elements("g").single { it.getAttribute("id") == "scene" }
        val bird = scene.elements("g").single { it.getAttribute("id") == "approved-p2-bird" }
        assertEquals("translate(512 512) scale(1.17) translate(-540 -475)", bird.getAttribute("transform"))
        val expectedBird = parent.getJSONObject("geometry").getJSONArray("paths").strings()
        assertEquals(expectedBird, bird.elements("path").map { it.getAttribute("d") })
        assertEquals(3, bird.elements("path").size)

        val vessel = scene.elements("g").single { it.getAttribute("id") == "vessel" }
        val parts = manifest.getJSONObject("vessel").getJSONArray("parts")
        assertEquals(6, parts.length())
        assertEquals((0 until parts.length()).map { parts.getJSONObject(it).getString("d") },
            vessel.elements("path").map { it.getAttribute("d") })
        assertEquals(6, vessel.elements("path").size)
        val forbidden = b1.walkTopDown().filter { it.isFile &&
            (it.nameWithoutExtension.contains("b2", ignoreCase = true) ||
                it.nameWithoutExtension.contains("c1", ignoreCase = true))
        }.map { it.relativeTo(b1).invariantSeparatorsPath }.toList()
        assertTrue("B2/C1 assets must not be present in selected B1 sources: $forbidden", forbidden.isEmpty())
    }

    @Test
    fun generatedInventoryPinsB1SelectionAll34ResourcesAndUnchangedMono() {
        val inventory = json(File(masters, "android_resources.json"))
        assertEquals("P2", inventory.getString("selected"))
        assertEquals("B1", inventory.getString("variant"))
        assertEquals("sea and sailboat in background only", inventory.getString("environment"))
        assertEquals(
            "10f12943d385c04c5d6b7ff2b55ffe9192c1939efc202bc0c9d3bb8382874790",
            inventory.getString("active_preview_sha256"),
        )
        val records = inventory.getJSONObject("files")
        val expected = mutableSetOf(
            "drawable-nodpi/ic_launcher_monochrome.png", "drawable/ic_launcher_monochrome.xml",
            "mipmap-anydpi-v26/ic_launcher.xml", "mipmap-night-anydpi-v26/ic_launcher.xml",
        )
        for (theme in listOf("", "night-")) for (density in densities.keys) {
            for (name in listOf("ic_launcher.png", "ic_launcher_foreground.png", "ic_launcher_background.png")) {
                expected += "mipmap-$theme$density/$name"
            }
        }
        assertEquals(34, expected.size)
        assertEquals(expected, records.keys().asSequence().toSet())

        val actual = res.walkTopDown().filter { it.isFile && it.extension in setOf("png", "xml") &&
            (it.parentFile.name.startsWith("mipmap") || it.parentFile.name.startsWith("drawable")) &&
            it.nameWithoutExtension in allowedNames
        }.map { it.relativeTo(res).invariantSeparatorsPath }.toSet()
        assertEquals("Unexpected launcher qualifiers", expected, actual)
        for (name in expected) {
            val file = File(res, name)
            val record = records.getJSONObject(name)
            assertEquals("Inventory digest: $name", record.getString("sha256"), sha256(file))
            if (file.extension == "png") {
                val header = pngHeader(file)
                assertEquals("Inventory width: $name", header.width, record.getInt("width"))
                assertEquals("Inventory height: $name", header.height, record.getInt("height"))
                assertEquals("Inventory mode: $name", if (header.colorType == 6) "RGBA" else "RGB",
                    record.getString("mode"))
            }
        }
        assertEquals("faed6925e4624b91f68aeca99a9a3ed6e635064bc238550b0fb6196d0cda0a86",
            sha256(File(res, "drawable-nodpi/ic_launcher_monochrome.png")))
        assertEquals("c3fba60efa63e651387fc897d238fd0a582afe5b3c805d50adb1f050e9498f97",
            sha256(File(res, "drawable/ic_launcher_monochrome.xml")))
        assertEquals("faed6925e4624b91f68aeca99a9a3ed6e635064bc238550b0fb6196d0cda0a86",
            records.getJSONObject("drawable-nodpi/ic_launcher_monochrome.png").getString("sha256"))
        assertEquals("c3fba60efa63e651387fc897d238fd0a582afe5b3c805d50adb1f050e9498f97",
            records.getJSONObject("drawable/ic_launcher_monochrome.xml").getString("sha256"))
    }

    @Test
    fun lightAndNightLauncherPngsRemainByteIdenticalAndB1BuildDocsExist() {
        for (density in densities.keys) for (name in listOf(
            "ic_launcher.png", "ic_launcher_foreground.png", "ic_launcher_background.png",
        )) {
            assertEquals("Day/night mismatch at $density/$name",
                sha256(File(res, "mipmap-$density/$name")),
                sha256(File(res, "mipmap-night-$density/$name")))
        }
        assertEquals(sha256(File(res, "mipmap-anydpi-v26/ic_launcher.xml")),
            sha256(File(res, "mipmap-night-anydpi-v26/ic_launcher.xml")))

        val renderer = listOf(File(b1, "render_b1.py"), File(masters, "render_b1.py"))
            .firstOrNull { it.isFile && it.length() > 0 }
        assertTrue("B1 renderer missing or empty", renderer != null)
        val readme = listOf(File(b1, "README.md"), File(masters, "README.md"))
            .firstOrNull { it.isFile && it.length() > 0 }
        assertTrue("B1 resource README missing or empty", readme != null)
    }

    private data class PngHeader(val width: Int, val height: Int, val colorType: Int)

    /** IHDR-only inspection avoids Android, AWT and ImageIO dependencies. */
    private fun pngHeader(file: File): PngHeader {
        DataInputStream(requireFile(file).inputStream().buffered()).use { input ->
            val signature = ByteArray(8)
            input.readFully(signature)
            assertTrue("Not a PNG: $file", signature.contentEquals(
                byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)))
            assertEquals("$file IHDR length", 13, input.readInt())
            assertEquals("$file first chunk must be IHDR", 0x49484452, input.readInt())
            val width = input.readInt()
            val height = input.readInt()
            val bitDepth = input.readUnsignedByte()
            val colorType = input.readUnsignedByte()
            val depths = mapOf(0 to setOf(1, 2, 4, 8, 16), 2 to setOf(8, 16),
                3 to setOf(1, 2, 4, 8), 4 to setOf(8, 16), 6 to setOf(8, 16))
            assertTrue("$file invalid PNG bit depth/color type: $bitDepth/$colorType",
                bitDepth in depths.getOrElse(colorType) { emptySet() })
            assertTrue("$file invalid dimensions", width > 0 && height > 0)
            assertEquals("$file compression method", 0, input.readUnsignedByte())
            assertEquals("$file filter method", 0, input.readUnsignedByte())
            assertTrue("$file interlace method", input.readUnsignedByte() in 0..1)
            input.readInt() // Require the complete IHDR, including CRC.
            return PngHeader(width, height, colorType)
        }
    }

    private fun assertPng(file: File, size: Int, colorType: Int) {
        val header = pngHeader(file)
        assertEquals("$file width", size, header.width)
        assertEquals("$file height", size, header.height)
        assertEquals("$file color type", colorType, header.colorType)
    }

    private fun requireFile(file: File): File {
        assertTrue("Missing or empty file: $file", file.isFile && file.length() > 0)
        return file
    }

    private fun json(file: File): JSONObject = JSONObject(requireFile(file).readText())

    private fun xml(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        factory.setXIncludeAware(false)
        factory.setExpandEntityReferences(false)
        return factory.newDocumentBuilder().parse(requireFile(file)).documentElement
    }

    private fun Element.elements(name: String): List<Element> {
        val nodes = getElementsByTagNameNS(svgNs, name)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun org.json.JSONArray.strings(): List<String> =
        (0 until length()).map { getString(it) }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        requireFile(file).inputStream().buffered().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}

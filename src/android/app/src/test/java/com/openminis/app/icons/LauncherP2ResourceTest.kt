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

/** Filesystem-only guards: no Android runtime, generated R, AWT or ImageIO. */
class LauncherP2ResourceTest {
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
    private val densities = linkedMapOf(
        "mdpi" to (48 to 108), "hdpi" to (72 to 162),
        "xhdpi" to (96 to 216), "xxhdpi" to (144 to 324),
        "xxxhdpi" to (192 to 432),
    )
    private val androidNs = "http://schemas.android.com/apk/res/android"
    private val allowedNames = setOf(
        "ic_launcher", "ic_launcher_foreground", "ic_launcher_background", "ic_launcher_monochrome",
    )

    @Test
    fun legacyIconsArePngAtEveryDayAndNightDensity() {
        for (theme in listOf("", "night-")) for ((density, sizes) in densities) {
            val file = File(res, "mipmap-$theme$density/ic_launcher.png")
            assertSquarePng(file, sizes.first)
        }
    }

    @Test
    fun adaptiveLayersHaveCorrectDimensionsAndColorTypes() {
        for (theme in listOf("", "night-")) for ((density, sizes) in densities) {
            val directory = File(res, "mipmap-$theme$density")
            val foreground = File(directory, "ic_launcher_foreground.png")
            val background = File(directory, "ic_launcher_background.png")
            assertEquals("$foreground must be RGBA", 6, assertSquarePng(foreground, sizes.second).colorType)
            assertTrue("$background must be RGB or RGBA",
                assertSquarePng(background, sizes.second).colorType in setOf(2, 6))
        }
    }

    @Test
    fun adaptiveXmlUsesTheSameQualifierResolvedLayersForBothThemes() {
        val expected = mapOf(
            "background" to "@mipmap/ic_launcher_background",
            "foreground" to "@mipmap/ic_launcher_foreground",
            "monochrome" to "@drawable/ic_launcher_monochrome",
        )
        for (directory in listOf("mipmap-anydpi-v26", "mipmap-night-anydpi-v26")) {
            val file = File(res, "$directory/ic_launcher.xml")
            val root = xml(file)
            assertEquals(file.path, "adaptive-icon", root.tagName)
            val children = children(root)
            assertEquals("$file layer count", 3, children.size)
            assertEquals("$file layer names", expected.keys, children.map { it.tagName }.toSet())
            for (child in children) {
                assertEquals("$file ${child.tagName}", expected.getValue(child.tagName),
                    child.getAttributeNS(androidNs, "drawable"))
            }
        }
    }

    @Test
    fun manifestApplicationUsesTheCanonicalLauncherResource() {
        val file = File(res.parentFile, "AndroidManifest.xml")
        val root = xml(file)
        assertEquals("manifest", root.tagName)
        val applications = children(root).filter { it.tagName == "application" }
        assertEquals("Exactly one application declaration", 1, applications.size)
        assertEquals("@mipmap/ic_launcher", applications.single().getAttributeNS(androidNs, "icon"))
    }

    @Test
    fun launcherResourcesAndXmlReferencesHaveNoObsoleteVariantNames() {
        assertTrue("Resource directory missing: $res", res.isDirectory)
        val launcherReference = Regex("@(?:[A-Za-z0-9_.]+:)?(?:mipmap|drawable)/([A-Za-z0-9_]+)")
        val files = res.walkTopDown().filter { it.isFile }.toList()
        assertTrue("Resource directory is empty", files.isNotEmpty())
        for (file in files) {
            if (file.nameWithoutExtension.startsWith("ic_launcher")) {
                assertTrue("Obsolete launcher resource: $file", file.nameWithoutExtension in allowedNames)
            }
            if (file.extension != "xml") continue
            val root = xml(file)
            val elements = root.getElementsByTagName("*")
            // Include the root: a values resource or bitmap reference can live there too.
            val all = listOf(root) + (0 until elements.length).map { elements.item(it) as Element }
            for (element in all) for (index in 0 until element.attributes.length) {
                val attribute = element.attributes.item(index)
                if (attribute.nodeName == "name" && attribute.nodeValue.startsWith("ic_launcher")) {
                    assertTrue("Obsolete named launcher resource in $file: ${attribute.nodeValue}",
                        attribute.nodeValue in allowedNames)
                }
                for (match in launcherReference.findAll(attribute.nodeValue)) {
                    val name = match.groupValues[1]
                    if (name.startsWith("ic_launcher")) {
                        assertTrue("Obsolete launcher reference in $file: $name", name in allowedNames)
                    }
                }
            }
        }
    }

    @Test
    fun monochromeVectorUsesTheExactThreeApprovedP2Shapes() {
        val root = xml(File(res, "drawable/ic_launcher_monochrome.xml"))
        assertEquals("vector", root.tagName)
        assertEquals(108.0, root.android("viewportWidth").toDouble(), 0.0)
        assertEquals(108.0, root.android("viewportHeight").toDouble(), 0.0)
        val groups = children(root)
        assertEquals("Exactly one transformed group, not the old arcs", 1, groups.size)
        val group = groups.single()
        assertEquals("group", group.tagName)
        assertEquals(0.082265625, group.android("scaleX").toDouble(), 1e-12)
        assertEquals(0.082265625, group.android("scaleY").toDouble(), 1e-12)
        assertEquals(9.5765625, group.android("translateX").toDouble(), 1e-12)
        assertEquals(14.923828125, group.android("translateY").toDouble(), 1e-12)
        val paths = children(group)
        assertEquals(3, paths.size)
        assertEquals(expectedPaths, manifestPaths())
        assertEquals(expectedPaths, paths.map { it.android("pathData") })
        for (path in paths) {
            assertEquals("path", path.tagName)
            assertEquals("#FFFFFFFF", path.android("fillColor"))
            assertTrue("No leftover arc strokes", !path.hasAttributeNS(androidNs, "strokeColor"))
            assertTrue("No leftover arc widths", !path.hasAttributeNS(androidNs, "strokeWidth"))
            assertTrue("No hidden nested geometry", children(path).isEmpty())
            for ((name, value) in mapOf("fillAlpha" to 1.0, "trimPathStart" to 0.0,
                "trimPathEnd" to 1.0, "trimPathOffset" to 0.0)) {
                if (path.hasAttributeNS(androidNs, name)) {
                    assertEquals(name, value, path.android(name).toDouble(), 0.0)
                }
            }
        }
    }

    @Test
    fun retainedMonochromePngIsExactly432Rgba() {
        val file = File(res, "drawable-nodpi/ic_launcher_monochrome.png")
        assertEquals("Monochrome must retain RGBA", 6, assertSquarePng(file, 432).colorType)
    }

    @Test
    fun selectedP2ManifestPinsTheOriginalCanvasAndGeometry() {
        val m = JSONObject(requireFile(File(masters, "manifest.json")).readText())
        assertEquals("P2", m.getString("selected"))
        assertEquals(1536, m.getInt("native_pixels"))
        assertEquals(1024, m.getInt("preview_pixels"))
        val g = m.getJSONObject("geometry")
        assertEquals(72.0, g.getDouble("visible_canvas_dp"), 0.0)
        assertEquals(108.0, g.getDouble("adaptive_canvas_dp"), 0.0)
        assertEquals(33.0, g.getDouble("safe_radius_dp"), 0.0)
        assertEquals(expectedPaths, manifestPaths())
        val t = g.getJSONObject("source_transform")
        assertEquals(1.17, t.getDouble("scale"), 0.0)
        assertEquals(-119.8, t.getDouble("translate_x"), 0.0)
        assertEquals(-43.75, t.getDouble("translate_y"), 0.0)
    }

    @Test
    fun native1536MastersAnd1024PreviewMatchTheApprovedOriginals() {
        for (layer in listOf("full", "foreground", "background", "mono")) {
            val file = File(masters, "p2_${layer}_1536.png")
            val header = assertSquarePng(file, 1536)
            assertTrue("$file must be RGB or RGBA", header.colorType in setOf(2, 6))
            if (layer in setOf("foreground", "mono")) assertEquals(6, header.colorType)
        }
        assertSquarePng(File(masters, "p2_preview_1024.png"), 1024)
        // Lock the approved originals, not merely self-reported manifest checksums.
        val approved = mapOf(
            "p2_full_1536.png" to "994274cd9c6dbaa00b3cecf241767614c17b3649aa081c8a447e8ed9b7bcd4b7",
            "p2_foreground_1536.png" to "d4accf86c3c018d07c2028ec59f14bfd1097c0e4cc34d6fde7355f6d68cee34f",
            "p2_mono_1536.png" to "481d58d32b9e5d8a592e0e7bda1a410fe4a6ca8cf61446d6ee7439c5c6d01024",
            "p2_preview_1024.png" to "99059cfff56c7895bef946e7003154c3e09a9279253f28dd27b79fc68ada4a9c",
        )
        for ((name, hash) in approved) assertEquals("Approved P2 changed: $name", hash, sha256(File(masters, name)))
        val metadata = JSONObject(requireFile(File(masters, "manifest.json")).readText())
        val hashes = metadata.getJSONObject("native_files_sha256")
        for (name in hashes.keys()) assertEquals(name, hashes.getString(name), sha256(File(masters, name)))
    }

    @Test
    fun selectedP2KeepsSvgAndRendererWithoutLossyOrFake2048Variants() {
        val root = xml(File(masters, "p2.svg"))
        assertEquals("svg", root.localName)
        assertEquals("http://www.w3.org/2000/svg", root.namespaceURI)
        val paths = root.getElementsByTagNameNS("http://www.w3.org/2000/svg", "path")
        assertEquals(3, paths.length)
        assertEquals(expectedPaths, (0 until paths.length).map { (paths.item(it) as Element).getAttribute("d") })
        for (file in listOf(File(masters, "render_p2.py"), File(repoRoot, "scripts/generate_p2_launcher.py"))) {
            assertTrue("Rendering source missing: $file", requireFile(file).readText().isNotBlank())
        }
        val bad = masters.walkTopDown().filter { it.isFile &&
            (it.extension.lowercase() in setOf("jpg", "jpeg", "webp") || "2048" in it.name)
        }.map { it.relativeTo(masters).path }.toList()
        assertTrue("No lossy or fake upscaled masters: $bad", bad.isEmpty())
    }

    @Test
    fun fixedP2DayAndNightLayersAreByteIdentical() {
        for (density in densities.keys) for (name in listOf("ic_launcher.png", "ic_launcher_foreground.png", "ic_launcher_background.png")) {
            assertEquals("P2 must not switch designs at night", sha256(File(res, "mipmap-$density/$name")),
                sha256(File(res, "mipmap-night-$density/$name")))
        }
        assertEquals(sha256(File(res, "mipmap-anydpi-v26/ic_launcher.xml")),
            sha256(File(res, "mipmap-night-anydpi-v26/ic_launcher.xml")))
    }

    @Test
    fun inventoryPinsAll34GeneratedP2Resources() {
        val inventory = JSONObject(requireFile(File(masters, "android_resources.json")).readText())
        assertEquals("P2", inventory.getString("selected"))
        val records = inventory.getJSONObject("files")
        val expected = mutableSetOf("drawable-nodpi/ic_launcher_monochrome.png", "drawable/ic_launcher_monochrome.xml",
            "mipmap-anydpi-v26/ic_launcher.xml", "mipmap-night-anydpi-v26/ic_launcher.xml")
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
            assertEquals(name, record.getString("sha256"), sha256(file))
            if (file.extension == "png") {
                val header = pngHeader(file)
                assertEquals(name, header.width, record.getInt("width"))
                assertEquals(name, header.height, record.getInt("height"))
                assertEquals(name, if (header.colorType == 6) "RGBA" else "RGB", record.getString("mode"))
            }
        }
    }

    private data class PngHeader(val width: Int, val height: Int, val colorType: Int)

    /** Header checks intentionally do not claim pixel equality or full PNG decoding. */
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
            input.readInt() // Require the complete IHDR, including its CRC field.
            return PngHeader(width, height, colorType)
        }
    }

    private fun assertSquarePng(file: File, size: Int): PngHeader {
        val header = pngHeader(file)
        assertEquals("$file width", size, header.width)
        assertEquals("$file height", size, header.height)
        return header
    }

    private fun requireFile(file: File): File {
        assertTrue("Missing or empty file: $file", file.isFile && file.length() > 0)
        return file
    }

    private fun xml(file: File): Element {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        return factory.newDocumentBuilder().parse(requireFile(file)).documentElement
    }

    private fun children(element: Element): List<Element> =
        (0 until element.childNodes.length).mapNotNull { element.childNodes.item(it) as? Element }

    private fun Element.android(name: String): String = getAttributeNS(androidNs, name)

    private val expectedPaths = listOf(
        "M539 526 C621 443 696 360 763 278 C725 421 648 512 557 567 Z",
        "M487 572 C470 489 423 386 310 267 C437 296 537 386 566 481 L579 544 L538 594 Z",
        "M309 648 L437 570 C494 554 546 560 590 534 C629 509 644 470 680 464 C703 459 722 467 736 484 L786 499 L735 508 C709 541 678 573 634 594 C574 619 497 620 430 618 L330 677 L343 648 L304 662 Z",
    )

    private fun manifestPaths(): List<String> {
        val paths = JSONObject(requireFile(File(masters, "manifest.json")).readText())
            .getJSONObject("geometry").getJSONArray("paths")
        return (0 until paths.length()).map { paths.getString(it) }
    }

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

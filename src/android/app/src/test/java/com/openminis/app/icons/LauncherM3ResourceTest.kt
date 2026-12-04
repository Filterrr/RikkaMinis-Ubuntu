package com.openminis.app.icons

import com.openminis.app.ProductionSources
import java.io.DataInputStream
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** Filesystem-only guards: no Android runtime, generated R, AWT or ImageIO. */
class LauncherM3ResourceTest {
    private val mainRoot by lazy {
        requireNotNull(ProductionSources.mainRoot()) { "Production source root not found" }
    }
    private val res by lazy { File(mainRoot, "../../../../res").canonicalFile }
    private val repoRoot by lazy {
        generateSequence(mainRoot.canonicalFile) { it.parentFile }
            .firstOrNull { File(it, "src/android/app/src/main/res").canonicalFile == res }
            ?: error("Repository root not found from $mainRoot")
    }
    private val masters by lazy { File(repoRoot, "assets/launcher-m3") }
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
    fun monochromeVectorIsTheTwoOpenRoundWhiteM3ArcsNotTheOldMark() {
        val file = File(res, "drawable/ic_launcher_monochrome.xml")
        val root = xml(file)
        assertEquals("vector", root.tagName)
        assertEquals(108.0, root.android("viewportWidth").toDouble(), 0.01)
        assertEquals(108.0, root.android("viewportHeight").toDouble(), 0.01)
        val paths = children(root)
        assertEquals("M3 has exactly two paths, with no transformed wrapper", 2, paths.size)
        for (path in paths) {
            assertEquals("path", path.tagName)
            assertTrue("Monochrome strokes must be opaque white",
                path.android("strokeColor").lowercase() in setOf("#fff", "#ffffff", "#ffffffff", "@android:color/white"))
            assertEquals("round", path.android("strokeLineCap"))
            assertEquals("M3 stroke width", 6.48, path.android("strokeWidth").toDouble(), 0.4)
            assertTrue("M3 arcs must have no visible fill",
                path.android("fillColor").lowercase() in setOf("", "#0000", "#00000000", "@android:color/transparent"))
            for (alpha in listOf("strokeAlpha", "trimPathEnd")) {
                if (path.hasAttributeNS(androidNs, alpha)) {
                    assertEquals(alpha, 1.0, path.android(alpha).toDouble(), 0.001)
                }
            }
            for (trim in listOf("trimPathStart", "trimPathOffset")) {
                if (path.hasAttributeNS(androidNs, trim)) {
                    assertEquals(trim, 0.0, path.android(trim).toDouble(), 0.001)
                }
            }
        }
        val arcs = paths.map { parseCircularArcs(it.android("pathData")) }.sortedByDescending { it.second.first().radius }
        // Tolerances admit rounded exports, not the former 22/15.7-radius, 5.2-width mark.
        // Accept either consistent SVG (y-down) or mathematical (y-up) angle convention.
        assertTrue("M3 outer/inner starts, radii and open sweeps must match together",
            listOf(1, -1).any { direction ->
                matchesM3(arcs[0], 26.26, 140.0, 300.0, direction) &&
                    matchesM3(arcs[1], 18.65, 330.0, 275.0, direction)
            })
    }

    @Test
    fun retainedMonochromePngStillHasAnAlphaChannel() {
        val file = File(res, "drawable-nodpi/ic_launcher_monochrome.png")
        val header = pngHeader(file)
        assertTrue("$file must be square and nonempty", header.width > 0 && header.width == header.height)
        assertTrue("$file must retain an alpha channel", header.colorType in setOf(4, 6))
        // IHDR proves an alpha channel exists, not that visible pixels are white.
    }

    @Test
    fun losslessMastersRetainTheirPromisedResolutionAndLayerTypes() {
        for (theme in listOf("day", "night")) {
            for (layer in listOf("", "_foreground", "_background")) {
                val file = File(masters, "m3_$theme${layer}_2048.png")
                val header = assertSquarePng(file, 2048)
                if (layer == "_foreground") {
                    assertEquals("$file must be RGBA", 6, header.colorType)
                } else {
                    assertTrue("$file must be RGB or RGBA", header.colorType in setOf(2, 6))
                }
            }
            assertSquarePng(File(masters, "m3_${theme}_1024.png"), 1024)
        }
    }

    @Test
    fun selectedM3KeepsSvgAndRenderingSourcesWithoutLossyAssetVariants() {
        assertTrue("M3 master directory missing: $masters", masters.isDirectory)
        val manifest = requireFile(File(masters, "manifest.json"))
        assertEquals("M3", JSONObject(manifest.readText()).getString("selected"))
        for (theme in listOf("day", "night")) {
            val file = File(masters, "m3_$theme.svg")
            val root = xml(file)
            assertEquals("$file must be an SVG document", "svg", root.localName)
            assertEquals("http://www.w3.org/2000/svg", root.namespaceURI)
        }
        for (file in listOf(File(masters, "render_m3.py"), File(repoRoot, "scripts/generate_m3_launcher.py"))) {
            assertTrue("Rendering source missing or blank: $file", requireFile(file).readText().isNotBlank())
        }
        val lossy = masters.walkTopDown().filter {
            it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "webp")
        }.map { it.relativeTo(masters).path }.toList()
        assertTrue("Lossy variants are forbidden under assets/launcher-m3: $lossy", lossy.isEmpty())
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

    private data class Point(val x: Double, val y: Double)
    private data class Arc(val radius: Double, val end: Point, val large: Boolean, val clockwise: Boolean)

    /** Support absolute/relative circular A segments, including implicit repeated A commands. */
    private fun parseCircularArcs(data: String): Pair<Point, List<Arc>> {
        val token = Regex("""[A-Za-z]|[-+]?(?:\d*\.\d+|\d+\.?\d*)(?:[eE][-+]?\d+)?""")
        assertTrue("Unexpected path data: $data", token.replace(data, "").all { it.isWhitespace() || it == ',' })
        val tokens = token.findAll(data).map { it.value }.toList()
        assertTrue("Each M3 path starts with one move: $data", tokens.firstOrNull() in setOf("M", "m"))
        var index = 1
        fun number(): Double {
            val result = tokens.getOrNull(index++)?.toDoubleOrNull()
            require(result != null && result.isFinite()) { "Invalid circular arc path: $data" }
            return result
        }
        fun flag(): Boolean {
            val value = number()
            require(value == 0.0 || value == 1.0) { "Invalid arc flag: $data" }
            return value == 1.0
        }
        val start = Point(number(), number())
        var current = start
        var command = ""
        val arcs = mutableListOf<Arc>()
        while (index < tokens.size) {
            if (tokens[index] == "A" || tokens[index] == "a") command = tokens[index++]
            require(command == "A" || command == "a") { "Only open circular M/A paths are expected: $data" }
            val rx = number()
            val ry = number()
            number() // Rotation has no effect on a circle.
            assertTrue("M3 arcs must be circular: $data", rx > 0 && abs(rx - ry) < 0.05)
            val large = flag()
            val clockwise = flag()
            val x = number()
            val y = number()
            val end = if (command == "a") Point(current.x + x, current.y + y) else Point(x, y)
            arcs += Arc(rx, end, large, clockwise)
            current = end
        }
        assertTrue("M3 path must contain circular arc segments: $data", arcs.isNotEmpty())
        return start to arcs
    }

    private fun matchesM3(
        path: Pair<Point, List<Arc>>, radius: Double, startAngle: Double,
        sweep: Double, direction: Int,
    ): Boolean {
        fun angle(point: Point) = Math.toDegrees(atan2(point.y - 54.0, point.x - 54.0))
        fun normalize(value: Double) = ((value % 360.0) + 360.0) % 360.0
        fun angleDistance(a: Double, b: Double): Double {
            val delta = normalize(a - b)
            return minOf(delta, 360.0 - delta)
        }
        fun onCircle(point: Point) = abs(hypot(point.x - 54.0, point.y - 54.0) - radius) <= 0.7
        var current = path.first
        if (!onCircle(current) || angleDistance(angle(current), startAngle * direction) > 3.0) return false
        var total = 0.0
        for (arc in path.second) {
            if (abs(arc.radius - radius) > 0.7 || !onCircle(arc.end)) return false
            val positive = normalize(angle(arc.end) - angle(current))
            val delta = if (arc.clockwise) positive else positive - 360.0
            if (delta * direction <= 0.0 || abs(delta) < 0.01 || abs(delta) > 359.99) return false
            if (abs(abs(delta) - 180.0) > 0.1 && arc.large != (abs(delta) > 180.0)) return false
            total += delta
            current = arc.end
        }
        return abs(total - sweep * direction) <= 3.0
    }
}

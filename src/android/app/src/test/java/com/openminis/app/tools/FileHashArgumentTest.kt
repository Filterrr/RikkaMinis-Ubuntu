package com.openminis.app.tools

import com.openminis.app.ProductionSources
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale

class FileHashArgumentTest {
    private fun args(value: Any): JSONObject = JSONObject().put("expected_hash", value)

    private fun temp(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("file-hash-argument-test").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }

    private fun write(file: File, args: JSONObject, text: String) {
        FileTransactions.withLocks(listOf(file)) { locked ->
            val target = locked.single()
            val original = FileTransactions.readExisting(target)
            FileTransactions.checkHash(target, original, FileHashArgument.parseOptional(args))
            FileTransactions.commit(listOf(FileTransactions.Change(target, original, text.toByteArray())))
        }
    }

    @Test fun omittedHashIsAbsent() {
        assertNull(FileHashArgument.parseOptional(JSONObject()))
    }

    @Test fun jsonNullHashIsAbsent() {
        assertTrue(args(JSONObject.NULL).has("expected_hash"))
        assertNull(FileHashArgument.parseOptional(args(JSONObject.NULL)))
    }

    @Test fun emptyHashIsAbsent() {
        assertNull(FileHashArgument.parseOptional(args("")))
    }

    @Test fun whitespaceHashIsAbsent() {
        assertNull(FileHashArgument.parseOptional(args(" \r\n\t")))
    }

    @Test fun surroundingWhitespaceIsTrimmed() {
        val hash = "aB01".repeat(16)
        assertEquals(hash, FileHashArgument.parseOptional(args(" \t$hash\r\n")))
    }

    @Test fun wrongTypesAreRejectedInsteadOfCoerced() {
        listOf(123, true, false, JSONArray(), JSONObject()).forEach { value ->
            try {
                FileHashArgument.parseOptional(args(value))
                fail("accepted non-string precondition: $value")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("expected_hash"))
            }
        }
    }

    @Test fun absentFormsAllowNewFileCreation() = temp { dir ->
        listOf(JSONObject(), args(JSONObject.NULL), args(""), args(" \n\t")).forEachIndexed { index, input ->
            val file = File(dir, "new-$index")
            write(file, input, "new")
            assertEquals("new", file.readText())
        }
    }

    @Test fun absentFormsAllowUpdatingExistingFile() = temp { dir ->
        val file = File(dir, "existing")
        listOf(JSONObject(), args(JSONObject.NULL), args(""), args(" \n\t")).forEach { input ->
            file.writeText("old")
            write(file, input, "updated")
            assertEquals("updated", file.readText())
        }
    }

    @Test fun paddedUppercaseHashStillChecksCompleteOriginalBytes() = temp { dir ->
        val file = File(dir, "raw")
        val bytes = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + "first\r\nlast\r\n".toByteArray()
        file.writeBytes(bytes)
        val hash = FileTransactions.sha256(bytes).uppercase(Locale.ROOT)
        write(file, args(" \n$hash\t"), "updated")
        assertEquals("updated", file.readText())
    }

    @Test fun malformedNonEmptyHashNeverWrites() = temp { dir ->
        val file = File(dir, "existing").apply { writeText("original") }
        listOf("bad", "null", "undefined", "none", "0".repeat(63), "0".repeat(65), "g".repeat(64),
            "sha256=" + "0".repeat(64), "0".repeat(32) + " " + "0".repeat(32)).forEach { value ->
            try {
                write(file, args(value), "corrupted")
                fail("accepted malformed precondition: $value")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("SHA-256 hex digest"))
            }
            assertEquals("original", file.readText())
            assertEquals(listOf("existing"), dir.list()!!.toList())
        }
    }

    @Test fun wrongTypedHashNeverWrites() = temp { dir ->
        val file = File(dir, "existing").apply { writeText("original") }
        try {
            write(file, args(JSONArray()), "corrupted")
            fail("accepted array precondition")
        } catch (_: IllegalArgumentException) { }
        assertEquals("original", file.readText())
    }

    @Test fun stalePaddedHashNeverWrites() = temp { dir ->
        val file = File(dir, "existing").apply { writeText("before") }
        val hash = FileTransactions.sha256(file.readBytes())
        file.writeText("changed elsewhere")
        try {
            write(file, args(" $hash\n"), "corrupted")
            fail("accepted stale precondition")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("Version conflict"))
        }
        assertEquals("changed elsewhere", file.readText())
    }

    @Test fun providedHashDoesNotAllowCreatingMissingFile() = temp { dir ->
        val file = File(dir, "missing")
        val hash = FileTransactions.sha256(byteArrayOf())
        try {
            write(file, args(hash), "new")
            fail("accepted missing original with precondition")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("actual_sha256=missing"))
        }
        assertFalse(file.exists())
    }

    @Test fun explicitPatchHashValidationRemainsStrict() = temp { dir ->
        val file = File(dir, "existing").apply { writeText("original") }
        listOf("", " ", "null").forEach { value ->
            try {
                FileTransactions.checkHash(file, file.readBytes(), value)
                fail("explicit patch hash silently disabled: $value")
            } catch (_: IllegalArgumentException) { }
        }
        assertEquals("original", file.readText())
    }

    @Test fun bothSingleFileToolsUseOptionalParserButPatchKeepsStrictHashes() {
        listOf("FileWriteTool.kt", "FileEditTool.kt").forEach { name ->
            val source = ProductionSources.read("tools/$name")
            assertTrue("$name must use optional parsing before checking", source.contains(
                "FileTransactions.checkHash(target, original, FileHashArgument.parseOptional(args))"))
            assertTrue("$name must advertise blank/null semantics", source.contains("FileHashArgument.DESCRIPTION"))
            assertFalse("$name must not coerce JSON null", source.contains("args.has(\"expected_hash\")"))
        }
        val patch = ProductionSources.read("tools/ApplyPatchTool.kt")
        assertTrue(patch.contains("FileTransactions.checkHash(file, original, expected[patch.path])"))
        assertFalse(patch.contains("FileHashArgument.parseOptional"))
    }
}

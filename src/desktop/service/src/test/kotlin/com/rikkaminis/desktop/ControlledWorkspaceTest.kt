package com.rikkaminis.desktop

import kotlinx.serialization.json.*
import java.nio.file.*
import kotlin.test.*

class ControlledWorkspaceTest {
    private data class Fixture(val home: Path, val root: Path, val store: Store, val workspace: ControlledWorkspace, val binding: ControlledWorkspace.Binding)
    private fun args(path: String) = buildJsonObject { put("path", path) }
    private fun denied(block: () -> Unit): ApiError {
        val error = assertFailsWith<ApiError>(block = block)
        assertNull(error.cause)
        assertFalse(error.message.contains("/"), error.message)
        assertFalse(error.message.contains("\\"), error.message)
        return error
    }
    private fun fixture(block: (Fixture) -> Unit) {
        val home = Files.createTempDirectory("controlled-workspace-").toRealPath()
        try {
            val root = Files.createDirectory(home.resolve("project"))
            val store = Store(home.resolve("service-data"))
            store.put("projects", obj("id" to str("p"), "directory" to str(root.toString())))
            val workspace = ControlledWorkspace(store)
            val available = Files.newDirectoryStream(root).use { it is SecureDirectoryStream<*> }
            val keys = Files.readAttributes(root, java.nio.file.attribute.BasicFileAttributes::class.java).fileKey() != null
            if (!available || !keys) {
                val error = denied { workspace.bind("p") }
                assertEquals(503, error.status)
                println("SecureDirectoryStream or fileKey unavailable: fail-closed verified; secure execution cases NOT exercised")
                return
            }
            block(Fixture(home, root, store, workspace, workspace.bind("p")))
        } finally {
            Files.walk(home).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
    }

    @Test fun readsAndListsDeterministicallyWithoutModifyingFilesOrStore() = fixture { f ->
        Files.writeString(f.root.resolve("z.txt"), "Hello 中文 🐧\n")
        Files.writeString(f.root.resolve("empty.txt"), "")
        Files.createDirectory(f.root.resolve("sub"))
        Files.writeString(f.root.resolve("sub/a.txt"), "nested")
        val before = f.store.state
        val stateBytes = Files.readAllBytes(f.store.directory.resolve("workspace.json"))
        val fileBytes = Files.readAllBytes(f.root.resolve("z.txt"))
        val read = f.workspace.execute(f.binding, "file_read", args("z.txt"))
        assertEquals("Hello 中文 🐧\n", read["content"]!!.jsonPrimitive.content)
        assertEquals("z.txt", read["path"]!!.jsonPrimitive.content)
        assertFalse(read.toString().contains(f.root.toString()))
        assertEquals("", f.workspace.execute(f.binding, "file_read", args("empty.txt"))["content"]!!.jsonPrimitive.content)
        assertEquals("nested", f.workspace.execute(f.binding, "file_read", args("sub/a.txt"))["content"]!!.jsonPrimitive.content)
        val list = f.workspace.execute(f.binding, "file_list", args(""))
        assertEquals(list, f.workspace.execute(f.binding, "file_list", args("")))
        assertEquals(listOf("empty.txt", "sub", "z.txt"), list["files"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content })
        assertEquals("sub/a.txt", f.workspace.execute(f.binding, "file_list", args("sub"))["files"]!!.jsonArray.single().jsonObject["path"]!!.jsonPrimitive.content)
        f.workspace.verify(f.binding)
        assertEquals(before, f.store.state)
        assertContentEquals(stateBytes, Files.readAllBytes(f.store.directory.resolve("workspace.json")))
        assertContentEquals(fileBytes, Files.readAllBytes(f.root.resolve("z.txt")))
        denied { f.workspace.execute(f.binding, "file_write", args("z.txt")) }
        denied { f.workspace.execute(f.binding, "file_read", args("../service-data/credentials.json")) }
        denied { f.workspace.execute(f.binding, "file_read", args("")) }
        denied { f.workspace.execute(f.binding, "file_read", args("missing")) }
        denied { f.workspace.execute(f.binding, "file_read", args("sub")) }
    }

    @Test fun rejectsSymlinkRootParentAndLeafIncludingInternalLinks() = fixture { f ->
        val target = Files.createDirectory(f.home.resolve("outside"))
        Files.writeString(target.resolve("secret"), "outside secret")
        Files.writeString(f.root.resolve("inside"), "inside")
        try { Files.createSymbolicLink(f.root.resolve("leaf"), target.resolve("secret")) }
        catch (_: UnsupportedOperationException) { println("Symlinks unavailable: symlink cases NOT exercised"); return@fixture }
        Files.createSymbolicLink(f.root.resolve("internal"), f.root.resolve("inside"))
        Files.createSymbolicLink(f.root.resolve("parent"), target)
        for (path in listOf("leaf", "internal", "parent/secret")) denied { f.workspace.execute(f.binding, "file_read", args(path)) }
        denied { f.workspace.execute(f.binding, "file_list", args("parent")) }
        assertEquals(listOf("inside"), f.workspace.execute(f.binding, "file_list", args(""))["files"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content })
        val linkedParent = Files.createSymbolicLink(f.home.resolve("linked-parent"), f.home)
        f.store.put("projects", obj("id" to str("p"), "directory" to str(linkedParent.resolve("project").toString())))
        denied { f.workspace.bind("p") }
        f.store.put("projects", obj("id" to str("p"), "directory" to str(f.root.toString())))
        Files.move(f.root, f.home.resolve("original"))
        Files.createSymbolicLink(f.root, target)
        denied { f.workspace.bind("p") }
        denied { f.workspace.verify(f.binding) }
        denied { f.workspace.execute(f.binding, "file_list", args("")) }
    }

    @Test fun rejectsChangedDeletedAndReplacedProjectRoots() = fixture { f ->
        val other = Files.createDirectory(f.home.resolve("other"))
        f.store.put("projects", obj("id" to str("p"), "directory" to str(other.toString())))
        denied { f.workspace.verify(f.binding) }
        denied { f.workspace.execute(f.binding, "file_list", args("")) }
        f.store.put("projects", obj("id" to str("p"), "directory" to str(f.root.toString())))
        Files.move(f.root, f.home.resolve("previous-root"))
        Files.createDirectory(f.root)
        denied { f.workspace.verify(f.binding) }
        denied { f.workspace.execute(f.binding, "file_list", args("")) }
        val replacement = f.workspace.bind("p")
        assertNotEquals(f.binding.identity, replacement.identity)
        f.store.delete("projects", "p")
        denied { f.workspace.verify(replacement) }
        denied { f.workspace.execute(replacement, "file_list", args("")) }
    }

    @Test fun boundsBytesEntriesAndOutputAndRejectsBinaryOrInvalidUtf8() = fixture { f ->
        Files.write(f.root.resolve("max"), ByteArray(65536) { 'a'.code.toByte() })
        assertEquals(65536, f.workspace.execute(f.binding, "file_read", args("max"))["size"]!!.jsonPrimitive.int)
        Files.write(f.root.resolve("large"), ByteArray(65537) { 'a'.code.toByte() })
        assertEquals(413, denied { f.workspace.execute(f.binding, "file_read", args("large")) }.status)
        for ((index, bytes) in listOf(byteArrayOf(0), byteArrayOf(1, 2, 3), byteArrayOf(0xc3.toByte(), 0x28), byteArrayOf(0xff.toByte())).withIndex()) {
            Files.write(f.root.resolve("bad$index"), bytes)
            assertEquals(415, denied { f.workspace.execute(f.binding, "file_read", args("bad$index")) }.status)
        }
        val many = Files.createDirectory(f.root.resolve("many"))
        repeat(200) { Files.createFile(many.resolve("f$it")) }
        val bounded = f.workspace.execute(f.binding, "file_list", args("many"))
        assertEquals(200, bounded["files"]!!.jsonArray.size)
        assertTrue(bounded.toString().toByteArray().size <= 65536)
        Files.createFile(many.resolve("overflow"))
        assertEquals(413, denied { f.workspace.execute(f.binding, "file_list", args("many")) }.status)
        val longNames = Files.createDirectory(f.root.resolve("long"))
        repeat(140) { Files.createFile(longNames.resolve("$it-" + "x".repeat(240))) }
        assertEquals(413, denied { f.workspace.execute(f.binding, "file_list", args("long")) }.status)
    }
}

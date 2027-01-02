package com.rikkaminis.desktop

import kotlinx.serialization.json.*
import java.nio.file.*
import java.security.MessageDigest
import kotlin.test.*

class ControlledWriteTest {
    private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun args(path: String, content: String, expected: String = "") = obj("path" to str(path), "content" to str(content), "expectedSha256" to str(expected))
    private fun fixture(block: (Path, Path, Store, ControlledWorkspace, ControlledWorkspace.Binding) -> Unit) {
        val home = Files.createTempDirectory("approved-write-").toRealPath()
        try {
            val root = Files.createDirectory(home.resolve("project")); val store = Store(home.resolve("data"))
            store.put("projects", obj("id" to str("p"), "directory" to str(root.toString())))
            val workspace = ControlledWorkspace(store)
            if (!Files.newDirectoryStream(root).use { it is SecureDirectoryStream<*> }) {
                assertEquals(503, assertFailsWith<ApiError> { workspace.bind("p") }.status)
                return
            }
            block(home, root, store, workspace, workspace.bind("p"))
        } finally { Files.walk(home).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
    }
    @Test fun createsOnlyMissingAndReplacesOnlyMatchingHash() = fixture { _, root, _, workspace, binding ->
        val content = "\nHello 中文 🐧\r\n<script>ordinary text</script>"
        val result = workspace.write(binding, args("new.txt", content))
        assertEquals(content, Files.readString(root.resolve("new.txt")))
        assertEquals(hash(content), result.s("sha256")); assertTrue(result.b("created"))
        val read = workspace.execute(binding, "file_read", obj("path" to str("new.txt")))
        assertEquals(hash(content), read.s("sha256"))
        assertEquals(409, assertFailsWith<ApiError> { workspace.write(binding, args("new.txt", "bad")) }.status)
        assertEquals(409, assertFailsWith<ApiError> { workspace.write(binding, args("new.txt", "bad", "0".repeat(64))) }.status)
        assertEquals(content, Files.readString(root.resolve("new.txt")))
        val changed = workspace.write(binding, args("new.txt", "", hash(content)))
        assertFalse(changed.b("created")); assertEquals(hash(""), changed.s("sha256"))
        assertEquals("", Files.readString(root.resolve("new.txt")))
        assertEquals(listOf("new.txt"), Files.list(root).use { it.map { p -> p.fileName.toString() }.sorted().toList() })
    }
    @Test fun writeDoesNotGrantTheOldReadOnlyEntryPointNewPermissions() = fixture { _, _, _, workspace, binding ->
        assertFailsWith<ApiError> { workspace.execute(binding, "file_write", args("new.txt", "not allowed")) }
        assertFailsWith<ApiError> { workspace.execute(binding, "shell_execute", obj("command" to str("true"), "timeoutSeconds" to num(1))) }
    }
    @Test fun missingHashTargetAndParentFailWithoutCreatingDirectories() = fixture { _, root, _, workspace, binding ->
        assertEquals(409, assertFailsWith<ApiError> { workspace.write(binding, args("missing", "new", hash("old"))) }.status)
        assertFailsWith<ApiError> { workspace.write(binding, args("missing-dir/file", "new")) }
        assertFalse(Files.exists(root.resolve("missing"))); assertFalse(Files.exists(root.resolve("missing-dir")))
    }
    @Test fun rejectsTraversalBinaryDirectoryAndSymlinks() = fixture { home, root, _, workspace, binding ->
        for (path in listOf("../escape", "/tmp/escape", "a/../../escape", "x\\escape"))
            assertFailsWith<ApiError> { workspace.write(binding, args(path, "bad")) }
        assertFailsWith<ApiError> { workspace.write(binding, args("binary", "\u0000")) }
        Files.createDirectory(root.resolve("folder"))
        assertFailsWith<ApiError> { workspace.write(binding, args("folder", "bad")) }
        val outside = Files.writeString(home.resolve("outside"), "untouched")
        try { Files.createSymbolicLink(root.resolve("link"), outside) } catch (_: UnsupportedOperationException) { return@fixture }
        assertFailsWith<ApiError> { workspace.write(binding, args("link", "bad")) }
        assertFailsWith<ApiError> { workspace.write(binding, args("link", "bad", hash("untouched"))) }
        Files.createSymbolicLink(root.resolve("parent"), home)
        assertFailsWith<ApiError> { workspace.write(binding, args("parent/outside", "bad", hash("untouched"))) }
        assertEquals("untouched", Files.readString(outside))
    }
    @Test fun replacedRootsAndChangedProjectsNeverWrite() = fixture { home, root, store, workspace, binding ->
        val other = Files.createDirectory(home.resolve("other"))
        store.put("projects", obj("id" to str("p"), "directory" to str(other.toString())))
        assertFailsWith<ApiError> { workspace.write(binding, args("x", "bad")) }
        assertFalse(Files.exists(other.resolve("x")))
        store.put("projects", obj("id" to str("p"), "directory" to str(root.toString())))
        Files.move(root, home.resolve("old-root")); Files.createDirectory(root)
        assertFailsWith<ApiError> { workspace.write(binding, args("x", "bad")) }
        assertFalse(Files.exists(root.resolve("x")))
    }
    @Test fun preservesOutsideHardlinkOriginalByReplacingDirectoryEntry() = fixture { home, root, _, workspace, binding ->
        val outside = Files.writeString(home.resolve("outside"), "original")
        try { Files.createLink(root.resolve("linked"), outside) } catch (_: UnsupportedOperationException) { return@fixture }
        workspace.write(binding, args("linked", "new", hash("original")))
        assertEquals("original", Files.readString(outside)); assertEquals("new", Files.readString(root.resolve("linked")))
    }
    @Test fun boundedUnicodeAndEmptyFilesRoundTrip() = fixture { _, root, _, workspace, binding ->
        val maximum = "中".repeat(10922) + "ab"
        assertEquals(32768, maximum.toByteArray().size)
        workspace.write(binding, args("maximum", maximum))
        assertEquals(maximum, Files.readString(root.resolve("maximum")))
        assertFailsWith<ApiError> { workspace.write(binding, args("too-big", maximum + "x")) }
        assertFalse(Files.exists(root.resolve("too-big")))
        Files.createDirectory(root.resolve("sub"))
        workspace.write(binding, args("sub/empty", ""))
        assertEquals(0, Files.size(root.resolve("sub/empty")))
    }
}

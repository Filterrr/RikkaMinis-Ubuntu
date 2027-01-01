package com.rikkaminis.desktop

import com.openminis.core.WorkspaceToolPolicy
import kotlinx.serialization.json.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes

/** Descriptor-relative, read-only access. Not a sandbox against same-user processes or hardlinks. */
class ControlledWorkspace(private val store: Store) {
    data class Binding(val projectId: String, val directory: String, val identity: String)

    fun bind(projectId: String): Binding = sanitized {
        synchronized(store) {
            val root = configured(projectId)
            withDirectory(root) { directory -> Binding(projectId, root.toString(), identity(attributes(directory))) }
        }
    }

    fun verify(binding: Binding) { sanitized { synchronized(store) { withBinding(binding) { Unit } } } }

    fun execute(binding: Binding, name: String, arguments: JsonObject): JsonObject = sanitized {
        val relative = try { WorkspaceToolPolicy.path(name, arguments) }
            catch (_: IllegalArgumentException) { throw ApiError(400, "Invalid workspace tool arguments") }
        synchronized(store) {
            withBinding(binding) { root ->
                val segments = relative.split('/').filter { it.isNotEmpty() && it != "." }
                val result = if (name == "file_list") {
                    descend(root, segments) { directory -> list(directory, segments.joinToString("/")) }
                } else {
                    requireApi(segments.isNotEmpty(), "A regular file is required")
                    descend(root, segments.dropLast(1)) { parent -> read(parent, segments.last(), segments.joinToString("/")) }
                }
                // Do not return a result if the project/root was replaced during the operation.
                withBinding(binding) { Unit }
                result
            }
        }
    }

    private fun configured(projectId: String): Path {
        // Never read a snapshot, provider configuration, or credentials from the store.
        val directory = store.find("projects", projectId)["directory"] as? JsonPrimitive
        requireApi(directory != null && directory.isString && directory.content.isNotBlank(), "Select an available project directory first")
        val absolute = Path.of(directory!!.content).toAbsolutePath()
        // Reject ambiguous configured paths instead of normalizing across a potential symlink.
        requireApi(absolute.none { it.toString() == ".." }, "Project directory is unavailable", 409)
        return absolute.normalize().toRealPath(LinkOption.NOFOLLOW_LINKS)
    }

    private fun <T> withBinding(binding: Binding, action: (SecureDirectoryStream<Path>) -> T): T {
        val root = configured(binding.projectId)
        requireApi(root.toString() == binding.directory, "Project directory changed; request approval again", 409)
        return withDirectory(root) { directory ->
            requireApi(identity(attributes(directory)) == binding.identity, "Project directory changed; request approval again", 409)
            action(directory)
        }
    }

    private fun attributes(directory: SecureDirectoryStream<Path>): BasicFileAttributes =
        directory.getFileAttributeView(BasicFileAttributeView::class.java)?.readAttributes()
            ?: throw ApiError(503, "Secure workspace access is unavailable on this filesystem")

    private fun attributes(directory: SecureDirectoryStream<Path>, name: Path): BasicFileAttributes =
        directory.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)?.readAttributes()
            ?: throw ApiError(503, "Secure workspace access is unavailable on this filesystem")

    private fun identity(attributes: BasicFileAttributes): String {
        val key = attributes.fileKey() ?: throw ApiError(503, "Secure workspace identity is unavailable on this filesystem")
        requireApi(attributes.isDirectory && !attributes.isSymbolicLink, "A real project directory is required", 403)
        return key.toString()
    }

    private fun <T> withDirectory(path: Path, action: (SecureDirectoryStream<Path>) -> T): T {
        // Anchor at the filesystem root, not at a checked-then-opened workspace path.
        return Files.newDirectoryStream(path.root).use { stream ->
            if (stream !is SecureDirectoryStream<Path>) throw ApiError(503, "Secure workspace access is unavailable on this platform")
            identity(attributes(stream))
            descend(stream, path.map { it.toString() }, action)
        }
    }

    private fun <T> descend(start: SecureDirectoryStream<Path>, segments: List<String>, action: (SecureDirectoryStream<Path>) -> T): T {
        val opened = mutableListOf<SecureDirectoryStream<Path>>()
        var current = start
        try {
            for (segment in segments) {
                val name = Path.of(segment)
                val before = attributes(current, name)
                val expected = identity(before)
                val child = current.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)
                opened += child
                requireApi(identity(attributes(child)) == expected, "Workspace directory changed during access", 409)
                current = child
            }
            return action(current)
        } finally {
            for (directory in opened.asReversed()) directory.close()
        }
    }

    private fun list(directory: SecureDirectoryStream<Path>, relative: String): JsonObject {
        val entries = mutableListOf<JsonObject>()
        var visited = 0
        for (entry in directory) {
            requireApi(++visited <= MAX_ENTRIES, "Directory listing is limited to 200 entries", 413)
            val name = entry.fileName.toString()
            // These names cannot be addressed by the portable policy; do not advertise them.
            if ('\\' in name || name.any { it.code < 32 || it.code == 127 }) continue
            val attrs = attributes(directory, entry.fileName)
            if (attrs.isSymbolicLink || (!attrs.isRegularFile && !attrs.isDirectory)) continue
            requireApi(attrs.fileKey() != null, "Secure workspace identity is unavailable on this filesystem", 503)
            entries += buildJsonObject {
                put("name", name)
                put("path", if (relative.isEmpty()) name else "$relative/$name")
                put("directory", attrs.isDirectory)
                put("size", if (attrs.isRegularFile) attrs.size() else 0L)
            }
        }
        val result = buildJsonObject {
            put("directory", relative)
            put("files", JsonArray(entries.sortedBy { it["name"]!!.jsonPrimitive.content }))
        }
        requireApi(result.toString().toByteArray(StandardCharsets.UTF_8).size <= MAX_BYTES, "Directory listing exceeds 64 KiB", 413)
        return result
    }

    private fun read(directory: SecureDirectoryStream<Path>, filename: String, relative: String): JsonObject {
        val name = Path.of(filename)
        val before = attributes(directory, name)
        requireApi(before.isRegularFile && !before.isSymbolicLink, "A regular file is required", 403)
        val key = before.fileKey() ?: throw ApiError(503, "Secure workspace identity is unavailable on this filesystem")
        requireApi(before.size() <= MAX_BYTES, "File read is limited to 64 KiB", 413)
        val bytes = directory.newByteChannel(name, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)).use { channel ->
            val buffer = ByteBuffer.allocate(MAX_BYTES + 1)
            while (buffer.hasRemaining()) {
                val count = channel.read(buffer)
                if (count < 0) break
                requireApi(count > 0, "Workspace file could not be read", 409)
            }
            requireApi(buffer.position() <= MAX_BYTES, "File read is limited to 64 KiB", 413)
            buffer.array().copyOf(buffer.position())
        }
        val after = attributes(directory, name)
        requireApi(after.isRegularFile && !after.isSymbolicLink && after.fileKey() == key &&
            after.size() == before.size() && after.lastModifiedTime() == before.lastModifiedTime(), "Workspace file changed during access", 409)
        val text = try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) { throw ApiError(415, "File is not UTF-8 text") }
        requireApi(text.none { (it.code < 32 && it != '\n' && it != '\r' && it != '\t') || it.code in 127..159 }, "Binary files cannot be read", 415)
        return buildJsonObject {
            put("name", filename); put("path", relative); put("content", text)
            put("size", bytes.size); put("mime", "text/plain")
        }
    }

    private inline fun <T> sanitized(action: () -> T): T = try { action() }
        catch (error: ApiError) { throw error }
        catch (_: Exception) { throw ApiError(403, "Secure workspace access failed; directory may be unavailable or changed") }

    private companion object {
        const val MAX_BYTES = 64 * 1024
        const val MAX_ENTRIES = 200
    }
}

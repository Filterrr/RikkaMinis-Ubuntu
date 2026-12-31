package com.rikkaminis.desktop

import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.*
import java.util.concurrent.*

class WorkspaceFiles(private val store: Store) {
    fun root(projectId: String): Path {
        val directory = store.find("projects", projectId).s("directory")
        requireApi(directory.isNotBlank(), "Select a project directory first")
        val path = Path.of(directory).toRealPath()
        requireApi(Files.isDirectory(path), "Project directory is unavailable")
        return path
    }
    fun resolve(projectId: String, relative: String, writing: Boolean = false): Path {
        val base = root(projectId)
        val input = Path.of(relative)
        requireApi(!input.isAbsolute, "Only relative paths are allowed", 403)
        val lexical = base.resolve(input).normalize()
        requireApi(lexical.startsWith(base), "Path escapes project directory", 403)
        val real = if (Files.exists(lexical, LinkOption.NOFOLLOW_LINKS)) lexical.toRealPath()
            else {
                requireApi(writing && Files.exists(lexical.parent), "File not found", 404)
                lexical.parent.toRealPath().resolve(lexical.fileName)
            }
        requireApi(real.startsWith(base), "Symlink escapes project directory", 403)
        return real
    }
    fun list(projectId: String, relative: String): JsonObject {
        val path = resolve(projectId, relative)
        requireApi(Files.isDirectory(path), "Not a directory")
        val base = root(projectId)
        val files = Files.list(path).use { stream -> stream.limit(2001).toList() }
        requireApi(files.size <= 2000, "Directory has too many entries")
        return obj("directory" to str(base.relativize(path).toString()), "files" to JsonArray(files.sortedBy { it.fileName.toString() }.mapNotNull { file ->
            // Do not follow or advertise links outside the selected root.
            val real = runCatching { file.toRealPath() }.getOrNull() ?: return@mapNotNull null
            if (!real.startsWith(base)) return@mapNotNull null
            obj("name" to str(file.fileName.toString()), "path" to str(base.relativize(file).toString()),
                "directory" to bool(Files.isDirectory(real)), "size" to num(if (Files.isRegularFile(real)) Files.size(real) else 0))
        }))
    }
    fun read(projectId: String, relative: String): JsonObject {
        val path = resolve(projectId, relative)
        requireApi(Files.isRegularFile(path), "Not a regular file")
        requireApi(Files.size(path) <= 1024 * 1024, "Text preview limited to 1 MiB", 413)
        val bytes = Files.newInputStream(path).use { it.readNBytes(1024 * 1024 + 1) }
        requireApi(bytes.size <= 1024 * 1024, "Text preview limited to 1 MiB", 413)
        requireApi(bytes.none { it == 0.toByte() }, "Binary files cannot be previewed")
        val content = try { StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString() }
            catch (_: Exception) { throw ApiError(415, "File is not UTF-8 text") }
        return obj("name" to str(path.fileName.toString()), "path" to str(relative), "content" to str(content),
            "size" to num(bytes.size), "mime" to str(Files.probeContentType(path) ?: "text/plain"))
    }
    fun write(body: JsonObject): JsonObject {
        val content = body.s("content")
        requireApi(content.toByteArray().size <= 1024 * 1024, "Text file limited to 1 MiB", 413)
        val path = resolve(body.s("projectId"), body.s("path"), true)
        requireApi(!Files.isDirectory(path), "Cannot overwrite a directory")
        // NOFOLLOW_LINKS rejects a last-component link swapped after validation.
        Files.newByteChannel(path, setOf(StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)).use { channel ->
            channel.write(ByteBuffer.wrap(content.toByteArray(StandardCharsets.UTF_8)))
        }
        return ok()
    }
    fun terminal(body: JsonObject): JsonObject {
        val directory = root(body.s("projectId"))
        val command = body.s("command")
        requireApi(command.isNotBlank() && command.length <= 32768, "A command is required")
        val windows = System.getProperty("os.name").lowercase().contains("win")
        val processBuilder = ProcessBuilder(if (windows) listOf("cmd.exe", "/d", "/s", "/c", command) else listOf("/bin/sh", "-c", command)).directory(directory.toFile())
        processBuilder.environment().keys.removeIf { name ->
            val n = name.uppercase()
            listOf("KEY", "TOKEN", "SECRET", "PASSWORD", "CREDENTIAL", "AUTH", "RIKKA_", "COOKIE").any { n.contains(it) }
        }
        val start = System.nanoTime()
        val process = processBuilder.start()
        process.outputStream.close()
        val pool = Executors.newFixedThreadPool(2)
        fun capture(input: java.io.InputStream): Callable<String> = Callable {
            input.use { source ->
                val result = ByteArrayOutputStream(); val buffer = ByteArray(8192); var truncated = false
                while (true) { val count = source.read(buffer); if (count < 0) break
                    val keep = minOf(count, 128 * 1024 - result.size())
                    if (keep > 0) result.write(buffer, 0, keep)
                    if (keep < count) truncated = true
                }
                result.toString(StandardCharsets.UTF_8) + if (truncated) "\n[output truncated at 128 KiB]" else ""
            }
        }
        val stdout = pool.submit(capture(process.inputStream)); val stderr = pool.submit(capture(process.errorStream))
        var timeout = false
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                timeout = true
                process.descendants().forEach { it.destroyForcibly() }; process.destroyForcibly(); process.waitFor(2, TimeUnit.SECONDS)
            }
            fun output(future: Future<String>) = try { future.get(2, TimeUnit.SECONDS) } catch (_: Exception) { "[output stream unavailable or detached child still running]" }
            return obj("stdout" to str(output(stdout)), "stderr" to str(output(stderr) + if (timeout) "\n[command timed out after 30 seconds]" else ""),
                "exitCode" to num(if (timeout) 124 else process.exitValue()), "durationMs" to num((System.nanoTime() - start) / 1_000_000))
        } finally {
            process.inputStream.close(); process.errorStream.close(); stdout.cancel(true); stderr.cancel(true); pool.shutdownNow()
            if (process.isAlive) process.destroyForcibly()
        }
    }
}

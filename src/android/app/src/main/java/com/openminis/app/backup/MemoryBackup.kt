package com.openminis.app.backup

import com.openminis.app.data.repository.MemoryLifecycle
import com.openminis.app.data.repository.MemoryRepository
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Shared manual-backup boundary for config JSON and package trees. Not a tool API. */
internal object MemoryBackup {
    private val daily = Regex("\\d{4}-\\d{2}-\\d{2}\\.md")
    private const val MAX_FILES = 370
    private const val MAX_BYTES = 16 * 1024 * 1024
    data class Result(val imported: Int, val skipped: List<String>, val filesWritten: Int = 0, val bytesWritten: Long = 0)

    fun export(repo: MemoryRepository, names: Set<String>? = null): JSONArray {
        val files = linkedMapOf<String, String>()
        // Explicit allow-lists are used by automatic sync: never include lifecycle authority.
        if (names == null) files.putAll(repo.exportLifecycleBackup())
        for (info in repo.listAllFiles()) {
            if (names != null && info.name !in names) continue
            if (daily.matches(info.name)) continue // Read only in the locked lifecycle snapshot.
            files[info.name] = repo.readFileRaw(info.name)
        }
        require(files.size <= MAX_FILES && files.values.sumOf { it.toByteArray().size.toLong() } <= MAX_BYTES)
        return JSONArray().apply { files.forEach { (name, content) ->
            put(JSONObject().put("name", name).put("content", content))
        } }
    }

    fun restore(repo: MemoryRepository, array: JSONArray, automaticSync: Boolean = false): Result {
        val files = linkedMapOf<String, String>()
        try {
            require(array.length() <= MAX_FILES) { "Memory backup file limit" }
            var bytes = 0L
            for (i in 0 until array.length()) {
                val row = array.get(i) as? JSONObject ?: error("Memory entry must be an object")
                require(row.keys().asSequence().toSet() == setOf("name", "content")) { "Unknown memory fields" }
                val name = row.get("name") as? String ?: error("Memory name must be a string")
                val text = row.get("content") as? String ?: error("Memory content must be a string")
                require(name.isNotBlank() && name !in files && '/' !in name && '\\' !in name && ".." !in name) { "Unsafe or duplicate memory name" }
                require(text.length <= MAX_BYTES)
                bytes += text.toByteArray().size
                require(bytes <= MAX_BYTES) { "Memory backup byte limit" }
                files[name] = text
            }
        } catch (e: Exception) { return Result(0, listOf("memory backup skipped: ${e.message}")) }
        var imported = 0
        var filesWritten = 0
        var bytesWritten = 0L
        val skipped = mutableListOf<String>()
        val lifecycle = files.filterKeys { daily.matches(it) || it == MemoryLifecycle.SIDECAR }
        if (lifecycle.isNotEmpty()) {
            if (automaticSync) skipped += "daily/lifecycle memory skipped: automatic sync has no restore authority"
            else try {
                repo.restoreLifecycleBackup(lifecycle)
                imported += lifecycle.keys.count { daily.matches(it) }
                filesWritten += lifecycle.size
                bytesWritten += lifecycle.values.sumOf { it.toByteArray().size.toLong() }
            } catch (e: Exception) { skipped += "daily/lifecycle memory skipped: ${e.message}" }
        }
        for ((name, text) in files.filterKeys { it !in lifecycle }) {
            if (automaticSync && name != "GLOBAL.md") {
                skipped += "memory file $name skipped: outside automatic sync scope"
                continue
            }
            try {
                repo.saveFileRaw(name, text); imported++
                filesWritten++; bytesWritten += text.toByteArray().size
            } catch (e: Exception) { skipped += "memory file $name skipped: ${e.message}" }
        }
        return Result(imported, skipped, filesWritten, bytesWritten)
    }

    fun exportTree(repo: MemoryRepository, destination: File): Int {
        val array = export(repo)
        require(!java.nio.file.Files.isSymbolicLink(destination.toPath())) { "Symlink memory export directory unsupported" }
        require(destination.isDirectory || destination.mkdirs()) { "Memory export directory unavailable" }
        val directory = destination.canonicalFile
        val targets = (0 until array.length()).map { i ->
            val row = array.getJSONObject(i)
            val target = File(directory, row.getString("name"))
            require(target.parentFile.canonicalFile == directory &&
                !java.nio.file.Files.exists(target.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                "Memory export requires fresh, non-symlink members"
            }
            target to row.getString("content").toByteArray(Charsets.UTF_8)
        }
        // Preflight the whole snapshot before writing; CREATE_NEW also refuses a
        // member created after the preflight, including a dangling symlink.
        for ((target, bytes) in targets) {
            java.nio.file.Files.newOutputStream(target.toPath(),
                java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE,
                java.nio.file.LinkOption.NOFOLLOW_LINKS).use { it.write(bytes) }
        }
        return array.length()
    }

    /** Only authenticated members are supplied by the package importer. */
    fun restoreTree(repo: MemoryRepository, source: File, covered: (String) -> Boolean): Result {
        val array = JSONArray()
        var bytes = 0L
        try {
            for (file in source.walkTopDown().filter { it.isFile }) {
                val name = file.relativeTo(source).invariantSeparatorsPath
                if (!covered(name)) return Result(0, listOf("memory package skipped: uncovered member $name"))
                require(!java.nio.file.Files.isSymbolicLink(file.toPath()) &&
                    file.parentFile.canonicalFile == source.canonicalFile && file.canonicalFile.parentFile == source.canonicalFile) {
                    "Nested or symlink memory paths unsupported"
                }
                require(file.length() <= MAX_BYTES && array.length() < MAX_FILES)
                val remaining = MAX_BYTES - bytes.toInt()
                require(file.length() <= remaining)
                val raw = file.inputStream().use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1 - output.size()))
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        require(output.size() <= remaining) { "Memory package byte limit" }
                    }
                    output.toByteArray()
                }
                bytes += raw.size
                val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                val text = decoder.decode(java.nio.ByteBuffer.wrap(raw)).toString()
                array.put(JSONObject().put("name", name).put("content", text))
            }
        } catch (e: Exception) { return Result(0, listOf("memory package skipped: ${e.message}")) }
        return restore(repo, array)
    }
}

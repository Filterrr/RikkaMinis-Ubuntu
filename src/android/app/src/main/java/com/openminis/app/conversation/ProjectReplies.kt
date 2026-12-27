package com.openminis.app.conversation

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.Collections
import java.util.UUID
import java.util.zip.CRC32

internal enum class ReplyKey { FORMAT, LENGTH, LANGUAGE }

internal enum class ReplyChoice(val key: ReplyKey) {
    TABLE(ReplyKey.FORMAT), LIST(ReplyKey.FORMAT),
    SHORT(ReplyKey.LENGTH), DETAILED(ReplyKey.LENGTH),
    CHINESE(ReplyKey.LANGUAGE), ENGLISH(ReplyKey.LANGUAGE),
}

internal data class ReplyProfile(
    val values: Map<ReplyKey, ReplyChoice> = emptyMap(),
    val version: String? = null,
) {
    fun forTurn(text: String, focus: TaskFocus): ReplyProfile {
        val omit = mutableSetOf<ReplyKey>()
        if (focus.format != null || "表格" in text || "列表" in text) omit += ReplyKey.FORMAT
        if ("中文" in text || "英文" in text || "英语" in text) omit += ReplyKey.LANGUAGE
        if ("简洁" in text || "简短" in text || "详细" in text) omit += ReplyKey.LENGTH
        return if (omit.isEmpty()) this else copy(values = values - omit)
    }

    fun hint(): String? {
        if (values.isEmpty()) return null
        return buildString {
            append("Project reply preferences. The user's current request takes precedence.")
            for (key in ReplyKey.values()) {
                when (values[key]) {
                    ReplyChoice.TABLE -> append(" Use a table.")
                    ReplyChoice.LIST -> append(" Use a list.")
                    ReplyChoice.SHORT -> append(" Be concise.")
                    ReplyChoice.DETAILED -> append(" Give a detailed answer.")
                    ReplyChoice.CHINESE -> append(" Reply in Chinese.")
                    ReplyChoice.ENGLISH -> append(" Reply in English.")
                    null -> Unit
                }
            }
        }
    }
}

internal data class ReplyProposal(val choice: ReplyChoice, val localOnly: Boolean)

internal object ProjectReplies {
    // Whole utterances only; never extract instructions from quoted text or examples.
    private val future = Regex("(?:以后|今后)都?请?(.+)")
    private val correction = Regex("请?改用(表格|列表|中文|英文)(?:回答|回复)?")
    private val switch = Regex("不要用(表格|列表)[，,] *改用(表格|列表)(?:回答|回复)?")

    fun parse(text: String): ReplyProposal? {
        val trimmed = text.trim()
        if (trimmed.length !in 3..32) return null
        val line = if (trimmed.last() in "。！!.") trimmed.dropLast(1) else trimmed
        val body = future.matchEntire(line)?.groupValues?.get(1)
        if (body != null) {
            val choice = when (body) {
                "用中文回答", "用中文回复", "用中文" -> ReplyChoice.CHINESE
                "用英文回答", "用英文回复", "用英文" -> ReplyChoice.ENGLISH
                "用表格回答", "用表格回复", "用表格" -> ReplyChoice.TABLE
                "用列表回答", "用列表回复", "用列表" -> ReplyChoice.LIST
                "简洁一点", "简洁点", "简短一点", "简短点", "回答简洁一点" -> ReplyChoice.SHORT
                "详细一点", "详细点", "回答详细一点" -> ReplyChoice.DETAILED
                else -> return null
            }
            return ReplyProposal(choice, localOnly = true)
        }
        val pair = switch.matchEntire(line)?.groupValues
        if (pair != null && pair[1] == pair[2]) return null
        val choice = when (pair?.get(2) ?: correction.matchEntire(line)?.groupValues?.get(1)) {
            "表格" -> ReplyChoice.TABLE
            "列表" -> ReplyChoice.LIST
            "中文" -> ReplyChoice.CHINESE
            "英文" -> ReplyChoice.ENGLISH
            else -> return null
        }
        return ReplyProposal(choice, localOnly = false)
    }

    // Mirror ProjectPolicy.workspaceSubdir. No untrusted intermediate directory beneath noBackupFilesDir.
    private fun target(root: File, projectId: String): Path {
        val id = projectId.trim()
        require(id.length in 1..64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        require(Files.isDirectory(root.toPath(), NOFOLLOW_LINKS))
        // '%' is outside the ID alphabet. UTF-16BE bounds the encoded part to 171 ASCII bytes.
        val name = if (id.all { it.code < 128 }) id else {
            "%" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(id.toByteArray(Charsets.UTF_16BE))
        }
        return root.toPath().resolve("project-replies-$name.v1")
    }

    // One open descriptor is a stable snapshot across atomic renames.
    fun read(root: File, projectId: String): ReplyProfile = load(target(root, projectId))

    fun update(
        root: File, projectId: String, expected: ReplyProfile, key: ReplyKey, value: ReplyChoice?,
    ): Boolean {
        require(value == null || value.key == key)
        return locked(target(root, projectId)) { path ->
            val current = load(path)
            if (current != expected) return@locked false
            val next = current.values.toMutableMap()
            if (value == null) next.remove(key) else next[key] = value
            save(path, next)
            true
        }
    }

    fun clear(root: File, projectId: String) {
        locked(target(root, projectId)) { path ->
            load(path) // Never silently overwrite corruption.
            save(path, emptyMap()) // Versioned tombstone invalidates even the initial empty snapshot.
        }
    }

    // Avoid overlapping JVM locks. Processes lock a stable inode, not the replaced profile.
    @Synchronized
    private fun <T> locked(path: Path, action: (Path) -> T): T {
        val lock = path.resolveSibling("project-replies.lock")
        return FileChannel.open(lock, CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            channel.lock().use { action(path) }
        }
    }

    // Fixed slots in ReplyKey order. CRC detects accidental corruption, not tampering.
    private fun encode(version: String, values: Map<ReplyKey, ReplyChoice>): ByteArray {
        val slots = ReplyKey.values().joinToString("|") { values[it]?.name ?: "-" }
        val body = "R1|$version|$slots"
        val checksum = CRC32().apply { update(body.toByteArray()) }.value
        return "$body|$checksum\n".toByteArray()
    }

    private fun load(path: Path): ReplyProfile {
        val channel = try {
            FileChannel.open(path, READ, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return ReplyProfile()
        }
        val bytes = channel.use {
            val buffer = ByteBuffer.allocate(128)
            while (buffer.hasRemaining() && it.read(buffer) > 0) { /* bounded read */ }
            if (!buffer.hasRemaining()) throw IOException("Oversized reply profile")
            buffer.array().copyOf(buffer.position())
        }
        val fields = String(bytes, Charsets.US_ASCII).split('|')
        val keys = ReplyKey.values()
        if (fields.size != keys.size + 3) throw IOException("Malformed reply profile")
        val version = UUID.fromString(fields[1]).toString()
        val values = mutableMapOf<ReplyKey, ReplyChoice>()
        for ((index, key) in keys.withIndex()) {
            val token = fields[index + 2]
            if (token == "-") continue
            val choice = ReplyChoice.entries.firstOrNull { it.name == token && it.key == key }
                ?: throw IOException("Unknown reply preference or wrong slot")
            values[key] = choice
        }
        if (!bytes.contentEquals(encode(version, values))) throw IOException("Corrupt reply profile")
        return ReplyProfile(Collections.unmodifiableMap(values), version)
    }

    private fun save(path: Path, values: Map<ReplyKey, ReplyChoice>) {
        val data = ByteBuffer.wrap(encode(UUID.randomUUID().toString(), values))
        val temp = Files.createTempFile(path.parent, "project-replies-", ".tmp")
        try {
            FileChannel.open(temp, WRITE, NOFOLLOW_LINKS).use { channel ->
                while (data.hasRemaining()) channel.write(data)
                channel.force(true)
            }
            Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}

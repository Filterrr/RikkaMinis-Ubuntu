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

internal enum class ReplyKey { FORMAT, LENGTH, LANGUAGE, EDIT, BUILD, DIAGNOSIS }

internal enum class ReplyChoice(val key: ReplyKey) {
    TABLE(ReplyKey.FORMAT), LIST(ReplyKey.FORMAT),
    SHORT(ReplyKey.LENGTH), DETAILED(ReplyKey.LENGTH),
    CHINESE(ReplyKey.LANGUAGE), ENGLISH(ReplyKey.LANGUAGE),
    OWN_BRANCH(ReplyKey.EDIT), VERIFY_APK(ReplyKey.BUILD), SOURCE_FIRST(ReplyKey.DIAGNOSIS),
}

private val replyKeys = listOf(ReplyKey.FORMAT, ReplyKey.LENGTH, ReplyKey.LANGUAGE)
private val workflowKeys = listOf(ReplyKey.EDIT, ReplyKey.BUILD, ReplyKey.DIAGNOSIS)
private val extendedKeys = replyKeys + workflowKeys

// Only a short, direct request in the current turn. Never infer work from earlier context.
private object WorkflowTask {
    private val request = Regex("(?:这次|本次)?(?:请)?(?:帮我|帮忙)?(?:先)?([一-龥a-zA-Z0-9_ -]{1,64})[。！!.]?")
    private val conflict = Regex(
        "不|别|只|无需|跳过|禁止|直接|改用|分支|main|下载|验签|先看|吗|呢|如何|怎么|为什么|解释|示例|教程|方案|流程|步骤|命令|建议|文档",
        RegexOption.IGNORE_CASE,
    )
    private val edit = Regex(
        "(?:修改|改一下|更新|重构)(?:这个|当前|本)?(?:项目|代码|源码|工程|.+模块|.+文件)(?:的.+)?|修复.+(?:问题|错误|崩溃|bug)",
        RegexOption.IGNORE_CASE,
    )
    private val build = Regex(
        "(?:构建|编译|打包)(?:一下)? *(?:这个|当前|本)?(?:项目|工程|应用)? *(?:debug|release)? *(?:版)? *APK",
        RegexOption.IGNORE_CASE,
    )
    private val diagnose = Regex(
        "(?:排查|调查|定位|分析|查)(?:一下)?.*(?:问题|故障|崩溃|闪退|报错|失败|异常|错误|原因|bug)",
        RegexOption.IGNORE_CASE,
    )

    fun match(text: String): ReplyKey? {
        if (text.length > 96) return null
        val task = request.matchEntire(text.trim())?.groupValues?.get(1) ?: return null
        if (conflict.containsMatchIn(task)) return null
        return when {
            edit.matches(task) -> ReplyKey.EDIT
            build.matches(task) -> ReplyKey.BUILD
            diagnose.matches(task) -> ReplyKey.DIAGNOSIS
            else -> null
        }
    }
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
        if (workflowKeys.any { it in values }) {
            val task = WorkflowTask.match(text)
            for (key in workflowKeys) if (key != task && key in values) omit += key
        }
        return if (omit.isEmpty()) this else copy(values = values - omit)
    }

    fun hint(): String? {
        if (values.isEmpty()) return null
        return buildString {
            append("Project reply preferences. The user's current request takes precedence.")
            if (workflowKeys.any { it in values }) {
                append(" Workflow preferences only, not authorization. Require independent permission for each action;")
                append(" never bypass tool restrictions or confirmation.")
            }
            for (key in ReplyKey.values()) {
                when (values[key]) {
                    ReplyChoice.TABLE -> append(" Use a table.")
                    ReplyChoice.LIST -> append(" Use a list.")
                    ReplyChoice.SHORT -> append(" Be concise.")
                    ReplyChoice.DETAILED -> append(" Give a detailed answer.")
                    ReplyChoice.CHINESE -> append(" Reply in Chinese.")
                    ReplyChoice.ENGLISH -> append(" Reply in English.")
                    ReplyChoice.OWN_BRANCH -> append(" For project edits, prefer a separate branch and keep main untouched.")
                    ReplyChoice.VERIFY_APK -> append(" Only after a successful APK build, prefer downloading the APK and verifying its signature.")
                    ReplyChoice.SOURCE_FIRST -> append(" For diagnosis, prefer inspecting source code first.")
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
                "修改项目都单独建分支，不要污染 main", "修改项目都单独建分支，不要污染main" -> ReplyChoice.OWN_BRANCH
                "构建成功之后，把 APK 下载回来并验签", "构建成功之后，把APK下载回来并验签" -> ReplyChoice.VERIFY_APK
                "查问题先看源码" -> ReplyChoice.SOURCE_FIRST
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

    // Keep R1 for reply-only profiles and tombstones. CRC detects accidental corruption, not tampering.
    private fun encode(version: String, values: Map<ReplyKey, ReplyChoice>): ByteArray {
        val extended = workflowKeys.any { it in values }
        val schema = if (extended) "R2" else "R1"
        val keys = if (extended) extendedKeys else replyKeys
        val slots = keys.joinToString("|") { values[it]?.name ?: "-" }
        val body = "$schema|$version|$slots"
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
        val keys = when (fields.first()) {
            "R1" -> replyKeys
            "R2" -> extendedKeys
            else -> throw IOException("Unknown reply profile schema")
        }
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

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

internal enum class ReplyKey { FORMAT, LENGTH, LANGUAGE, EDIT, BUILD, DIAGNOSIS, STOCK_ANALYSIS, RESEARCH, PLANNING }

internal enum class ReplyChoice(override val key: ReplyKey) : ReplyValue {
    TABLE(ReplyKey.FORMAT), LIST(ReplyKey.FORMAT),
    SHORT(ReplyKey.LENGTH), DETAILED(ReplyKey.LENGTH),
    CHINESE(ReplyKey.LANGUAGE), ENGLISH(ReplyKey.LANGUAGE),
    OWN_BRANCH(ReplyKey.EDIT), VERIFY_APK(ReplyKey.BUILD), SOURCE_FIRST(ReplyKey.DIAGNOSIS),
    YESTERDAY_REVIEW(ReplyKey.STOCK_ANALYSIS), LATEST_REVIEW(ReplyKey.STOCK_ANALYSIS),
    PRIMARY_SOURCES(ReplyKey.RESEARCH), REQUIREMENTS_FIRST(ReplyKey.PLANNING),
    HISTORY_ASSESS(ReplyKey.RESEARCH),
    SOURCE_ASSESS(ReplyKey.RESEARCH),
    HISTORY_SOURCE(ReplyKey.RESEARCH),
    SOURCE_HISTORY(ReplyKey.RESEARCH),
    HISTORY_ASSESS_MINIMAL(ReplyKey.RESEARCH),
    SOURCE_ASSESS_MINIMAL(ReplyKey.RESEARCH),
    HISTORY_SOURCE_ASSESS(ReplyKey.RESEARCH),
    SOURCE_HISTORY_ASSESS(ReplyKey.RESEARCH),
}

private val replyKeys = listOf(ReplyKey.FORMAT, ReplyKey.LENGTH, ReplyKey.LANGUAGE)
private val legacyWorkflowKeys = listOf(ReplyKey.EDIT, ReplyKey.BUILD, ReplyKey.DIAGNOSIS)
private val businessKeys = listOf(ReplyKey.STOCK_ANALYSIS, ReplyKey.RESEARCH, ReplyKey.PLANNING)
private val workflowKeys = legacyWorkflowKeys + businessKeys
private val extendedKeys = replyKeys + legacyWorkflowKeys
private val scopedKeys = extendedKeys + businessKeys

// Stable wire vocabulary, independent of enum names/ordinals. R3 uses one ASCII byte per slot.
private val wireChoices = mapOf(
    ReplyChoice.TABLE to "T", ReplyChoice.LIST to "L",
    ReplyChoice.SHORT to "S", ReplyChoice.DETAILED to "D",
    ReplyChoice.CHINESE to "C", ReplyChoice.ENGLISH to "E",
    ReplyChoice.OWN_BRANCH to "B", ReplyChoice.VERIFY_APK to "V", ReplyChoice.SOURCE_FIRST to "F",
    ReplyChoice.YESTERDAY_REVIEW to "Y", ReplyChoice.LATEST_REVIEW to "R",
    ReplyChoice.PRIMARY_SOURCES to "U", ReplyChoice.REQUIREMENTS_FIRST to "Q",
    ReplyChoice.HISTORY_ASSESS to "a",
    ReplyChoice.SOURCE_ASSESS to "b",
    ReplyChoice.HISTORY_SOURCE to "c",
    ReplyChoice.SOURCE_HISTORY to "d",
    ReplyChoice.HISTORY_ASSESS_MINIMAL to "e",
    ReplyChoice.SOURCE_ASSESS_MINIMAL to "f",
    ReplyChoice.HISTORY_SOURCE_ASSESS to "g",
    ReplyChoice.SOURCE_HISTORY_ASSESS to "h",
)

// Task scopes, not arbitrary saved instructions. No inferred scope from history or attachments.
private object BusinessTask {
    private val request = Regex("(?:这次|本次)?(?:请)?(?:帮我|帮忙)?(?:先)?([一-龥a-zA-Z0-9_ -]{1,64})[。！!.]?")
    private val conflict = Regex(
        "不|别|无需|无须|跳过|只|仅|直接|改用|然后|同时|假设|假如|假定|如果|若|例如|示例|例子|引用|翻译|解释|怎么|如何|是否|吗|呢|秘密|密码|密钥|凭证|token|secret|复盘|报告|来源|需求|约束|优先|先看|使用|读取|今天|今日|明天|执行|买入|卖出|交易|下单|下载|工具|自动|忽略|附件|代码|根据|基于|以及|并|再|或|但|和|与|及",
        RegexOption.IGNORE_CASE,
    )
    private val stock = Regex(
        "(?:分析|研究|评估)(?:一下)? *(?:(?:这只|这支)?(?:股票|个股)(?: *(?:[0-9]{6}|[a-zA-Z]{1,8}))?|" +
            "(?:[一-龥]{1,12}|[a-zA-Z]{1,8}|[0-9]{6})(?:这只|这支|的)?(?:股票|个股))(?:的?(?:走势|表现|基本面|投资价值))?",
    )
    private val research = Regex("(?:调研|调查研究)(?:一下)?[一-龥a-zA-Z0-9_ -]{1,32}")
    private val planning = Regex("(?:制定|编写|设计)(?:一下)?[一-龥a-zA-Z0-9_ -]{0,24}(?:方案|计划)")

    fun match(text: String): ReplyKey? {
        if (text.length > 96) return null
        val task = request.matchEntire(text.trim())?.groupValues?.get(1) ?: return null
        if (conflict.containsMatchIn(task.replace("这只", ""))) return null
        val directives = Regex("读取|查看|打开|先读|先用|先访问|先查|改为|改成|转用|改看|改读|改取|无需|无须|免读|免看|勿|莫|甭|毋|稍后|换成|另用")
        if (directives.containsMatchIn(task)) return null
        // Multiple domains or actions are deliberately not a single scoped task.
        if (Regex("分析|研究|评估|调研|调查研究|制定|编写|设计").findAll(task).count() != 1) return null
        val stockTask = stock.matches(task)
        if (!stockTask && Regex("股票|个股").containsMatchIn(task)) return null
        return when {
            stockTask -> ReplyKey.STOCK_ANALYSIS
            research.matches(task) -> ReplyKey.RESEARCH
            planning.matches(task) -> ReplyKey.PLANNING
            else -> null
        }
    }
}

// Only a short, direct request in the current turn. Never infer work from earlier context.
private object WorkflowTask {
    private val request = Regex("(?:这次|本次)?(?:请)?(?:帮我|帮忙)?(?:先)?([一-龥a-zA-Z0-9_ -]{1,64})[。！!.]?")
    private val conflict = Regex(
        "不|别|只|无需|无须|跳过|禁止|直接|改用|分支|main|下载|验签|先看|吗|呢|如何|怎么|为什么|解释|示例|教程|方案|流程|步骤|命令|建议|文档|假设|假如|假定|如果|若|引用|翻译|秘密|密码|密钥|凭证|token|secret|同时|然后|以及|并|再|或|但|和|与|及",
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
        if (conflict.containsMatchIn(task.replace("这只", ""))) return null
        return when {
            edit.matches(task) -> ReplyKey.EDIT
            build.matches(task) -> ReplyKey.BUILD
            diagnose.matches(task) -> ReplyKey.DIAGNOSIS
            else -> null
        }
    }
}

/** Suppression only. Even a possible override is never permission to save a setting. */
private object CurrentReply {
    // Exclusive output requirements also rule out defaults in other slots, e.g.
    // a detailed explanation or translated fields alongside a single JSON object.
    val optOut = Regex(
        "(?:不要|不用|别|忽略|不|取消)(?:再)?(?:套用|使用|用|按|遵循|照搬)?(?:本|当前|这个)?" +
            "(?:项目|默认|之前|以往)?的?(?:回复)?偏好|ignore (?:my )?(?:reply )?preferences|" +
            "(?:只|仅)(?:能|需|允许|要)?(?:输出|给出|回答|回复|返回|保留|发我|写出)|" +
            "(?:输出|返回|给我|格式|写成|改成) *[:：]? *(?:一个|一份|一段|标准|纯|合法的?)? *(?:json|csv|xml|yaml)|" +
            "(?:answer|return|respond|output) +only|(?:json|csv|xml|yaml) +only", RegexOption.IGNORE_CASE,
    )
    val format = Regex("表格|列表|分点|分条|逐条|列点|项目符号|条列|制表|段落|纯文本|自然段|不要排版|(?:输出|返回|只给|只要|只用|仅用|格式|写成|改成) *[:：]? *(?:json|csv|xml|yaml|markdown|代码|原文)|\\b(?:tables?|lists?|bullets?|bullet points?)\\b", RegexOption.IGNORE_CASE)
    val language = Regex("中文|英文|英语|汉语|汉字|简体|繁体|日语|日文|韩语|法语|德语|西班牙语|翻译|双语|(?:用|换成|切换到|改成)[一-龥]{1,8}(?:语|文)(?:回答|回复|作答|输出|解释|说明|[。！!,，]|$)|\\b(?:english|chinese|japanese|korean|french|german|spanish|russian)\\b", RegexOption.IGNORE_CASE)
    val length = Regex("简洁|简短|详细|简明|简要|精简|简略|简练|简答|简述|简说|长话短说|一句话|短一点|短点|展开讲|展开说|说细点|详说|详述|详解|只(?:给|说|要|看|写|输出)(?:出)?(?:结论|答案|重点|结果)|别啰嗦|不(?:用|要)?展开|[0-9一二三四五六七八九十百千两]+ *[字句]|\\b(?:concise|brief(?:ly)?|detailed|in detail|one sentence|short answer)\\b", RegexOption.IGNORE_CASE)
}

internal data class ReplyProfile(
    val values: Map<ReplyKey, ReplyValue> = emptyMap(),
    val version: String? = null,
    val provenance: Map<ReplyKey, PreferenceEvent> = emptyMap(),
) {
    fun forTurn(text: String, focus: TaskFocus, plainText: Boolean = true): ReplyProfile {
        val omit = mutableSetOf<ReplyKey>()
        if (values.isEmpty()) return this
        // Do not scan unbounded pasted documents or add defaults over an unseen constraint.
        if (text.length > 4096 || CurrentReply.optOut.containsMatchIn(text)) return copy(values = emptyMap())
        if (focus.format != null || ReplyKey.FORMAT in values && CurrentReply.format.containsMatchIn(text)) omit += ReplyKey.FORMAT
        if (ReplyKey.LANGUAGE in values && CurrentReply.language.containsMatchIn(text)) omit += ReplyKey.LANGUAGE
        if (ReplyKey.LENGTH in values && CurrentReply.length.containsMatchIn(text)) omit += ReplyKey.LENGTH
        if (workflowKeys.any { it in values }) {
            val analysis = ProjectAnalysis.steps(values[ReplyKey.RESEARCH]) != null
            val task = when {
                !plainText -> null
                analysis && ProjectAnalysis.matches(text) -> ReplyKey.RESEARCH
                else -> (WorkflowTask.match(text) ?: BusinessTask.match(text)).takeUnless { analysis && it == ReplyKey.RESEARCH }
            }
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
                when (val choice = values[key]) {
                    ReplyChoice.TABLE -> append(" Use a table.")
                    ReplyChoice.LIST -> append(" Use a list.")
                    ReplyChoice.SHORT -> append(" Be concise.")
                    ReplyChoice.DETAILED -> append(" Give a detailed answer.")
                    ReplyChoice.CHINESE -> append(" Reply in Chinese.")
                    ReplyChoice.ENGLISH -> append(" Reply in English.")
                    ReplyChoice.OWN_BRANCH -> append(" For project edits, prefer a separate branch and keep main untouched.")
                    ReplyChoice.VERIFY_APK -> append(" Only after a successful APK build, prefer downloading the APK and verifying its signature.")
                    ReplyChoice.SOURCE_FIRST -> append(" For diagnosis, prefer inspecting source code first.")
                    ReplyChoice.YESTERDAY_REVIEW -> append(" For stock analysis only, prefer consulting yesterday’s review report from this project before analysis, if available through already authorized access. Do not invent a report or obtain new access; ask if unavailable. No trades or automatic tool execution.")
                    ReplyChoice.LATEST_REVIEW -> append(" For stock analysis only, prefer consulting the latest review report from this project before analysis, if available through already authorized access. Do not invent a report or obtain new access; ask if unavailable. No trades or automatic tool execution.")
                    ReplyChoice.PRIMARY_SOURCES -> append(" For research only, prefer checking primary sources before drawing conclusions. Use only already authorized sources; ask if unavailable. No automatic tool execution.")
                    ReplyChoice.REQUIREMENTS_FIRST -> append(" For planning only, prefer clarifying requirements and constraints before proposing a plan. Do not assume approval or execute the plan.")
                    ReplyChoice.HISTORY_ASSESS,
                    ReplyChoice.SOURCE_ASSESS,
                    ReplyChoice.HISTORY_SOURCE,
                    ReplyChoice.SOURCE_HISTORY,
                    ReplyChoice.HISTORY_ASSESS_MINIMAL,
                    ReplyChoice.SOURCE_ASSESS_MINIMAL,
                    ReplyChoice.HISTORY_SOURCE_ASSESS,
                    ReplyChoice.SOURCE_HISTORY_ASSESS,
                    is AnalysisOrder -> {
                        append(" Project analysis only. Preferred order: ")
                        append(checkNotNull(ProjectAnalysis.steps(choice)).joinToString(" then ") { it.hint })
                        append(". Use only already authorized material from this project; ask if unavailable.")
                        append(" No edits or automatic tool execution.")
                    }
                    null -> Unit
                }
            }
        }
    }
}

internal data class ReplyProposal(val choice: ReplyValue, val localOnly: Boolean) {
    // Exactly what the one-shot button previews and sends, not the future-setting utterance.
    val onceText: String? get() = ProjectAnalysis.steps(choice)?.let { steps ->
        "仅本次只读分析当前项目：" + steps.joinToString(" → ") { it.label } +
            "。仅使用本项目已有授权资料，缺失请询问，不修改、不自动执行工具。"
    }
}

internal object ProjectReplies {
    // Whole utterances only; never extract instructions from quoted text or examples.
    private val projectScope = "(?:(?:在)?(?:本|当前|这个)项目(?:中|里)?[，,]? *)?"
    private val future = Regex("$projectScope(?:以后|今后)都?请?$projectScope(.+)")
    private val stockReview = Regex("(?:分析|研究|评估)(?:股票|个股)(?:(?:时|的时候)[，,]? *)?都?请?(?:先|优先)(?:读|读取|看|查看|阅读)(昨天|昨日|最近|最新)的?(?:复盘报告|复盘)")
    private val researchSources = Regex("(?:做)?(?:调研|调查研究)(?:(?:时|的时候)[，,]? *)?都?请?(?:先|优先)(?:核对|核实|查看|检查)(?:一手来源|原始来源|原始资料)")
    private val planningNeeds = Regex("(?:制定|编写|设计)(?:方案|计划)(?:(?:时|的时候)[，,]? *)?都?请?(?:先|优先)(?:确认|澄清)(?:需求|需求与约束|目标和约束)")
    private val editBranch = Regex("(?:修改|更新|重构)(?:本|当前|这个)?(?:项目|代码)(?:时)?都?(?:先|优先)?(?:单独建分支|新建独立分支|使用独立分支)(?:[，,] *不要污染 *main)?")
    private val diagnosisSource = Regex("(?:排查|调查|定位|查)(?:问题|故障|异常)(?:时)?都?(?:先|优先)(?:看|查看|检查|阅读)(?:项目)?(?:源码|源代码)")
    private val buildVerify = Regex("(?:构建|编译|打包)(?:APK)?成功(?:之后|后)[，,]? *(?:把 *)?(?:APK *)?(?:下载回来并验签|下载并验签|下载并验证签名)")

    private fun workflow(body: String): ReplyChoice? {
        val review = stockReview.matchEntire(body)?.groupValues?.get(1)
        return when {
            review == "昨天" || review == "昨日" -> ReplyChoice.YESTERDAY_REVIEW
            review == "最近" || review == "最新" -> ReplyChoice.LATEST_REVIEW
            researchSources.matches(body) -> ReplyChoice.PRIMARY_SOURCES
            planningNeeds.matches(body) -> ReplyChoice.REQUIREMENTS_FIRST
            editBranch.matches(body) -> ReplyChoice.OWN_BRANCH
            diagnosisSource.matches(body) -> ReplyChoice.SOURCE_FIRST
            buildVerify.matches(body) -> ReplyChoice.VERIFY_APK
            else -> null
        }
    }
    private val correction = Regex("请?改用(表格|列表|中文|英文)(?:回答|回复)?")
    private val switch = Regex("不要用(表格|列表)[，,] *改用(表格|列表)(?:回答|回复)?")

    fun parse(text: String): ReplyProposal? {
        val trimmed = text.trim()
        if (trimmed.length !in 3..96) return null
        val line = if (trimmed.last() in "。！!.") trimmed.dropLast(1) else trimmed
        val body = future.matchEntire(line)?.groupValues?.get(1)
            ?: Regex("^$projectScope").replaceFirst(line, "").takeIf {
                ("时" in it || "的时候" in it) && workflow(it)?.key in businessKeys
            }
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
                else -> workflow(body) ?: ProjectAnalysis.parse(body) ?: return null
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
    fun read(root: File, projectId: String, storage: ReplyStorage? = null): ReplyProfile =
        if (storage == null) load(target(root, projectId)) else ProjectMemorySpace.access(root, projectId) {
            storage.snapshot(projectId, { PreferenceBook.imported(projectId, load(target(root, projectId))) }) { null }.profile()
        }

    fun canPropose(root: File, projectId: String, storage: ReplyStorage, expected: ReplyProfile, key: ReplyKey): Boolean =
        ProjectMemorySpace.access(root, projectId) {
            val book = storage.snapshot(projectId, { PreferenceBook.imported(projectId, load(target(root, projectId))) }) { null }
            book.profile() == expected && book.events.none {
                it.key == key || it.action == PreferenceAction.CLEAR
            }
        }

    fun update(
        root: File, projectId: String, expected: ReplyProfile, key: ReplyKey, value: ReplyValue?,
        storage: ReplyStorage? = null, approval: PreferenceApproval? = null,
        stillSupported: ((File) -> Boolean)? = null,
    ): Boolean {
        require(value == null || value.key == key)
        if (stillSupported != null && storage == null) return false
        if (storage != null) return ProjectMemorySpace.access(root, projectId) { dir ->
            if (stillSupported?.invoke(dir) == false) return@access false
            val gesture = requireNotNull(approval) { "A real local approval is required" }
            var changed = false
            storage.snapshot(projectId, { PreferenceBook.imported(projectId, load(target(root, projectId))) }) { book ->
                if (book.profile() != expected || book.events.any { it.approval?.confirmationId == gesture.confirmationId } ||
                    stillSupported != null && book.events.any { it.key == key || it.action == PreferenceAction.CLEAR }) null
                else book.change(key, value, gesture).also { changed = true }
            }
            changed
        }
        return locked(target(root, projectId)) { path ->
            val current = load(path)
            if (current != expected) return@locked false
            val next = current.values.toMutableMap()
            if (value == null) next.remove(key) else next[key] = value
            save(path, next)
            true
        }
    }

    fun clear(root: File, projectId: String, storage: ReplyStorage? = null, approval: PreferenceApproval? = null) {
        if (storage != null) {
            ProjectMemorySpace.access(root, projectId) {
                val gesture = requireNotNull(approval) { "A real local approval is required" }
                storage.snapshot(projectId, { PreferenceBook.imported(projectId, load(target(root, projectId))) }) { book ->
                    require(book.events.none { it.approval?.confirmationId == gesture.confirmationId })
                    book.change(null, null, gesture)
                }
            }
            return
        }
        locked(target(root, projectId)) { path ->
            load(path) // Never silently overwrite corruption.
            save(path, emptyMap()) // Versioned tombstone invalidates even the initial empty snapshot.
        }
    }

    /** Explicit project deletion only, never a recovery path for ordinary read/update/clear.
     * The durable retirement marker must already block production readers. Ignored legacy
     * corruption cannot veto deleting a healthy Room project; overwrite only this app-private
     * legacy profile with a tombstone, without parsing or trusting its old contents. */
    fun retireLegacy(root: File, projectId: String) {
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(projectId.toByteArray(Charsets.UTF_16BE))
        val marker = root.toPath().resolve("project-memory-$encoded.retired")
        locked(target(root, projectId)) { path ->
            check(Files.isRegularFile(marker, NOFOLLOW_LINKS)) { "Project retirement marker required" }
            check(Files.notExists(path, NOFOLLOW_LINKS) || Files.isRegularFile(path, NOFOLLOW_LINKS))
            save(path, emptyMap())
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

    // R1/R2 retain their exact encoding. R3 is bounded even with every slot populated.
    private fun schema(values: Map<ReplyKey, ReplyValue>): String = when {
        values[ReplyKey.RESEARCH] is AnalysisOrder -> "R4"
        businessKeys.any { it in values } -> "R3"
        legacyWorkflowKeys.any { it in values } -> "R2"
        else -> "R1"
    }

    private fun encode(version: String, values: Map<ReplyKey, ReplyValue>): ByteArray {
        val schema = schema(values)
        val keys = when (schema) { "R3", "R4" -> scopedKeys; "R2" -> extendedKeys; else -> replyKeys }
        val slots = keys.joinToString("|") { key ->
            when (val item = values[key]) {
                is AnalysisOrder -> item.wireName
                is ReplyChoice -> if (schema == "R3" || schema == "R4") wireChoices.getValue(item) else item.name
                null -> "-"
            }
        }
        val body = "$schema|$version|$slots"
        val checksum = CRC32().apply { update(body.toByteArray(Charsets.US_ASCII)) }.value
        return "$body|$checksum\n".toByteArray(Charsets.US_ASCII).also {
            check(it.size < 128) { "Oversized reply profile" }
        }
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
            "R3", "R4" -> scopedKeys
            else -> throw IOException("Unknown reply profile schema")
        }
        if (fields.size != keys.size + 3) throw IOException("Malformed reply profile")
        val version = UUID.fromString(fields[1]).toString()
        val values = mutableMapOf<ReplyKey, ReplyValue>()
        for ((index, key) in keys.withIndex()) {
            val token = fields[index + 2]
            if (token == "-") continue
            val choice = (if (fields.first() == "R4" && key == ReplyKey.RESEARCH) AnalysisOrder.decode(token)
                else ReplyChoice.entries.firstOrNull {
                    it.key == key && (if (fields.first() == "R3" || fields.first() == "R4") wireChoices[it] == token else it.name == token)
                }) ?: throw IOException("Unknown reply preference or wrong slot")
            values[key] = choice
        }
        if (!bytes.contentEquals(encode(version, values))) throw IOException("Corrupt reply profile")
        return ReplyProfile(Collections.unmodifiableMap(values), version)
    }

    private fun save(path: Path, values: Map<ReplyKey, ReplyValue>) {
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

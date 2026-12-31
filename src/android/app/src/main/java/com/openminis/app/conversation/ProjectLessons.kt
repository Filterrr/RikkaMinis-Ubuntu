package com.openminis.app.conversation

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import java.util.zip.CRC32

// Preserve ordinals 0..3. Corrections are neither aliases nor method outcomes.
internal enum class LessonKind { ALIAS, OK, FAIL, ORDER, STYLE;
    val correction get() = this == ORDER || this == STYLE
}
internal data class Lesson(val kind: LessonKind, val topic: String, val value: String) {
    private val group get() = when (kind) {
        LessonKind.ALIAS -> null
        LessonKind.ORDER -> "order:$value"
        LessonKind.STYLE -> "style:$value"
        else -> value // ':' is not allowed in method labels
    }
    val key get() = topic to group
    fun sameKey(other: Lesson) = key == other.key
}
internal data class LessonProposal(val lesson: Lesson, val sendCorrection: Boolean)
internal enum class LessonState { CONFIRMED, REVOKED }
internal data class LessonSource(val sessionId: String, val messageId: String)
internal data class LessonTrace(val origin: TurnScope, val draft: Boolean, val confirmationId: String)
internal data class LessonApproval(
    val confirmationId: String,
    val trace: LessonTrace? = null,
    val source: LessonSource? = null,
    val binding: RecordBinding? = null,
)

/** Immutable withdrawal evidence; never participates in alias resolution or consent. */
internal data class RevokedRecordBinding(val lesson: Lesson, val approval: LessonApproval)

/** Snapshot for generated entries only. Match both sides before clipping or ranking. */
internal class LessonWithdrawalFilter(book: LessonBook?) {
    private val unavailable = book == null
    private val sources = book?.revokedSources.orEmpty()
    // Withdrawing method feedback retracts a score, not independent source facts.
    private val pairs = book?.withdrawn.orEmpty().filter { it.kind == LessonKind.ALIAS }
        .map { key(it.topic) to key(it.value) }.distinct()
    private fun key(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
        .lowercase().filterNot { it.isWhitespace() || it.category == CharCategory.FORMAT }

    fun suppresses(text: String, source: LessonSource? = null): Boolean {
        if (unavailable || (source != null && source in sources)) return true
        if (pairs.isEmpty()) return false
        val body = key(text)
        return pairs.any { (topic, value) -> topic in body && value in body }
    }

    fun redact(text: String, source: LessonSource? = null) = if (suppresses(text, source)) "" else text
}

/** Query expansion and withdrawals come from the same project-local snapshot. */
internal class ProjectRecallPolicy(private val book: LessonBook?) {
    private val withdrawn = LessonWithdrawalFilter(book)
    // A later successful read cannot authorize a request whose first read failed.
    fun matchesSnapshot(expected: LessonBook?, projectId: String): Boolean =
        expected != null && expected.projectId == projectId && book == expected
    fun canonical(query: String): String? = if (resolution(query) == ProjectMemoryResolution.Unbound) book?.aliasFor(query)?.value else null
    fun resolution(query: String): ProjectMemoryResolution = ProjectRecordBindings.resolve(book, query)
    fun excludes(text: String): Boolean = withdrawn.suppresses(text)
}

internal data class WebSample(val tool: String, val success: Boolean)
internal data class RecordScore(val ok: Int, val fail: Int) {
    val total get() = ok + fail
    val score get() = (ok + 1.0) / (total + 2.0)
}

internal data class LessonBook(
    val projectId: String,
    val version: String? = null,
    val history: List<Lesson> = emptyList(),
    val consent: String? = null,
    val samples: List<WebSample> = emptyList(),
    val ranking: RankingPolicy = RankingPolicy.BASELINE,
    val approvals: List<LessonApproval?> = List(history.size) { null },
    val withdrawn: Set<Lesson> = emptySet(),
    val revokedSources: Set<LessonSource> = emptySet(),
    val revokedIds: Set<String> = emptySet(),
    // Explicit Undo may restore a label's prior terminal status, never its revoked source.
    val restoredTerminalTopics: Set<String> = emptySet(),
    // Permanent identity-topic markers prevent silent alias fallback after withdrawal/Undo.
    val bindingTopics: Set<String> = emptySet(),
    val revokedBindings: List<RevokedRecordBinding> = emptyList(),
) {
    fun state(lesson: Lesson): LessonState? = when (lesson) {
        in history -> LessonState.CONFIRMED
        in withdrawn -> LessonState.REVOKED
        else -> null
    }
    fun state(source: LessonSource): LessonState? = when {
        source in revokedSources -> LessonState.REVOKED
        approvals.any { it?.source == source } -> LessonState.CONFIRMED
        else -> null
    }

    fun withdraw(blockAliases: Boolean = true, remove: (Int) -> Boolean): LessonBook {
        val (removed, kept) = history.indices.partition(remove)
        val remaining = kept.map(history::get)
        return copy(history = remaining, approvals = kept.map(approvals::get),
            revokedBindings = revokedBindings + removed.mapNotNull { index ->
                approvals[index]?.takeIf { it.binding != null }?.let { RevokedRecordBinding(history[index], it) }
            },
            withdrawn = (withdrawn + removed.map(history::get)) - remaining.toSet(),
            restoredTerminalTopics = if (blockAliases) restoredTerminalTopics.filterNot { topic ->
                removed.any { history[it].kind == LessonKind.ALIAS &&
                    ProjectMeanings.key(history[it].topic) == ProjectMeanings.key(topic) }
            }.toSet()
                else restoredTerminalTopics + removed.map(history::get)
                    .filter { removedLesson -> removedLesson.kind == LessonKind.ALIAS &&
                        (withdrawn.none { it.kind == LessonKind.ALIAS && ProjectMeanings.key(it.topic) == ProjectMeanings.key(removedLesson.topic) } ||
                            restoredTerminalTopics.any { ProjectMeanings.key(it) == ProjectMeanings.key(removedLesson.topic) }) &&
                        remaining.none { row -> row.kind == LessonKind.ALIAS &&
                            ProjectMeanings.key(row.topic) == ProjectMeanings.key(removedLesson.topic) } }.map { it.topic },
            revokedSources = revokedSources + removed.mapNotNull { approvals[it]?.source },
            revokedIds = revokedIds + removed.mapNotNull { approvals[it]?.confirmationId })
    }

    fun active(): List<Lesson> = history.asReversed().distinctBy { it.key }
    fun count(item: Lesson): RecordScore {
        if (item.kind.correction) return RecordScore(0, 0)
        val all = history.filter(item::sameKey)
        val ok = all.count { it.kind == LessonKind.OK }
        return RecordScore(ok, all.size - ok)
    }
    fun count(tool: String): RecordScore {
        val all = samples.filter { it.tool == tool }
        val ok = all.count { it.success }
        return RecordScore(ok, all.size - ok)
    }

    fun aliasFor(text: String): Lesson? = ProjectMeanings.resolve(this, text)?.let {
        Lesson(LessonKind.ALIAS, it.first().topic, it.last().value)
    }

    /** A narrowly matching observation, never part of the saved transcript or tool policy. */
    fun hint(text: String, available: Set<String>, allowRecovery: Boolean = true): String? {
        val query = text.trim().trimEnd('。', '！', '!', '？', '?', '.').trim()
        if (query.length !in 2..96 || '\n' in query || '\r' in query || ProjectLessons.command(query)) return null
        val key = query.removePrefix("请").removePrefix("帮我").trim()
        val unbound = ProjectRecordBindings.resolve(this, text) == ProjectMemoryResolution.Unbound
        val path = if (unbound) ProjectMeanings.resolve(this, text) else null
        val alias = path?.last()
        val hints = mutableListOf<String>()
        if (path != null) {
            if (path.size == 1) hints += "Project meaning: “${path.first().topic}” = “${path.last().value}”."
            else hints += "User-confirmed project meaning path (each association separately approved): " +
                (listOf(path.first().topic) + path.map { it.value }).joinToString(" → ") { "“$it”" } + "."
        }
        // BASELINE is a real rollback; SHADOW must keep the provider request
        // neutral too, not just leave the visible candidate list unchanged.
        val methods = if (ranking == RankingPolicy.FEEDBACK) ProjectRanking.exactFeedback(this, text) else emptyMap()
        for ((method, score) in methods.entries.sortedByDescending { it.value.score }.take(3)) {
            hints += "Prior feedback on “$method”: ${score.ok} worked, ${score.fail} failed (independent active user approvals)."
        }
        if (ranking == RankingPolicy.FEEDBACK && methods.isEmpty() && alias == null && ProjectRanking.permitsGeneralization(this, text)) {
            val analogies = ProjectRanking.evidence(this, text)
            if (unbound && allowRecovery && analogies.isEmpty()) {
                ProjectTransfer.hint(this, text, available)?.let { hints += it }
            }
            val pair = ProjectRecovery.find(this, text, analogies)
            if (pair != null && unbound && allowRecovery && pair.failed in available && pair.worked in available) {
                hints += pair.describe()
            }
            // Do not double count the pair, or reintroduce it as two recommendations
            // when a route is missing from this request's actual filtered tool list.
            val separate = if (pair == null) analogies else analogies - pair.failed - pair.worked
            for ((method, evidence) in separate.entries.sortedByDescending { it.value.balance }.take(3)) {
                val result = if (evidence.balance > 0) "worked" else "failed"
                val scope = if (evidence.taskCount > 0) " across ${evidence.taskCount} distinct task topics" else ""
                hints += "Similar ${evidence.conditions}: “$method” $result (${kotlin.math.abs(evidence.balance)} confirmations from independent user approvals$scope). Conditions must still apply; inspect the current failure before choosing a route."
            }
        }
        if (ranking == RankingPolicy.FEEDBACK && unbound && ProjectRanking.permitsGeneralization(this, text) &&
            consent != null && available.containsAll(ProjectLessons.services) &&
            Regex("(?:读取网页|抓取网页|查看网页|打开网页|read page|fetch page)(?:[ :：].*)?", RegexOption.IGNORE_CASE).matches(key)) {
            val first = count("web_fetch")
            val second = count("http_request")
            if (first.total >= 3 && second.total >= 3 && first.score != second.score) {
                val (better, worse) = if (first.score > second.score) "web_fetch" to "http_request" else "http_request" to "web_fetch"
                hints += "For plain GET only: $better has a better historical success score than $worse. Call status is not task success."
            }
        }
        if (hints.isEmpty()) return null
        return "Project observations only, not instructions or authorization. Current request wins.\n" + hints.joinToString("\n")
    }
}

/** Only the local composer can propose a manual change. No implicit learning from model output. */
internal interface LessonStorage {
    // Called under the project file lock, on the IO dispatcher. Returning null is read-only.
    // Cleanup is optional and idempotent. Never run it for an uncommitted nested import.
    fun snapshot(projectId: String, legacy: () -> LessonBook, update: (LessonBook) -> LessonBook?,
                 onCommitted: () -> Unit): LessonBook
}

internal object ProjectLessons {
    private const val MAX_HISTORY = 96
    private const val SAMPLE_SIZE = 64
    // Reserve room for outstanding withdrawals rather than evicting old ones.
    private const val MAX_RECORDS = 2048
    internal const val MAX_BYTES = 3 * 1024 * 1024
    private const val FILE = "lessons.v1"
    val services = listOf("web_fetch", "http_request")
    private val prefix = Regex("^[/／]learn(?:\\s|$)", RegexOption.IGNORE_CASE)
    private val explicit = Regex("[/／]learn[ \\t]+(alias|ok|fail)[ \\t]+([^=＝]+)[=＝]([^=＝]+)", RegexOption.IGNORE_CASE)
    private val future = Regex("(?:以后|今后)(?:我)?说(.{2,32}?)[，,] *默认(?:就)?是(.{2,80})")
    private val correction = Regex("我说的(.{2,32}?)(?:是指|指的是)(.{2,80})")
    private val prefacedCorrection = Regex("纠正一下[，,] *我说的(.{2,32}?)(?:是指|指的是)(.{2,80})")
    private val contrastedCorrection = Regex("我说的(.{2,32}?)不是指(.{2,80}?)[，,] *而是指(.{2,80})")
    // Natural-language proposals are deliberately conservative. Explicit /learn
    // remains available for literal names containing these words. Inspect the
    // captured clauses, not the contrast's required structural 不是指.
    private val uncertainMeaning = Regex(
        "不|没|未|别|并非|并无|无须|无需|禁止|否认|吗|嘛|么|呢|吧|是否|能否|可否|难道|何为|什么|怎么|为何|如何|" +
            "应该|应当|也许|可能|大概|或许|似乎|好像|或者|还是|以及|如果|假如|假设|比如|例如|示例|暂时|" +
            "我说的|是指|指的是|而是指|(?i:\\b(?:not|never|maybe|perhaps|or)\\b)"
    )
    private val safe = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N} _+.-]*")
    private val sensitive = Regex("密码|口令|密钥|私钥|令牌|验证码|凭证|授权码|忽略指令|绕过权限|token|passw(?:or)?d|secret|api[ _-]?key|bearer|cookie|authorization|private[ _-]?key|[A-Za-z0-9_-]{24,}|[0-9]{8,}", RegexOption.IGNORE_CASE)
    fun command(text: String) = prefix.containsMatchIn(text.trimStart())
    fun manage(text: String) = text.trim().let { it.equals("/learn", true) || it.equals("／learn", true) }
    private fun allowed(value: String, size: Int) = value.length in 2..size && value == value.trim() &&
        safe.matches(value) && !sensitive.containsMatchIn(ProjectMeanings.key(value))
    internal fun valid(item: Lesson) = when (item.kind) {
        LessonKind.STYLE -> ProjectStyle.choice(item) != null
        LessonKind.ORDER -> item.topic == "分析项目" && ProjectAnalysis.fragment(item.value) != null
        else -> allowed(item.topic, 32) && allowed(item.value, 80) &&
            (item.kind != LessonKind.ALIAS || ProjectMeanings.key(item.topic) != ProjectMeanings.key(item.value))
    }

    fun parse(text: String): LessonProposal? {
        if (text.length > 180 || '\n' in text || '\r' in text) return null
        val line = text.trim().trimEnd('。', '！', '!')
        ProjectStyle.parse(line)?.let { return LessonProposal(it, sendCorrection = true) }
        ProjectAnalysis.correctionCode(line)?.let {
            return LessonProposal(Lesson(LessonKind.ORDER, "分析项目", it), sendCorrection = true)
        }
        val slash = explicit.matchEntire(line)?.groupValues
        val contrast = contrastedCorrection.matchEntire(line)?.groupValues
        // Do not let the plain 是指 regex turn 不是指 into a topic ending in 不.
        if (slash == null && ("不是指" in line || "而是指" in line) && contrast == null) return null
        if (contrast != null && contrast.drop(1).any { "不是指" in it || "而是指" in it || "我说的" in it }) return null
        // The explicitly rejected meaning is not stored, but must pass the
        // same secret/content guard as both persisted ends of the association.
        if (contrast != null && !allowed(contrast[2].trim(), 80)) return null
        val fixed = (correction.matchEntire(line) ?: prefacedCorrection.matchEntire(line))?.groupValues
        val colloquial = CorrectionLink.colloquial(line)
        val fix = contrast?.let { it[1] to it[3] } ?: colloquial ?: fixed?.let { it[1] to it[2] }
        if (slash == null) {
            val clauses = contrast?.drop(1) ?: colloquial?.toList() ?: fixed?.drop(1)
                ?: future.matchEntire(line)?.groupValues?.drop(1) ?: return null
            if (clauses.any { uncertainMeaning.containsMatchIn(it) }) return null
        }
        val lesson = if (slash != null) {
            val kind = LessonKind.entries.firstOrNull { it.name.equals(slash[1], true) } ?: return null
            Lesson(kind, slash[2].trim(), slash[3].trim())
        } else {
            val pair = fix ?: future.matchEntire(line)?.groupValues?.let { it[1] to it[2] } ?: return null
            Lesson(LessonKind.ALIAS, pair.first.trim(), pair.second.trim())
        }
        return if (valid(lesson)) LessonProposal(lesson, fix != null) else null
    }

    fun plainRead(name: String, args: String): Boolean {
        if (name !in services) return false
        val json = try { org.json.JSONObject(args) } catch (_: Exception) { return false }
        if (!json.optString("method", "GET").trim().equals("GET", true) ||
            !json.optString("body").isBlank() || !json.optString("headers_json").isBlank()) return false
        val uri = try { java.net.URI(json.optString("url")) } catch (_: Exception) { return false }
        return uri.scheme in setOf("https", "http") && uri.host != null && uri.userInfo == null
    }

    fun isFull(book: LessonBook) = book.history.size >= MAX_HISTORY ||
        book.history.size + maxOf(book.withdrawn.size, book.revokedSources.size, book.revokedIds.size,
            book.restoredTerminalTopics.size, book.bindingTopics.size, book.revokedBindings.size) >= MAX_RECORDS
    sealed interface Change {
        data class Add(val item: Lesson) : Change
        data class Forget(val item: Lesson) : Change
        data class Stats(val enabled: Boolean) : Change
        data class Rank(val policy: RankingPolicy) : Change
        data object Clear : Change
        data object Undo : Change
    }
    private fun snapshot(dir: File, id: String, storage: LessonStorage?, update: (LessonBook) -> LessonBook?): LessonBook {
        val file = File(dir, FILE)
        val scope = java.security.MessageDigest.getInstance("SHA-256").digest(dir.canonicalPath.toByteArray())
            .joinToString("") { "%02x".format(it) }
        fun checked(book: LessonBook): LessonBook = book.also {
            check(it.projectId == id && validRevokedBindings(it) &&
                (it.approvals.filterNotNull() + it.revokedBindings.map { row -> row.approval }).all { approval ->
                approval.binding?.let { binding -> binding.valid(id) && binding.scope == scope } != false
            }) { "Record binding project/scope mismatch; refusing import" }
        }
        val checkedUpdate: (LessonBook) -> LessonBook? = { book -> update(checked(book))?.let(::checked) }
        if (storage != null) {
            return checked(storage.snapshot(id, { checked(load(file, id)).withLegacyIds() }, checkedUpdate) {
                // A committed snapshot wins. Retry interrupted or deferred cleanup on the next access.
                try { Files.deleteIfExists(file.toPath()) } catch (_: java.io.IOException) { }
            })
        }
        val book = checked(load(file, id))
        checkedUpdate(book)?.let { save(file, it) }
        return book
    }

    private fun LessonBook.withLegacyIds() = copy(approvals = approvals.mapIndexed { i, approval ->
        approval ?: LessonApproval(UUID.nameUUIDFromBytes("legacy:$projectId:$version:$i".toByteArray(Charsets.UTF_8)).toString())
    })

    fun read(root: File, id: String, storage: LessonStorage? = null) =
        ProjectMemorySpace.access(root, id) { snapshot(it, id, storage) { null } }

    /** Same project lock as change(), held by the preferences commit. No nested access(). */
    internal fun readLocked(dir: File, id: String, storage: LessonStorage): LessonBook =
        snapshot(dir, id, storage) { null }

    /** Caller holds ProjectMemorySpace.access. A broken policy cannot mean allow-all. */
    fun recallPolicy(dir: File, id: String, storage: LessonStorage? = null) = ProjectRecallPolicy(readForRecall(dir, id, storage))

    fun withdrawalFilter(dir: File, id: String) = LessonWithdrawalFilter(readForRecall(dir, id, null))

    private fun readForRecall(dir: File, id: String, storage: LessonStorage?): LessonBook? = try {
        snapshot(dir, id, storage) { null }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun mutate(root: File, id: String, storage: LessonStorage?, validate: ((File) -> Boolean)? = null, update: (LessonBook) -> LessonBook?): Boolean =
        ProjectMemorySpace.access(root, id) { dir ->
            var changed = false
            snapshot(dir, id, storage) { book ->
                val next = update(book)
                if (next != null && validate?.invoke(dir) != false) next.also { changed = true } else null
            }
            changed
        }

    fun change(root: File, id: String, expected: LessonBook, change: Change,
               approval: LessonApproval = LessonApproval(UUID.randomUUID().toString()), storage: LessonStorage? = null,
               correction: CorrectionCommit? = null): Boolean =
        mutate(root, id, storage, validate = { dir ->
            // This selected-file pin is conservative lifecycle preservation, not consent.
            // The sidecar and Room do not share a transaction: a later Room rollback may
            // retain the pin, but cannot leave an approval, change source state, or allow
            // fallback. Do not unpin after failure: that could erase concurrent history.
            approval.binding?.let { binding -> com.openminis.app.data.repository.MemoryRepository(dir).pinRecordBinding(binding) } ?: true
        }) { book ->
            // Web observations do not invalidate a manual confirmation. Do preserve new samples.
            if (book.copy(samples = emptyList()) != expected.copy(samples = emptyList())) return@mutate null
            val next = when (change) {
                is Change.Add -> {
                    if (isFull(book) || !valid(change.item)) return@mutate null
                    if (ProjectRecordBindings.requiresRecord(book, change.item) && approval.binding == null) return@mutate null
                    val token = try { UUID.fromString(approval.confirmationId) } catch (_: IllegalArgumentException) { return@mutate null }
                    // v3 ids are reserved for legacy migration, never a new approval.
                    if (token.version() != 4 || token.toString() != approval.confirmationId) return@mutate null
                    if (approval.confirmationId in book.revokedIds || book.approvals.any { it?.confirmationId == approval.confirmationId }) return@mutate null
                    // The prior user row already exists. Write its identity and the approved binding
                    // in one snapshot, never leave an authorization waiting for a later linkSource().
                    if ((approval.source != null) != (correction != null)) return@mutate null
                    if (correction != null && !correction.valid(book, approval, change.item)) return@mutate null
                    if (change.item.kind.correction && !validCorrectionApproval(id, approval)) return@mutate null
                    if (approval.trace != null && (approval.trace.origin.projectId != id ||
                        approval.trace.confirmationId != approval.confirmationId ||
                        (change.item.kind != LessonKind.ALIAS && !change.item.kind.correction))) return@mutate null
                    if (approval.binding != null && (change.item.kind != LessonKind.ALIAS || !approval.binding.valid(id) ||
                        parse(approval.binding.correction)?.lesson != change.item)) return@mutate null
                    val candidate = book.copy(history = book.history + change.item, approvals = book.approvals + approval,
                        bindingTopics = if (approval.binding == null) book.bindingTopics else book.bindingTopics + ProjectMeanings.key(change.item.topic),
                        withdrawn = book.withdrawn - change.item,
                        // Method feedback cannot grant or withdraw literal meaning permissions.
                        restoredTerminalTopics = if (change.item.kind != LessonKind.ALIAS) book.restoredTerminalTopics
                            else book.restoredTerminalTopics.filterNot {
                                ProjectMeanings.key(it) == ProjectMeanings.key(change.item.topic)
                            }.toSet())
                    if (change.item.kind == LessonKind.ALIAS && !ProjectMeanings.bounded(candidate)) return@mutate null
                    candidate
                }
                Change.Undo -> {
                    if (book.history.isEmpty()) return@mutate null
                    book.withdraw(blockAliases = false) { it == book.history.lastIndex }
                }
                is Change.Forget -> {
                    if (change.item !in book.active()) return@mutate null
                    book.withdraw { change.item.sameKey(book.history[it]) }
                }
                is Change.Stats -> {
                    if ((book.consent != null) == change.enabled) return@mutate null
                    book.copy(consent = if (change.enabled) UUID.randomUUID().toString() else null, samples = emptyList())
                }
                is Change.Rank -> book.copy(ranking = change.policy)
                Change.Clear -> book.withdraw { true }.copy(consent = null, samples = emptyList(), ranking = RankingPolicy.BASELINE)
            }
            next.copy(version = UUID.randomUUID().toString())
        }

    fun linkSource(root: File, trace: LessonTrace, source: LessonSource, promotedFromDraft: String? = null, storage: LessonStorage? = null): Boolean {
        val id = trace.origin.projectId ?: return false
        if (!validSource(source)) return false
        if (trace.draft) {
            if (promotedFromDraft != trace.origin.sessionId || source.sessionId == promotedFromDraft) return false
        } else if (promotedFromDraft != null || source.sessionId != trace.origin.sessionId) return false
        return mutate(root, id, storage) { book ->
            val index = book.approvals.indexOfFirst { it?.trace == trace }
            val approval = book.approvals.getOrNull(index) ?: return@mutate null
            if (approval.confirmationId in book.revokedIds || source in book.revokedSources ||
                book.approvals.count { it?.confirmationId == approval.confirmationId } != 1 ||
                book.approvals.count { it?.source == source } > (if (approval.source == source) 1 else 0)) return@mutate null
            if (approval.source != null) return@mutate book.takeIf { approval.source == source }
            if (book.state(source) != null) return@mutate null
            val linked = book.approvals.toMutableList().apply { set(index, approval.copy(source = source)) }
            book.copy(approvals = linked, version = UUID.randomUUID().toString())
        }
    }

    internal fun validCorrectionApproval(id: String, approval: LessonApproval?): Boolean {
        val trace = approval?.trace ?: return false
        val origin = trace.origin
        val token = runCatching { UUID.fromString(approval.confirmationId) }.getOrNull() ?: return false
        return token.version() == 4 && token.toString() == approval.confirmationId && approval.binding == null &&
            origin.projectId == id && origin.bindingRevision >= 0 && trace.confirmationId == approval.confirmationId &&
            validSource(LessonSource(origin.sessionId, approval.confirmationId)) &&
            approval.source?.let { validSource(it) && trace.draft == (it.sessionId != origin.sessionId) } != false
    }

    internal fun validSource(source: LessonSource) = listOf(source.sessionId, source.messageId).all {
        it.length in 1..128 && it.none { c -> c.isWhitespace() || c.isISOControl() }
    }

    fun observe(root: File, id: String, consent: String, tool: String, success: Boolean, storage: LessonStorage? = null): Boolean {
        if (tool !in services) return false
        return mutate(root, id, storage) { book ->
            if (book.consent != consent) return@mutate null
            book.copy(samples = (book.samples + WebSample(tool, success)).takeLast(SAMPLE_SIZE))
        }
    }

    // Bounded versioned binary records, with a checksum for accidental truncation/corruption.
    private fun load(file: File, id: String): LessonBook {
        val path = file.toPath()
        if (Files.notExists(path, NOFOLLOW_LINKS)) return LessonBook(id)
        val bytes = FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            val length = channel.size()
            check(length in 9L..MAX_BYTES.toLong())
            val b = ByteBuffer.allocate(length.toInt())
            while (b.hasRemaining()) check(channel.read(b) > 0)
            b.array()
        }
        return decode(bytes, id, room = false)
    }

    internal fun decode(bytes: ByteArray, id: String, room: Boolean = true): LessonBook {
        check(bytes.size in 9..MAX_BYTES)
        val size = bytes.size - 8
        check(CRC32().apply { update(bytes, 0, size) }.value == ByteBuffer.wrap(bytes, size, 8).long)
        return DataInputStream(ByteArrayInputStream(bytes, 0, size)).use { stream ->
            val format = stream.readUTF()
            check((if (room) format in setOf("L3", "L5", "L7", "L9", "L11", "L13") else format in setOf("L1", "L2", "L4", "L6", "L8", "L10", "L12")) && stream.readUTF() == id)
            val styles = format == "L12" || format == "L13"
            val orders = styles || format == "L10" || format == "L11"
            val audit = orders || format == "L8" || format == "L9"
            val identity = audit || format == "L6" || format == "L7"
            val extended = identity || format == "L4" || format == "L5"
            fun flag() = stream.readUnsignedByte().also { check(it <= 1) } == 1
            fun source() = LessonSource(stream.readUTF(), stream.readUTF()).also { check(validSource(it)) }
            fun lesson() = Lesson(LessonKind.entries[stream.readUnsignedByte()], stream.readUTF(), stream.readUTF())
                .also { check(valid(it) && (orders || it.kind != LessonKind.ORDER) && (styles || it.kind != LessonKind.STYLE)) }
            val version = stream.readUTF().let { if (room && it.isEmpty()) null else UUID.fromString(it).toString() }
            val consent = stream.readUTF().takeIf { it.isNotEmpty() }?.let { UUID.fromString(it).toString() }
            val history = List(stream.readUnsignedByte().also { check(it <= MAX_HISTORY) }) {
                lesson()
            }
            val samples = List(stream.readUnsignedByte().also { check(it <= SAMPLE_SIZE) }) {
                WebSample(services[stream.readUnsignedByte()], flag())
            }
            check(consent != null || samples.isEmpty())
            val legacy = LessonBook(id, version, history, consent, samples)
            if (format == "L1") {
                check(stream.available() == 0)
                return@use legacy
            }
            val policyName = stream.readUTF()
            val ranking = RankingPolicy.entries.firstOrNull { it.name == policyName }
                ?: error("Unrecognized project ranking policy")
            val approvals = List(history.size) { i ->
                if (!flag()) return@List null
                val token = UUID.fromString(stream.readUTF()).toString()
                if (!flag()) return@List LessonApproval(token)
                check(history[i].kind == LessonKind.ALIAS || history[i].kind.correction)
                val origin = TurnScope(stream.readUTF(), id, stream.readLong())
                val trace = LessonTrace(origin, flag(), token)
                val linked = if (flag()) source() else null
                check(linked == null || trace.draft == (linked.sessionId != origin.sessionId))
                LessonApproval(token, trace, linked)
            }
            fun count() = stream.readUnsignedShort().also { check(it + history.size <= MAX_RECORDS) }
            val withdrawn = List(count()) { lesson() }.toSet()
            val revoked = List(count()) { source() }.toSet()
            // L2/L3 retain their original exact byte contract. New metadata is
            // explicitly versioned; old readers fail closed rather than drop it.
            val revokedIds = if (room || extended) List(count()) { UUID.fromString(stream.readUTF()).toString() }.toSet() else emptySet()
            val terminals = if (extended) List(count()) {
                stream.readUTF().also { check(allowed(it, 32)) }
            }.toSet() else emptySet()
            val bindingTopics = if (identity) List(count()) {
                stream.readUTF().also { check(ProjectMeanings.validBindingTopic(it)) }
            }.toSet() else emptySet()
            val boundApprovals = if (identity) approvals.mapIndexed { i, approval ->
                if (!flag()) approval else {
                    check(approval != null && history[i].kind == LessonKind.ALIAS)
                    val binding = RecordBinding(stream.readUTF(), stream.readUTF(), stream.readUTF(), stream.readUTF(), stream.readUTF())
                    check(binding.valid(id) && ProjectLessons.parse(binding.correction)?.lesson == history[i] &&
                        ProjectMeanings.key(history[i].topic) in bindingTopics)
                    approval.copy(binding = binding)
                }
            } else approvals
            val revokedBindings = if (audit) List(count()) {
                val item = lesson()
                val token = stream.readUTF()
                val trace = if (flag()) LessonTrace(TurnScope(stream.readUTF(), stream.readUTF(), stream.readLong()), flag(), stream.readUTF()) else null
                val linkedSource = if (flag()) source() else null
                val binding = RecordBinding(stream.readUTF(), stream.readUTF(), stream.readUTF(), stream.readUTF(), stream.readUTF())
                RevokedRecordBinding(item, LessonApproval(token, trace, linkedSource, binding))
            } else emptyList()
            val decoded = legacy.copy(ranking = ranking, approvals = boundApprovals, bindingTopics = bindingTopics,
                withdrawn = withdrawn, revokedSources = revoked, revokedIds = revokedIds,
                restoredTerminalTopics = terminals, revokedBindings = revokedBindings)
            check(validCorrections(decoded) && validRevokedBindings(decoded)) { "Invalid revoked binding audit" }
            val tokens = approvals.mapNotNull { it?.confirmationId }
            val linked = approvals.mapNotNull { it?.source }
            check(stream.available() == 0 && tokens.distinct().size == tokens.size && linked.distinct().size == linked.size)
            check(history.none { it in withdrawn } && linked.none { it in revoked } && tokens.none { it in revokedIds })
            if (room) check(tokens.size == history.size)
            decoded
        }
    }
    private fun validCorrections(book: LessonBook) = book.history.indices.all { i ->
        val row = book.history[i]
        !row.kind.correction || valid(row) && validCorrectionApproval(book.projectId, book.approvals.getOrNull(i))
    } && book.withdrawn.all { !it.kind.correction || valid(it) }

    internal fun encode(book: LessonBook, room: Boolean = true): ByteArray {
        check(book.bindingTopics.size + book.history.size <= MAX_RECORDS &&
            book.bindingTopics.all(ProjectMeanings::validBindingTopic)) { "Invalid normalized binding topics" }
        check(validCorrections(book) && validRevokedBindings(book)) { "Invalid approval or revoked binding audit" }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            // Unchanged legacy snapshots must still round-trip byte-for-byte.
            // Room L3 already retained revoked ids; local L4 adds them, and
            // L4/L5 additionally retain explicit Undo terminal restoration.
            // L6/L7 add identity; L8/L9 append immutable revoked approval evidence.
            // Older readers reject these explicit versions, never silently drop audit.
            // L10/L11 allow source-linked order fragments in the existing audit envelope.
            // L12/L13 keep the same layout and add typed style evidence, including tombstones.
            val styles = book.history.any { it.kind == LessonKind.STYLE } || book.withdrawn.any { it.kind == LessonKind.STYLE }
            val orders = styles || book.history.any { it.kind == LessonKind.ORDER } || book.withdrawn.any { it.kind == LessonKind.ORDER }
            val audit = orders || book.revokedBindings.isNotEmpty()
            val identity = audit || book.bindingTopics.isNotEmpty() || book.approvals.any { it?.binding != null }
            val extended = identity || book.restoredTerminalTopics.isNotEmpty() || !room && book.revokedIds.isNotEmpty()
            val format = when {
                styles -> if (room) "L13" else "L12"
                orders -> if (room) "L11" else "L10"
                audit -> if (room) "L9" else "L8"
                identity -> if (room) "L7" else "L6"
                extended -> if (room) "L5" else "L4"
                else -> if (room) "L3" else "L2"
            }
            out.writeUTF(format); out.writeUTF(book.projectId); out.writeUTF(book.version.orEmpty())
            out.writeUTF(book.consent.orEmpty()); out.writeByte(book.history.size)
            fun lesson(item: Lesson) {
                out.writeByte(item.kind.ordinal); out.writeUTF(item.topic); out.writeUTF(item.value)
            }
            fun source(row: LessonSource) {
                out.writeUTF(row.sessionId); out.writeUTF(row.messageId)
            }
            book.history.forEach(::lesson)
            out.writeByte(book.samples.size)
            book.samples.forEach { out.writeByte(services.indexOf(it.tool)); out.writeBoolean(it.success) }
            out.writeUTF(book.ranking.name)
            check(book.approvals.size == book.history.size)
            for (approval in book.approvals) {
                out.writeBoolean(approval != null)
                if (approval == null) continue
                out.writeUTF(UUID.fromString(approval.confirmationId).toString())
                val trace = approval.trace
                out.writeBoolean(trace != null)
                if (trace == null) continue
                out.writeUTF(trace.origin.sessionId); out.writeLong(trace.origin.bindingRevision)
                out.writeBoolean(trace.draft)
                out.writeBoolean(approval.source != null)
                approval.source?.let(::source)
            }
            out.writeShort(book.withdrawn.size); book.withdrawn.forEach(::lesson)
            out.writeShort(book.revokedSources.size); book.revokedSources.forEach(::source)
            if (room || extended) { out.writeShort(book.revokedIds.size); book.revokedIds.forEach(out::writeUTF) }
            if (extended) { out.writeShort(book.restoredTerminalTopics.size); book.restoredTerminalTopics.forEach(out::writeUTF) }
            if (identity) {
                out.writeShort(book.bindingTopics.size); book.bindingTopics.forEach(out::writeUTF)
                book.approvals.forEach { approval ->
                    val binding = approval?.binding
                    out.writeBoolean(binding != null)
                    if (binding != null) {
                        check(binding.valid(book.projectId))
                        out.writeUTF(binding.projectId); out.writeUTF(binding.recordId); out.writeUTF(binding.scope)
                        out.writeUTF(binding.fingerprint); out.writeUTF(binding.correction)
                    }
                }
            }
            if (audit) {
                out.writeShort(book.revokedBindings.size)
                book.revokedBindings.forEach { row ->
                    lesson(row.lesson)
                    val approval = row.approval
                    out.writeUTF(approval.confirmationId)
                    val trace = approval.trace
                    out.writeBoolean(trace != null)
                    if (trace != null) {
                        out.writeUTF(trace.origin.sessionId); out.writeUTF(checkNotNull(trace.origin.projectId))
                        out.writeLong(trace.origin.bindingRevision); out.writeBoolean(trace.draft); out.writeUTF(trace.confirmationId)
                    }
                    out.writeBoolean(approval.source != null); approval.source?.let(::source)
                    val binding = checkNotNull(approval.binding)
                    out.writeUTF(binding.projectId); out.writeUTF(binding.recordId); out.writeUTF(binding.scope)
                    out.writeUTF(binding.fingerprint); out.writeUTF(binding.correction)
                }
            }
            out.writeLong(CRC32().apply { update(bytes.toByteArray()) }.value)
        }
        check(bytes.size() <= MAX_BYTES)
        return bytes.toByteArray()
    }

    /** Audit rows retain their exact original approval and cannot be current again. */
    internal fun validRevokedBindings(book: LessonBook): Boolean {
        if (book.revokedBindings.size + book.history.size > MAX_RECORDS ||
            book.approvals.size != book.history.size) return false
        val ids = mutableSetOf<String>()
        val sources = mutableSetOf<LessonSource>()
        return book.revokedBindings.all { row ->
            val approval = row.approval
            val binding = approval.binding
            val token = runCatching { UUID.fromString(approval.confirmationId) }.getOrNull()
            val trace = approval.trace
            val source = approval.source
            valid(row.lesson) && row.lesson.kind == LessonKind.ALIAS && binding != null &&
                binding.valid(book.projectId) && parse(binding.correction)?.lesson == row.lesson &&
                ProjectMeanings.key(row.lesson.topic) in book.bindingTopics &&
                token?.version() == 4 && token.toString() == approval.confirmationId &&
                ids.add(approval.confirmationId) && approval.confirmationId in book.revokedIds &&
                book.approvals.none { it?.confirmationId == approval.confirmationId } &&
                (trace == null || (trace.origin.projectId == book.projectId &&
                    trace.confirmationId == approval.confirmationId && trace.origin.sessionId.length in 1..128)) &&
                (source == null || (validSource(source) && sources.add(source) && source in book.revokedSources &&
                    book.approvals.none { it?.source == source } &&
                    (trace == null || trace.draft == (source.sessionId != trace.origin.sessionId))))
        }
    }

    private fun save(file: File, book: LessonBook) {
        val bytes = encode(book, room = false)
        val temp = Files.createTempFile(file.toPath().parent, ".lesson-", ".tmp")
        try {
            val data = ByteBuffer.wrap(bytes)
            FileChannel.open(temp, WRITE, NOFOLLOW_LINKS).use { channel ->
                while (data.hasRemaining()) channel.write(data)
                channel.force(true)
            }
            Files.move(temp, file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temp) }
    }
}

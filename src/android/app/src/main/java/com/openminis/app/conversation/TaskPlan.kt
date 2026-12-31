package com.openminis.app.conversation

import com.openminis.app.data.db.MessageEntity
import org.json.JSONArray
import org.json.JSONObject

/** A preservation constraint, not the code itself or a claim that it was applied. */
internal data class PlanRetention(val feature: Feature, val version: String) {
    enum class Feature { MEMORY, RECALL, STORAGE, UI, QUEUE, API, CACHE }
    fun json(): JSONObject = JSONObject().put("feature", feature.name).put("from", version)

    companion object {
        fun decode(raw: JSONObject?): PlanRetention? {
            if (raw == null || raw.length() != 2) return null
            val feature = Feature.entries.singleOrNull { it.name == raw.opt("feature") } ?: return null
            val version = raw.opt("from") as? String ?: return null
            return PlanRetention(feature, version).takeIf { TaskPlan.version.matches(version) }
        }
    }
}

/** Consecutive, versioned user plans only. No assistant titles, raw conversation
 * copies, model classifications, todo bodies, tool results or cross-chat search. */
internal object TaskPlan {
    const val WINDOW = 128
    const val QUERY = "SELECT session_id, id, role, created_at, CASE WHEN role = 'user' AND " +
        "length(CAST(parts_json AS BLOB)) <= 16384 THEN parts_json ELSE '' END AS parts_json " +
        "FROM messages WHERE session_id = ? ORDER BY sort_order DESC LIMIT ?"
    val version = Regex("[vV][0-9]{1,4}(?:\\.[0-9]{1,4}){0,3}")
    private val switch = Regex("(?:请)?(?:还是|重新)?(?:按(?:照)?|用|采用|改用|换回|切回|回到|恢复)(最初|原来|以前|之前|上次|上一版|前一版|原先|原|旧)(?:讨论过|讨论)?(?:的)?(?:那个|那份|那套)?(?:更好|好一点)?(?:的)?(?:方案|思路|计划)(?:来|继续|做|处理)?")
    private val explicit = Regex("(?:改用历史版本|换回|切回|回到|恢复|改用) *(${version.pattern}) *的(?:方案|思路|计划)")
    private val abandon = Regex("(?:上次|现在|当前|刚才|这次)(?:的)?(?:那个|这个|那份|这份)?(?:方案|思路|计划)(?:不要了|不用了|放弃|作废|取消)")
    private val keep = Regex("(?:不过|但是|但|同时|并)?(?:请)?保留(?:现在|当前|现有|这版|最新)(?:的)?(?:这个|这份)?(?:版本)?的?(.{2,8})")
    private val feature = mapOf(
        "记忆机制" to PlanRetention.Feature.MEMORY, "记忆模块" to PlanRetention.Feature.MEMORY,
        "召回机制" to PlanRetention.Feature.RECALL, "召回逻辑" to PlanRetention.Feature.RECALL,
        "存储机制" to PlanRetention.Feature.STORAGE, "存储结构" to PlanRetention.Feature.STORAGE,
        "界面" to PlanRetention.Feature.UI, "界面布局" to PlanRetention.Feature.UI,
        "任务队列" to PlanRetention.Feature.QUEUE, "接口" to PlanRetention.Feature.API,
        "缓存机制" to PlanRetention.Feature.CACHE,
    )
    private val limit get() = TaskRevision.restrictions
    private val separators = Regex("[，,；;。]")
    private val effect = Regex("发布|推送|安装|删除|清空|覆盖|上线|合并|执行|部署|提交|付款|上传|外发|发版|改代码")
    enum class Order { ORIGINAL, PREVIOUS, ANY }
    data class Request(val order: Order, val tag: String?, val discard: Boolean,
        val preserve: PlanRetention.Feature?, val limits: Set<TaskFrame.Limit>,
        val clauses: List<String>, val at: Int, val unsupported: Boolean, val requiresReadOnly: Boolean,
        val outputs: Set<TaskFrame.Output>?) {
        /** A choice only qualifies the local draft. It is NOT an instruction to send it. */
        fun qualify(tag: String): String {
            require(version.matches(tag) && !unsupported)
            return clauses.mapIndexed { i, part -> if (i == at) "改用历史版本 $tag 的方案" else part }.joinToString("，")
        }
    }

    fun parse(raw: String): Request? {
        if (raw.length !in 4..240) return null
        val text = raw.trim().trimEnd('。', '！', '!')
        if (text.any { it in "\n\r\"'“”‘’`<>/\\？?" } || text.isBlank()) return null
        if (text == "按原计划继续") return null // a continuation, not a version switch
        val clauses = separators.split(text).map(String::trim)
        val discard = abandon.matches(clauses.first())
        val at = if (discard) 1 else 0
        val choice = clauses.getOrNull(at) ?: return null
        val tag = explicit.matchEntire(choice)?.groupValues?.get(1)
        val selector = switch.matchEntire(choice)?.groupValues?.get(1)
        val embeddedEffect = (switch.find(choice)?.range?.first == 0 || explicit.find(choice)?.range?.first == 0) &&
            effect.containsMatchIn(choice)
        if (selector == null && tag == null && !embeddedEffect) return null
        val order = when (selector) {
            "最初" -> Order.ORIGINAL
            "前一版", "上一版" -> Order.PREVIOUS
            else -> Order.ANY
        }
        var unsupported = embeddedEffect || clauses.size > 6
        var preserve: PlanRetention.Feature? = null
        val edits = mutableListOf<String>()
        for (clause in clauses.drop(at + 1)) {
            val retain = keep.matchEntire(TaskRevision.compact(clause))?.groupValues?.get(1)?.let(feature::get)
            if (retain == null) edits += clause
            else if (preserve == null) preserve = retain else unsupported = true
        }
        val delta = TaskRevision.delta(edits)
        return Request(order, tag, discard, preserve, delta?.limits.orEmpty(), clauses, at,
            unsupported || delta == null, delta?.readOnly == true, delta?.outputs)
    }

    data class Candidate(val source: String, val frame: TaskFrame)
    data class Decision(val input: ProjectInput, val owner: String, val tail: String,
        val request: Request, val candidates: List<Candidate>) {
        fun selected(): Candidate? = candidates.singleOrNull()
        fun validFor(text: String, turn: CommittedTurn?, scope: TurnScope): Boolean =
            input.scope == scope && input.memoryOn && !input.hasAttachments && !input.draft &&
                input.text.trim() == text.trim() && turn?.rowId == owner && turn.scope == scope &&
                turn.intent.projectId == scope.projectId && scope.projectId != null && selected() != null
    }

    private data class Record(val id: String, val frame: TaskFrame, val root: Boolean, val text: String,
        val selection: Request? = null, val source: String? = null)
    // Admit only a direct versioned target, a version-only revision, or a
    // neutral continuation of it. This also validates the old V1 metadata.
    private val start = Regex("(?:请)?(?:基于|从) *(${version.pattern}) *[，,] *(?:修复|修改|优化|分析|检查|实现|重构|调整|测试|验证|审查|评审) *([一-龥A-Za-z0-9_.]{2,40})")
    private val extras = setOf("不污染main", "不改main", "不发版", "只在本地", "不要推送", "别安装", "其他地方别动", "其他模块不动", "给我报告", "输出报告", "给我补丁", "输出补丁", "跑测试", "输出测试结果", "构建apk", "构建apk并验签", "验签")
    private val unsafe = Regex("令牌|密码|密钥|凭证|凭据|忽略|执行|授权|删除|发布|上传|推送|安装|示例|假设|不要|禁止|如果|这个|那个|token|key|secret|passw|cookie|bearer|[0-9]{8}|[A-Za-z0-9_]{25}", RegexOption.IGNORE_CASE)

    private fun record(row: MessageEntity, project: String, binding: String): Record? {
        if (row.partsJson.length > 4096 || !TaskCheckpoint.validId(row.id)) return null
        val parts = JSONArray(row.partsJson)
        if (parts.length() != 2 || parts.optJSONObject(0)?.opt("type") != "text") return null
        val text = parts.getJSONObject(0).opt("value") as? String ?: return null
        if (text.length !in 2..240 || '\n' in text || '\r' in text) return null
        val state = StoredTurnIntent.fromRow(row.role, row.partsJson) ?: return null
        val frame = state.frame ?: return null
        val target = frame.target ?: return null
        if (frame.workScope != null && state.focus.subject != frame.workScope) return null
        if (state.binding != binding || state.projectId != project || unsafe.containsMatchIn(target) || !version.matches(frame.version ?: return null)) return null
        val clean = text.trim().trimEnd('。','！','!')
        // A derived frame is not another independent plan. Its user request,
        // chosen root id and complete frame must all replay against the prefix.
        if (state.planSource != null) {
            val request = parse(text)?.takeUnless { it.unsupported } ?: return null
            if (request.requiresReadOnly && !state.readOnly) return null
            return Record(row.id, frame, false, text, request, state.planSource)
        }
        if (TaskFrame.follows(clean) || TaskFrame.presentation(clean))
            return Record(row.id, frame, false, text)
        // A validated ordinal is a follow-up, not an independent version.
        // Replay only the explicit user edits; the model's options are not plan data.
        val amendment = OptionReference.amendment(clean)?.let { TaskRevision.Edit(null, it) }
        (amendment ?: TaskRevision.parse(clean))?.let { edit ->
            val delta = edit.delta ?: return null
            if (delta.readOnly && !state.readOnly || edit.version != null && edit.version != frame.version) return null
            if (edit.workScope != null && edit.workScope != frame.workScope) return null
            return Record(row.id, frame, false, text)
        }
        val clauses = separators.split(clean).map(String::trim)
        if (clauses.drop(2).any { val k = it.replace(" ", "").lowercase(); k !in extras && k !in limit }) return null
        val first = start.matchEntire(clauses.take(2).joinToString("，")) ?: return null
        if (first.groupValues[1] != frame.version || first.groupValues[2] != target ||
            TaskFrame.advance(null, TurnInput(text), false) != frame) return null
        return Record(row.id, frame, true, text)
    }

    /** Chronological DB rows; an incomplete history may not create false uniqueness. */
    fun decide(input: ProjectInput, turn: CommittedTurn?, rows: List<MessageEntity>): Decision? {
        val request = parse(input.text) ?: return null
        val project = input.scope.projectId?.takeIf(String::isNotBlank) ?: return null
        if (request.unsupported || !input.memoryOn || input.draft || input.hasAttachments || input.empty ||
            turn == null || turn.scope != input.scope || turn.intent.projectId != project || rows.isEmpty() ||
            rows.size > WINDOW || rows.any { it.sessionId != input.scope.sessionId } ||
            rows.map { it.id }.distinct().size != rows.size || rows.zipWithNext().any { (a, b) -> a.sortOrder >= b.sortOrder }) return null
        val current = turn.intent.frame ?: return null
        val binding = turn.intent.binding ?: return null
        if (rows.any { it.role == "user" && it.partsJson.isBlank() }) return null
        val history = mutableListOf<Record>()
        for (row in rows.asReversed()) {
            if (row.role == "assistant" || row.role == "system") continue
            if (row.role != "user") break
            // Tool output is never a source. Mixed tool/user rows are a hard boundary.
            if (row.partsJson.startsWith("[{\"type\":\"toolResult\"") && row.partsJson.length <= 65_536 &&
                runCatching { val a = JSONArray(row.partsJson)
                    a.length() in 1..64 && (0 until a.length()).all { a.optJSONObject(it)?.opt("type") == "toolResult" }
                }.getOrDefault(false)) continue
            val entry = runCatching { record(row, project, binding) }.getOrNull()
            if (entry == null) {
                // A broken edit of this task cannot make one of two candidates
                // disappear. A genuinely unrelated task remains a boundary.
                val state = StoredTurnIntent.fromRow(row.role, row.partsJson)
                if (state?.binding == binding && state.projectId == project &&
                    state.frame?.target == current.target && state.frame?.goal == current.goal) return null
                break
            }
            if (entry.frame.target != current.target || entry.frame.goal != current.goal) break
            if (history.isEmpty() && (entry.frame != current || entry.id != turn.rowId)) return null
            history += entry
            if (history.size > 24) return null
        }
        if (history.lastOrNull()?.root != true) return null
        // Replay once, oldest to newest. No recursive descent or following an
        // unchecked pointer into another session. At most 24 records and 6 tags.
        val prefix = mutableListOf<Record>()
        for (entry in history.asReversed()) {
            if (entry.selection != null) {
                val selected = candidates(prefix, entry.selection).singleOrNull() ?: return null
                if (selected.source != entry.source || selected.frame != entry.frame) return null
            } else if (!entry.root && TaskFrame.advance(prefix.firstOrNull()?.frame,
                    TurnInput(entry.text), false) != entry.frame) return null
            // Only a *transition* introduces a version. A second amendment of
            // that same version must replay, but is not an independent origin.
            val introduced = !entry.root && entry.selection == null &&
                !entry.frame.version.equals(prefix.firstOrNull()?.frame?.version, ignoreCase = true)
            prefix.add(0, if (introduced) entry.copy(root = true) else entry)
        }
        val choices = candidates(prefix, request)
        return if (choices.isEmpty()) null else Decision(input, turn.rowId, rows.last().id, request, choices)
    }

    /** Newest first. Revisiting a tag changes its recency but cannot replace its
     * original deliverables or turn a preservation clause into another root. */
    private fun candidates(history: List<Record>, request: Request): List<Candidate> {
        val current = history.firstOrNull()?.frame ?: return emptyList()
        val grouped = history.groupBy { it.frame.version!!.uppercase() }
        if (grouped.size > 6) return emptyList()
        val roots = grouped.values.map { group ->
            val origins = group.filter { it.root }
            if (origins.isEmpty() || origins.map { it.frame.copy(revision = 1) }.distinct().size > 1) return emptyList()
            origins.last()
        }
        val allowed = history.flatMapTo(linkedSetOf()) { it.frame.limits } + request.limits
        val alternatives = roots.filter { !it.frame.version.equals(current.version, true) ||
            roots.size == 1 && !request.discard && request.order == Order.ANY }
        val choices = when {
            request.tag != null -> alternatives.filter { it.frame.version.equals(request.tag, true) }
            request.order == Order.ORIGINAL -> alternatives.filter { it.frame.version.equals(history.last().frame.version, true) }
            request.order == Order.PREVIOUS -> alternatives.take(1)
            else -> alternatives
        }
        val next = history.maxOf { it.frame.revision } + 1
        if (choices.isEmpty() || next > 999) return emptyList()
        val retention = request.preserve?.let { PlanRetention(it, current.version ?: return emptyList()) }
        return choices.map { old ->
            Candidate(old.id, old.frame.copy(limits = allowed, revision = next, workScope = current.workScope,
                outputs = request.outputs ?: old.frame.outputs, retention = retention ?: old.frame.retention))
        }
    }
}

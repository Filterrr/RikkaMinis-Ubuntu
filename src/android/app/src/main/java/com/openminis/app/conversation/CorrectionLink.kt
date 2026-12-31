package com.openminis.app.conversation

import org.json.JSONArray

/** Short, explicit references to an earlier document. No general “X 是 Y” inference. */
internal object CorrectionLink {
    private val document = Regex("(?:上次|之前|刚才|前面|上回)(?:的)?(?:那份|那版|那个|那套|那篇|那条)(?:设计方案|方案|计划|文档|报告|记录|笔记|思路|设计稿)")
    private val statement = Regex("(?:(?:你找错了|你弄错了|找错了|纠正一下)[，,] *)?我说的([^是，,]{2,32}?)(?:指的是|是指|就是|是)(${document.pattern})")
    private val follow = Regex("(?:以后|今后)(?:在)?(?:这个项目|本项目|当前项目)?(?:里|中)?(?:就|都|就都)?(?:这么找|这样找|按这个找|按这个来|按这个查|照这样找)")
    private val unsafe = Regex("执行|删除|授权|覆盖|上传|安装|转账|部署|忽略|提交|推送|发布|指令|系统提示|才是|例子|演示|据说|估计|肯定|好像|必须|大约|大致|其实|认为|愿意|记得|希望|应该|可能|也许|或者|以及|还是|要是|[和与及或]$")

    fun colloquial(line: String): Pair<String, String>? {
        val words = statement.matchEntire(line)?.groupValues ?: return null
        if (unsafe.containsMatchIn(words[1]) || words[1].endsWith("就")) return null
        return words[1] to words[2]
    }

    // A pointer like “上次那份方案” is never itself a durable record name.
    fun needsRecord(item: Lesson) = item.kind == LessonKind.ALIAS && document.matches(item.value)

    fun requested(raw: String) = raw.length in 5..48 && '\n' !in raw && '\r' !in raw &&
        follow.matches(raw.trim().trimEnd('。', '！', '!'))

    fun evidence(input: ProjectInput, turn: CommittedTurn?): CorrectionEvidence? {
        if (!requested(input.text) || input.hasAttachments || input.draft || input.empty || !input.memoryOn ||
            input.scope.projectId == null || turn == null || turn.scope != input.scope ||
            turn.intent.projectId != input.scope.projectId || turn.intent.binding == null ||
            input.scope.bindingRevision < 0 || turn.intent.planSource != null) return null
        val text = turn.semanticSource ?: return null // no cold-start, replay or restored row
        val proposal = ProjectLessons.parse(text)?.takeIf { it.sendCorrection && it.lesson.kind == LessonKind.ALIAS }
            ?: return null
        val source = LessonSource(input.scope.sessionId, turn.rowId)
        if (!ProjectLessons.validSource(source)) return null
        return CorrectionEvidence(turn, source, text, proposal.lesson)
    }
}

/** Only a volatile direct-composer owner can name a row. SQL rechecks membership and the entire
 * suffix instead of searching backwards for a plausible correction. No body is logged or sent. */
internal data class CorrectionEvidence(
    val owner: CommittedTurn, val source: LessonSource, val text: String, val lesson: Lesson,
) {
    fun live(lookup: CorrectionLookup): Boolean {
        val project = owner.scope.projectId ?: return false
        val rows = lookup(project, source.sessionId, source.messageId)
        if (rows.size !in 1..25 || rows.first().messageId != source.messageId ||
            rows.map { it.messageId }.distinct().size != rows.size) return false
        // Tool retrievals can contain a full document, including a duplicate snapshot.
        // Validate each bounded envelope, never accept a clipped or unparsed user row.
        var remaining = 1_048_576
        for ((i, row) in rows.withIndex()) {
            if (row.sessionId != source.sessionId || row.epoch == StoredTurnIntent.INITIAL ||
                (row.epoch ?: StoredTurnIntent.INITIAL) != owner.intent.binding) return false
            if (i > 0 && row.role == "assistant") continue
            val max = if (i == 0) 16_384 else 196_608
            if (row.role != "user" || row.partsJson.length !in 1..max) return false
            remaining -= row.partsJson.length
            if (remaining < 0) return false
            val parts = runCatching { JSONArray(row.partsJson) }.getOrNull() ?: return false
            if (i > 0) {
                if (parts.length() !in 1..128 || (0 until parts.length()).any {
                        parts.optJSONObject(it)?.opt("type") != "toolResult" }) return false
                continue
            }
            val first = parts.optJSONObject(0) ?: return false
            if (parts.length() != 2 || first.length() != 2 || first.opt("type") != "text" ||
                first.opt("value") != text || StoredTurnIntent.fromRow(row.role, row.partsJson) != owner.intent) return false
        }
        return true
    }
}

internal typealias CorrectionLookup = (project: String, session: String, owner: String) -> List<CorrectionRow>

data class CorrectionRow(val messageId: String, val sessionId: String, val role: String, val partsJson: String, val epoch: String?) {
    companion object {
        // Include invalid, edited and synthetic user rows as barriers. Never load assistant prose.
        const val QUERY = "SELECT m.id AS messageId, m.session_id AS sessionId, m.role AS role, " +
            "CASE WHEN m.role = 'user' AND m.updated_at IS NULL AND m.error_info IS NULL AND " +
            "length(CAST(m.parts_json AS BLOB)) BETWEEN 1 AND " +
            "(CASE WHEN m.id = :owner THEN 16384 ELSE 196608 END) THEN m.parts_json ELSE '' END AS partsJson, " +
            "s.binding_epoch AS epoch FROM messages m JOIN sessions s ON m.session_id = s.id " +
            "JOIN projects p ON p.id = s.project_id WHERE p.id = :project AND p.archived_at IS NULL " +
            "AND p.memory_enabled = 1 AND s.memory_enabled = 1 AND s.parent_session_id IS NULL AND s.id = :session " +
            "AND m.sort_order >= (SELECT sort_order FROM messages WHERE session_id = :session AND id = :owner) " +
            "ORDER BY m.sort_order LIMIT 26"
    }
}

/** Checked under the lesson lock immediately before the record sidecar and approval write. */
internal class CorrectionCommit(
    val input: ProjectInput, val evidence: CorrectionEvidence, private val owner: (ProjectInput) -> CommittedTurn?,
    private val lookup: CorrectionLookup,
) {
    fun valid(book: LessonBook, approval: LessonApproval, item: Lesson): Boolean {
        val source = evidence.source
        val binding = approval.binding ?: return false
        return input.scope.projectId == book.projectId && approval.source == source &&
            approval.trace == LessonTrace(input.scope, false, approval.confirmationId) &&
            binding.correction == evidence.text && evidence.lesson == item && book.state(source) == null &&
            CorrectionLink.evidence(input, evidence.owner) == evidence && owner(input) === evidence.owner &&
            evidence.live(lookup) && owner(input) === evidence.owner
    }
}

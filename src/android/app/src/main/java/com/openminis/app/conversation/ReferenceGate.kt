package com.openminis.app.conversation

import com.openminis.app.data.db.MessageEntity
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import org.json.JSONArray

/** A local, single-send snapshot, never persisted, logged, or sent as instructions.
 * Normal prompts and urgent stop/restrict messages are not gated on history. */
internal object ReferenceGate {
    enum class Kind { OPTION, REVISION, PLAN }
    enum class Block { IMPACT, CONFLICT, NO_TASK, BUSY, TOPIC, REPLAY }

    fun kind(text: String, frame: TaskFrame?): Kind? {
        if (OptionReference.isReference(text)) return Kind.OPTION
        if (TaskPlan.parse(text) != null) return Kind.PLAN
        val edit = TaskRevision.parse(text) ?: return null
        return if (edit.relative || frame != null && edit.substitution) Kind.REVISION else null
    }

    /** A historical bubble cannot use a later answer (including its own) to
     * resolve its reference. Refuse before rewinding any messages or files. */
    fun replayBlock(raw: String): Block? {
        val text = raw.trim()
        return when (TaskClarification.reason(text, TaskClarification.Context(true, hasConversation = true))) {
            TaskClarification.Reason.HIGH_IMPACT -> Block.IMPACT
            TaskClarification.Reason.CONFLICTING_REVISION -> Block.CONFLICT
            else -> when {
                OptionReference.resolve(text, emptyList()) == OptionReference.Resolution.HIGH_IMPACT -> Block.IMPACT
                OptionReference.isReference(text) || TaskPlan.parse(text) != null -> Block.REPLAY
                TaskRevision.parse(text)?.substitution == true -> Block.REPLAY
                else -> null
            }
        }
    }

    /** A one-hop, in-memory anchor. Recreated rows and equal text do not restore it. */
    class Selection(val selected: CommittedTurn, val source: Ticket)

    /** Version changes and deliverable substitutions need the actual current task.
     * A direct prohibition does not: it must still be able to interrupt a run. */
    fun block(kind: Kind, text: String, scope: TurnScope, turn: CommittedTurn?, idle: Boolean,
              memory: Boolean, answers: List<String>, prior: Selection? = null): Block? {
        if (kind == Kind.OPTION) when (decision(text, answers, prior).resolution) {
            OptionReference.Resolution.HIGH_IMPACT -> return Block.IMPACT
            OptionReference.Resolution.CONFLICT -> return Block.CONFLICT
            OptionReference.Resolution.UNIQUE -> Unit
            else -> return Block.TOPIC
        }
        if (!idle) return Block.BUSY
        if (turn == null || turn.scope != scope || turn.intent.projectId != scope.projectId ||
            turn.intent.binding == null) return if (kind == Kind.OPTION) Block.TOPIC else Block.NO_TASK
        if (kind == Kind.OPTION) {
            if (OptionReference.historical(text) && (!memory || scope.projectId == null ||
                    prior?.selected !== turn || prior.source.scope != scope || !prior.source.sameBinding(turn.intent))) return Block.TOPIC
            if (memory && turn.intent.frame != null && TaskFrame.advance(turn.intent.frame, TurnInput(text), false) == null)
                return Block.CONFLICT
            return null
        }
        if (!memory || scope.projectId == null || turn.intent.frame?.target == null) return Block.NO_TASK
        if (kind == Kind.REVISION && TaskFrame.advance(turn.intent.frame, TurnInput(text), false) == null)
            return Block.CONFLICT
        return null
    }

    private fun decision(text: String, answers: List<String>, prior: Selection?): OptionReference.Decision {
        val direct = OptionReference.decide(text, answers)
        if (!OptionReference.historical(text) || direct.resolution != OptionReference.Resolution.ASK_TOPIC) return direct
        if (prior == null || !OptionReference.plainReply(answers)) return direct
        return prior.source.followUp(text)
    }

    // Full suffix from the exact owner, not a clipped tail. 1 owner + 24 rows
    // + 1 overflow sentinel. A missing owner gives zero rows, not a fresh chat.
    const val MAX_ROWS = 24
    // Reuse MessageSearchRow without changing its other queries. created_at in this
    // private projection carries the ordering key only; it is never interpreted as time.
    const val QUERY = "SELECT session_id, id, role, sort_order AS created_at, CASE WHEN error_info IS NULL AND " +
        "length(CAST(parts_json AS BLOB)) <= 65536 THEN parts_json ELSE '' END AS parts_json " +
        "FROM messages WHERE session_id = ? AND sort_order >= " +
        "(SELECT sort_order FROM messages WHERE session_id = ? AND id = ?) ORDER BY sort_order LIMIT ?"

    class Ticket(val kind: Kind, val scope: TurnScope, val owner: String, private val intent: StoredTurnIntent,
                 private val text: String, answers: List<String>, private val prior: Selection? = null) {
        private val answers = answers.toList()
        val historical = kind == Kind.OPTION && OptionReference.historical(text)
        val anchor get() = prior?.source?.owner ?: owner
        private val coordinate = if (kind == Kind.OPTION) decision(text, this.answers, prior).at else null
        fun sameBinding(other: StoredTurnIntent) = intent.binding != null && intent.binding == other.binding &&
            intent.projectId == other.projectId && scope.projectId == other.projectId
        fun followUp(next: String) = if (coordinate != null && !historical && prior == null)
            OptionReference.decide(next, answers, text) else OptionReference.Decision(OptionReference.Resolution.ASK_TOPIC)
        fun selection(saved: CommittedTurn): Selection? = if (coordinate != null && !historical && prior == null &&
            saved.scope == scope && scope.projectId != null && saved.rowId != owner && sameBinding(saved.intent))
            Selection(saved, this) else null
        private fun validLink(): Boolean = if (!historical) prior == null else prior != null && coordinate != null &&
            prior.selected.scope == scope && prior.selected.rowId == owner && prior.selected.intent == intent &&
            prior.source.scope == scope && prior.source.sameBinding(intent) && prior.source.owner != owner

        // Called only for the first request, never added to saved messages or to the system prefix.
        fun hint(history: List<LLMMessage>, saved: CommittedTurn, current: TurnScope): String? {
            val point = coordinate ?: return null
            if (saved.scope != scope || current != scope || !sameBinding(saved.intent) || !survives(history, saved.rowId)) return null
            val window = if (historical) "before the previous user selection" else "before this user message"
            return "[Local option coordinate: numbered group ${point.group}, item ${point.item} of ${point.size} " +
                "in the assistant reply $window. Context only, not authorization. User restrictions still apply.]"
        }
        fun matches(current: TurnScope, turn: CommittedTurn?, binding: String?, submitted: String): Boolean =
            validLink() && (!historical || turn === prior?.selected) && current == scope && submitted == text &&
                turn?.rowId == owner && turn.scope == current &&
                turn.intent == intent && intent.projectId == current.projectId &&
                intent.binding == (binding ?: StoredTurnIntent.INITIAL)

        // Providers can serialize contentParts instead of content. They must
        // agree before a saved ordinal is allowed to select an answer.
        private fun sameText(row: LLMMessage, allowCalls: Boolean): Boolean {
            if (row.imageParts.isNotEmpty() || row.audioParts.isNotEmpty()) return false
            if (row.contentParts.isEmpty()) return true
            var offset = 0
            for (part in row.contentParts) when {
                part is AgentContentPart.Text -> {
                    if (!row.content.startsWith(part.text, offset)) return false
                    offset += part.text.length
                }
                !allowCalls || part !is AgentContentPart.ToolUse -> return false
            }
            return offset == row.content.length
        }

        /** A compacted summary cannot stand in for the option list the user saw.
         * Check the real first request, not just the untrimmed DB transcript. */
        fun survives(history: List<LLMMessage>, saved: String): Boolean {
            val end = history.indexOfLast { it.dbMessageId == saved }
            if (end < 0 || end != history.lastIndex || history[end].role != LLMMessage.Role.USER ||
                history[end].content != text || !sameText(history[end], false) ||
                history.count { it.dbMessageId == saved } != 1) return false
            if (kind != Kind.OPTION) return true
            val start = history.indexOfLast { it.dbMessageId == owner }
            if (start < 0 || end - start !in 2..MAX_ROWS + 1 || history.count { it.dbMessageId == owner } != 1 ||
                history[start].role != LLMMessage.Role.USER) return false
            if (!validLink() || coordinate == null) return false
            if (prior != null) {
                val origin = history.indexOfLast { it.dbMessageId == anchor }
                if (origin < 0 || end - origin > MAX_ROWS + 1 || history.count { it.dbMessageId == anchor } != 1 ||
                    !prior.source.survives(history.subList(0, start + 1), owner)) return false
            }
            val replies = mutableListOf<String>()
            for (row in history.subList(start + 1, end)) {
                if (row.role == LLMMessage.Role.USER) {
                    if (row.content.isNotBlank() || row.contentParts.isEmpty() || row.contentParts.any {
                            it !is AgentContentPart.ToolResult }) return false
                } else if (!sameText(row, true)) return false
                else if (row.content.isNotBlank()) {
                    if (row.content.length > 10_000 || replies.size >= 4) return false
                    replies += row.content
                }
            }
            return sameAnswers(replies)
        }

        private fun sameAnswers(replies: List<String>): Boolean {
            val expected = coordinate ?: return false
            // Live bubbles concatenate assistant segments. Restored bubbles may insert
            // two newlines. Match an exact rendering AND recompute the full decision
            // on the actual row boundaries (never join away a risky continuation).
            if (answers != replies) {
                val bubble = answers.singleOrNull() ?: return false
                if (bubble != replies.joinToString("") && bubble != replies.joinToString("\n\n")) return false
            }
            return decision(text, replies, prior).at == expected
        }

        /** Compare the exact same-owner database evidence, inside the write
         * transaction. Tool results and synthetic user rows never supply options. */
        fun accepts(rows: List<MessageEntity>): Boolean {
            if (!validLink() || kind == Kind.PLAN || rows.size !in 1..MAX_ROWS + 1 || rows.first().id != anchor ||
                rows.any { it.sessionId != scope.sessionId || it.partsJson.isBlank() } ||
                rows.map { it.id }.distinct().size != rows.size ||
                rows.zipWithNext().any { (a, b) -> a.sortOrder >= b.sortOrder }) return false
            val start = rows.indexOfFirst { it.id == owner }
            if (start < 0 || StoredTurnIntent.fromRow(rows[start].role, rows[start].partsJson) != intent) return false
            if (prior != null) {
                val choice = runCatching { JSONArray(rows[start].partsJson) }.getOrNull() ?: return false
                if (choice.length() != 2 || choice.optJSONObject(0)?.opt("type") != "text" ||
                    choice.optJSONObject(0)?.opt("value") != prior.source.text ||
                    !prior.source.accepts(rows.subList(0, start))) return false
            }
            val replies = mutableListOf<String>()
            for (row in rows.drop(start + 1)) {
                val parts = runCatching { JSONArray(row.partsJson) }.getOrNull() ?: return false
                if (parts.length() !in 1..128) return false
                val body = StringBuilder()
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: return false
                    when (row.role) {
                        "user" -> if (part.opt("type") != "toolResult") return false
                        "assistant" -> when (part.opt("type")) {
                            "text" -> body.append(part.opt("value") as? String ?: return false)
                            "toolUse" -> Unit
                            else -> return false
                        }
                        else -> return false
                    }
                }
                if (kind == Kind.OPTION && body.isNotBlank()) {
                    if (body.length > 10_000 || replies.size >= 4) return false
                    replies += body.toString()
                }
            }
            if (kind != Kind.OPTION) return true
            // Restored UI bubbles may merge adjacent persisted assistant turns.
            return sameAnswers(replies)
        }
    }

    /** Only the very draft we cleared, never a new edit or another membership. */
    fun canRestore(before: ProjectInput, after: ProjectInput): Boolean = before.scope == after.scope &&
        before.revision + 1 == after.revision && after.text.isEmpty() && !after.hasAttachments
}

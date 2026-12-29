package com.openminis.app.conversation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One explicit, volatile observation per chat. No message text, file I/O or learning writes.
 * A ticket is passed only along the original send path, never to another run or queued turn. */
internal class ProjectTrial(private val now: () -> Long) {
    enum class Stage { ARMED, RUNNING, READY }
    enum class Outcome { ANSWER, CORRECTION, QUESTION, UNANSWERED }
    class Ticket
    data class View(
        val ticket: Ticket, val scope: TurnScope, val pair: Int, val policy: RankingPolicy,
        val ambiguous: Boolean, val hasTarget: Boolean, val stage: Stage = Stage.ARMED,
        val asked: Boolean = false, val hit: Boolean = false, val firstMs: Long? = null,
    )

    private val current = MutableStateFlow<View?>(null)
    val state = current.asStateFlow()
    private var created = 0L
    private var started = 0L
    private var revision = 0L
    private var marker = ""
    private var row: String? = null
    private var requested = false
    private var first: Long? = null

    @Synchronized fun clear(ticket: Ticket? = null) {
        if (ticket != null && current.value?.ticket !== ticket) return
        current.value = null
        marker = ""
        row = null
        first = null
        requested = false
    }

    private fun live(): View? {
        val view = current.value ?: return null
        if (now() - created in 0L..1_800_000L) return view
        clear()
        return null
    }

    @Synchronized fun arm(scope: TurnScope, pair: Int, policy: RankingPolicy, ambiguous: Boolean, target: String): Boolean {
        if (live() != null || scope.projectId.isNullOrBlank() || pair !in 1..999999 || policy == RankingPolicy.SHADOW ||
            target.isNotEmpty() && !TARGET.matches(target)) return false
        created = now()
        marker = target
        current.value = View(Ticket(), scope, pair, policy, ambiguous, target.isNotEmpty())
        return true
    }

    @Synchronized fun submit(scope: TurnScope, submittedAt: Long?, queue: Long): Ticket? {
        val v = live() ?: return null
        if (submittedAt == null || v.stage != Stage.ARMED || scope != v.scope || submittedAt !in created..now()) {
            clear()
            return null
        }
        started = submittedAt
        revision = queue
        current.value = v.copy(stage = Stage.RUNNING)
        return v.ticket
    }

    /** Only a confirmed promotion by this VM is allowed to change the session ID. */
    @Synchronized fun bind(ticket: Ticket, from: TurnScope, to: TurnScope, draft: Boolean, messageId: String) {
        val v = live()?.takeIf { it.ticket === ticket && it.stage == Stage.RUNNING } ?: return
        if (row != null || messageId.isBlank() || from != v.scope || to.sessionId.isBlank() ||
            to != from && (!draft || from.copy(sessionId = to.sessionId) != to)) return clear()
        row = messageId
        current.value = v.copy(scope = to)
    }

    @Synchronized fun request(ticket: Ticket, scope: TurnScope, messageId: String?, queue: Long,
                              policy: RankingPolicy?, recall: String?) {
        val v = live()?.takeIf { it.ticket === ticket && it.stage == Stage.RUNNING } ?: return
        if (scope != v.scope || row == null || row != messageId || queue != revision || policy != v.policy) return clear()
        requested = true
        // The operator plants a unique synthetic marker in a test log before the run.
        // Only check the automatic daily fragment, never the model's own answer or user prompt.
        if (!v.hit && v.hasTarget && recall != null && recall.lineSequence().drop(2).any { line ->
                !LABEL.matches(line) && WORD.findAll(line).any { it.value == marker }
            }) current.value = v.copy(hit = true)
    }

    @Synchronized fun question(ticket: Ticket) {
        val v = live()?.takeIf { requested && it.ticket === ticket && it.stage == Stage.RUNNING } ?: return
        current.value = v.copy(asked = true)
    }

    /** Called after retries have discarded unusable provider attempts. */
    @Synchronized fun acceptedBody(ticket: Ticket, at: Long) {
        val v = live() ?: return
        if (v.ticket === ticket && v.stage == Stage.RUNNING && requested && first == null && at in started..now()) {
            first = at - started
        }
    }

    @Synchronized fun finish(ticket: Ticket, scope: TurnScope, queue: Long, cleanAnswer: Boolean) {
        val v = live()?.takeIf { it.ticket === ticket && it.stage == Stage.RUNNING } ?: return
        if (!requested || scope != v.scope || revision != queue) return clear()
        current.value = v.copy(stage = Stage.READY, firstMs = first?.takeIf { cleanAnswer && !v.asked })
        marker = ""
        row = null
        first = null
    }

    @Synchronized fun csv(ticket: Ticket, scope: TurnScope, result: Outcome): String? {
        val v = live()?.takeIf { it.ticket === ticket && it.stage == Stage.READY && it.scope == scope } ?: return null
        val answered = result == Outcome.ANSWER || result == Outcome.CORRECTION
        val asked = result == Outcome.QUESTION
        if (v.asked && !asked || answered && v.firstMs == null) return null
        fun bit(value: Boolean) = if (value) "1" else "0"
        val arm = if (v.policy == RankingPolicy.BASELINE) "baseline" else "feedback"
        return listOf(v.pair.toString(), arm, bit(v.ambiguous), bit(asked), bit(answered),
            bit(result == Outcome.CORRECTION), bit(v.hasTarget), bit(v.hit),
            if (answered) v.firstMs.toString() else "").joinToString(",")
    }

    companion object {
        private val WORD = Regex("[A-Za-z0-9_]+")
        private val LABEL = Regex("""\[[^\n]+\.md(?: — [^\n]+)?\]""")
        val TARGET = Regex("[A-Z][A-Z0-9_]{3,23}")
    }
}

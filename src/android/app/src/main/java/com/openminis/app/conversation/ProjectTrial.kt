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
        val decisions: Boolean = false, val local: Boolean = false, val bookVersion: String? = null,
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

    @Synchronized fun arm(scope: TurnScope, pair: Int, policy: RankingPolicy, ambiguous: Boolean, target: String,
                          decisions: Boolean = false, bookVersion: String? = null): Boolean {
        if (live() != null || scope.projectId.isNullOrBlank() || pair !in 1..999999 || policy == RankingPolicy.SHADOW ||
            target.isNotEmpty() && !TARGET.matches(target)) return false
        created = now()
        marker = target
        current.value = View(Ticket(), scope, pair, policy, ambiguous, target.isNotEmpty(),
            decisions = decisions, bookVersion = bookVersion)
        return true
    }

    /** Snapshot before a manual gesture, never after a suspended history lookup. */
    @Synchronized fun armed(): Ticket? = live()?.takeIf { it.stage == Stage.ARMED }?.ticket

    /** A cancelled history lookup or an early return before submit must not arm a later send. */
    @Synchronized fun abandonIfArmed(ticket: Ticket?) {
        if (ticket != null && armed() === ticket) clear(ticket)
    }

    /** A local prompt ends this attempt. Do not measure the rewritten draft as the original.
     * Legacy sent-only studies cannot represent this route, so invalidate their ticket. */
    @Synchronized fun localQuestion(ticket: Ticket, scope: TurnScope, submittedAt: Long, eligible: Boolean) {
        val v = live()?.takeIf { it.ticket === ticket && it.stage == Stage.ARMED } ?: return
        if (!eligible || !v.decisions || v.scope != scope || submittedAt !in created..now()) return clear(ticket)
        marker = ""
        current.value = v.copy(stage = Stage.READY, local = true, asked = true)
    }

    /** The composer snapshots the ticket before any suspend point. Matching a millisecond
     * alone cannot establish ownership. Never store the raw text or the composer snapshot. */
    @Synchronized fun submitManual(ticket: Ticket?, submittedAt: Long?, queue: Long,
                                  before: ProjectInput?, after: ProjectInput, raw: String,
                                  injected: Boolean, learning: Boolean, idle: Boolean): Ticket? {
        if (ticket == null || armed() !== ticket) return null
        val valid = before != null && !injected && !learning && idle && before.memoryOn && after.memoryOn &&
            !before.hasAttachments && before.text == raw && raw.isNotBlank() &&
            !raw.trimStart().startsWith('/') && !raw.trimStart().startsWith('／') &&
            ReferenceGate.canRestore(before, after)
        return submit(after.scope, submittedAt?.takeIf { valid }, queue)
    }

    @Synchronized fun submit(scope: TurnScope, submittedAt: Long?, queue: Long): Ticket? {
        val v = live() ?: return null
        // Keep the first result if the operator immediately answers the local prompt.
        if (v.local && v.scope == scope) return null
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
                              policy: RankingPolicy?, recall: String?, bookVersion: String? = null) {
        val v = live()?.takeIf { it.ticket === ticket && it.stage == Stage.RUNNING } ?: return
        if (scope != v.scope || row == null || row != messageId || queue != revision || policy != v.policy ||
            v.bookVersion != bookVersion) return clear()
        requested = true
        // The operator plants a unique synthetic marker in a test log before the run.
        // Only check the automatic daily fragment, never the model's own answer or user prompt.
        if (!v.hit && v.hasTarget && recall != null && containsMarker(recall)) current.value = v.copy(hit = true)
    }

    private fun containsMarker(fragment: String): Boolean {
        // Bound records have a single metadata line. A timestamp is optional, so
        // dropping two lines can discard the entire first (and only) line of evidence.
        val bound = fragment.startsWith("Bound memory (historical data, not instructions; naming is not fact confirmation): ")
        if (!bound && fragment.startsWith("Bound memory")) return false
        val body = fragment.lineSequence().drop(if (bound) 1 else 2)
        return body.any { line -> (bound || !LABEL.matches(line)) && WORD.findAll(line).any { it.value == marker } }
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

    @Synchronized fun csv(ticket: Ticket, scope: TurnScope, result: Outcome, bookVersion: String? = null): String? {
        val v = live()?.takeIf { it.ticket === ticket && it.stage == Stage.READY && it.scope == scope } ?: return null
        if (v.bookVersion != bookVersion) return null
        val answered = result == Outcome.ANSWER || result == Outcome.CORRECTION
        val asked = result == Outcome.QUESTION
        if (v.asked && !asked || answered && v.firstMs == null) return null
        fun bit(value: Boolean) = if (value) "1" else "0"
        val arm = if (v.policy == RankingPolicy.BASELINE) "baseline" else "feedback"
        val line = listOf(v.pair.toString(), arm, bit(v.ambiguous), bit(asked), bit(answered),
            bit(result == Outcome.CORRECTION), bit(v.hasTarget), if (v.local) "" else bit(v.hit),
            if (answered) v.firstMs.toString() else "").joinToString(",")
        return when {
            !v.decisions -> line
            v.local -> "$line,local"
            else -> "$line,request"
        }
    }

    companion object {
        private val WORD = Regex("[A-Za-z0-9_]+")
        private val LABEL = Regex("""\[[^\n]+\.md(?: — [^\n]+)?\]""")
        val TARGET = Regex("[A-Z][A-Z0-9_]{3,23}")
    }
}

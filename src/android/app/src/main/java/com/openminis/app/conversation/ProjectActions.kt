package com.openminis.app.conversation

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Captured on the UI thread. A draft edited back to its old text is still a new draft. */
internal data class ProjectInput(
    val scope: TurnScope,
    val revision: Long,
    val text: String,
    val hasAttachments: Boolean,
    val memoryOn: Boolean,
    val empty: Boolean,
    val draft: Boolean,
)

internal sealed interface ProjectDialog {
    val input: ProjectInput
    val project: String

    data class Resume(
        override val input: ProjectInput,
        override val project: String,
        val order: ResumeOrder,
        val target: ResumeTarget?,
    ) : ProjectDialog

    data class Lessons(
        override val input: ProjectInput,
        override val project: String,
        val book: LessonBook,
        val proposal: LessonProposal?,
        val fromMenu: Boolean,
        val confirmationId: String = java.util.UUID.randomUUID().toString(),
        val records: List<com.openminis.app.data.repository.MemoryRecordView> = emptyList(),
        val correction: CorrectionEvidence? = null,
    ) : ProjectDialog

    data class Preferences(
        override val input: ProjectInput,
        override val project: String,
        val profile: ReplyProfile,
        val proposal: ReplyProposal?,
        val confirmationId: String = java.util.UUID.randomUUID().toString(),
        val suggestion: AnalysisSuggestion? = null,
        val style: StyleSuggestion? = null,
    ) : ProjectDialog
}

internal sealed interface ProjectResult {
    data class Show(val dialog: ProjectDialog) : ProjectResult
    data class Open(val sessionId: String) : ProjectResult
    data class Send(val saved: Boolean = false, val learned: Boolean = false, val lessonTrace: LessonTrace? = null) : ProjectResult
    enum class Notice : ProjectResult { SAVED, REMOVED, UNCHANGED, EXPIRED, UNAVAILABLE, LEARNED, INVALID_LESSON, FULL, NO_SUGGESTION, NO_CORRECTION, NO_RECORD }
}

/** Only the composer enters here. No tool, history replay or synthetic turn may learn settings. */
internal class ProjectActions(
    private val root: () -> File,
    private val current: () -> ProjectInput,
    private val activeProject: suspend (ProjectInput) -> String?,
    private val lessonStorage: LessonStorage? = null,
    private val replyStorage: ReplyStorage? = null,
    private val bindingRecords: suspend (ProjectInput) -> List<com.openminis.app.data.repository.MemoryRecordView> = { emptyList() },
    private val orderLookup: OrderLookup? = null,
    private val correctionOwner: (ProjectInput) -> CommittedTurn? = { null },
    private val correctionLookup: CorrectionLookup? = null,
    private val lookup: suspend (ProjectInput, ResumeOrder) -> ResumeTarget? = { _, _ -> null },
) {
    // Preserve the old five-positional-argument call as well as trailing lookup lambdas.
    constructor(root: () -> File, current: () -> ProjectInput,
                activeProject: suspend (ProjectInput) -> String?, lessonStorage: LessonStorage?,
                lookup: suspend (ProjectInput, ResumeOrder) -> ResumeTarget?) :
        this(root, current, activeProject, lessonStorage, null, lookup = lookup)

    private val expired = ProjectResult.Notice.EXPIRED

    // Reject copies, repeated callbacks and older dialogs, including identical composer text.
    private val pending = java.util.concurrent.atomic.AtomicReference<ProjectDialog.Lessons?>()

    private val pendingPreferences = java.util.concurrent.atomic.AtomicReference<ProjectDialog.Preferences?>()

    fun dismiss(dialog: ProjectDialog.Preferences) {
        pendingPreferences.compareAndSet(dialog, null)
    }

    fun dismiss(dialog: ProjectDialog.Lessons) {
        pending.compareAndSet(dialog, null)
    }

    companion object {
        fun isPrefs(text: String) = text.trim().let { it.equals("/prefs", true) || it.equals("／prefs", true) }

        fun intercept(text: String, attachments: Boolean): Boolean = isPrefs(text) || ProjectLessons.command(text) ||
            CorrectionLink.requested(text) ||
            (!attachments && (ProjectReplies.parse(text) != null || ProjectResume.parse(text) != null ||
                ProjectLessons.parse(text) != null))
    }

    suspend fun prepare(input: ProjectInput, menu: Boolean, lessonsMenu: Boolean = false): ProjectResult {
        if (input != current()) return expired
        pending.set(null)
        pendingPreferences.set(null)
        if (lessonsMenu) return prepareLessons(input, null, fromMenu = true)
        if (!menu) {
            if (CorrectionLink.requested(input.text)) return prepareCorrection(input)
            val proposal = if (!input.hasAttachments) ProjectLessons.parse(input.text) else null
            // An anaphoric document is not a literal alias or authorization. Send the
            // submitted correction normally, without touching the lesson database.
            if (proposal?.sendCorrection == true && CorrectionLink.needsRecord(proposal.lesson)) return ProjectResult.Send()
            if (ProjectLessons.command(input.text) && !ProjectLessons.manage(input.text) && proposal == null) {
                return ProjectResult.Notice.INVALID_LESSON
            }
            if (proposal != null || ProjectLessons.manage(input.text)) return prepareLessons(input, proposal, false)
        }
        val manage = menu || isPrefs(input.text)
        val order = if (!manage && input.empty && !input.hasAttachments) ProjectResume.parse(input.text) else null
        if (order != null && input.scope.projectId != null && input.memoryOn) {
            val project = activeProject(input) ?: return ProjectResult.Notice.UNAVAILABLE
            if (input != current()) return expired
            val candidate = lookup(input, order)
            val dialog = ProjectDialog.Resume(input, project, order, candidate)
            if (!valid(dialog)) return expired
            return ProjectResult.Show(dialog)
        }
        val proposal = if (manage || input.hasAttachments) null else ProjectReplies.parse(input.text)
        if (!manage && proposal == null) return ProjectResult.Send()
        val id = input.scope.projectId
        val project = if (id != null && input.memoryOn) activeProject(input) else null
        if (input != current()) return expired
        if (id == null || project == null) {
            // Never ship a slash command to the model. A normal correction still works without memory.
            return if (manage || proposal?.onceText != null || (id != null && proposal?.localOnly == true)) ProjectResult.Notice.UNAVAILABLE
                else ProjectResult.Send()
        }
        val profile = withContext(Dispatchers.IO) { ProjectReplies.read(root(), id, replyStorage) }
        if (input != current()) return expired
        if (proposal != null && profile.values[proposal.choice.key] == proposal.choice) {
            return if (proposal.localOnly) ProjectResult.Notice.UNCHANGED else ProjectResult.Send()
        }
        val dialog = ProjectDialog.Preferences(input, project, profile, proposal)
        if (!valid(dialog)) return expired
        pendingPreferences.set(dialog)
        return ProjectResult.Show(dialog)
    }

    private suspend fun prepareCorrection(input: ProjectInput): ProjectResult {
        if (!input.memoryOn || input.scope.projectId == null) return ProjectResult.Notice.UNAVAILABLE
        if (input.hasAttachments || input.draft || input.empty) return ProjectResult.Notice.NO_CORRECTION
        val lookup = correctionLookup ?: return ProjectResult.Notice.NO_CORRECTION
        val evidence = CorrectionLink.evidence(input, correctionOwner(input)) ?: return ProjectResult.Notice.NO_CORRECTION
        if (activeProject(input) == null) return ProjectResult.Notice.UNAVAILABLE
        if (!withContext(Dispatchers.IO) { evidence.live(lookup) } || input != current() ||
            correctionOwner(input) !== evidence.owner) return expired
        return prepareLessons(input, LessonProposal(evidence.lesson, sendCorrection = false), false, evidence)
    }

    private suspend fun prepareLessons(input: ProjectInput, proposal: LessonProposal?, fromMenu: Boolean,
                                       correction: CorrectionEvidence? = null): ProjectResult {
        val id = input.scope.projectId
        val project = if (id != null && input.memoryOn) activeProject(input) else null
        if (input != current()) return expired
        if (id == null || project == null) {
            return if (proposal?.sendCorrection == true) ProjectResult.Send() else ProjectResult.Notice.UNAVAILABLE
        }
        val book = withContext(Dispatchers.IO) { ProjectLessons.read(root(), id, lessonStorage) }
        if (correction != null && book.state(correction.source) != null) return ProjectResult.Notice.NO_CORRECTION
        val records = if (proposal?.lesson?.kind == LessonKind.ALIAS) bindingRecords(input).filter {
            it.effective && it.record.state == com.openminis.app.data.repository.MemoryState.ACTIVE && it.record.replacedBy == null
        } else emptyList()
        if (correction != null || proposal != null && ProjectRecordBindings.requiresRecord(book, proposal.lesson)) {
            if (input != current() || correction != null && correctionOwner(input) !== correction.owner) return expired
            if (records.isEmpty()) return ProjectResult.Notice.NO_RECORD
            if (records.map { it.record.id }.distinct().size != records.size) return expired
        }
        val dialog = ProjectDialog.Lessons(input, project, book, proposal, fromMenu, records = records, correction = correction)
        if (!valid(dialog)) return expired
        pending.set(dialog)
        return ProjectResult.Show(dialog)
    }

    suspend fun once(dialog: ProjectDialog.Lessons): ProjectResult {
        if (dialog.proposal?.sendCorrection != true || !valid(dialog) || !pending.compareAndSet(dialog, null)) return expired
        return ProjectResult.Send()
    }

    suspend fun learn(dialog: ProjectDialog.Lessons, change: ProjectLessons.Change, recordId: String? = null): ProjectResult {
        val proposal = dialog.proposal
        val prior = dialog.correction
        val selected = if (recordId == null) null else {
            if (change !is ProjectLessons.Change.Add || proposal?.lesson?.kind != LessonKind.ALIAS) return expired
            dialog.records.singleOrNull { it.record.id == recordId } ?: return expired
        }
        if (change is ProjectLessons.Change.Add) {
            if (proposal == null || change.item != proposal.lesson) return expired
            if (selected == null && ProjectRecordBindings.requiresRecord(dialog.book, change.item)) return expired
            if (prior == null) {
                if (ProjectLessons.parse(dialog.input.text) != proposal ||
                    CorrectionLink.needsRecord(proposal.lesson) && (proposal.sendCorrection || selected == null)) return expired
            } else if (selected == null || proposal != LessonProposal(prior.lesson, false) ||
                correctionOwner(dialog.input) !== prior.owner || CorrectionLink.evidence(dialog.input, prior.owner) != prior) return expired
        } else if (proposal != null) return expired
        val id = dialog.input.scope.projectId ?: return expired
        if (!valid(dialog) || !pending.compareAndSet(dialog, null)) return expired
        if (change is ProjectLessons.Change.Add) {
            // Feedback is a sample per independent approval. Reconfirming an active alias is a no-op.
            if (selected == null && change.item.kind == LessonKind.ALIAS && change.item in dialog.book.active()) {
                return if (proposal?.sendCorrection == true) ProjectResult.Send() else ProjectResult.Notice.UNCHANGED
            }
            if (ProjectLessons.isFull(dialog.book)) return ProjectResult.Notice.FULL
        }
        val trace = if (prior != null || proposal?.sendCorrection == true) {
            LessonTrace(dialog.input.scope, dialog.input.draft, dialog.confirmationId)
        } else null
        // Re-read exact identity after the real confirm gesture; do not use a label or id substring.
        val binding = selected?.let { before ->
            val fresh = bindingRecords(dialog.input).singleOrNull { it.record.id == before.record.id } ?: return expired
            if (fresh != before || !fresh.effective || fresh.record.state != com.openminis.app.data.repository.MemoryState.ACTIVE ||
                fresh.record.replacedBy != null || !valid(dialog)) return expired
            RecordBinding(id, fresh.record.id, fresh.record.scope, fresh.record.fingerprint, prior?.text ?: dialog.input.text)
        }
        val checkSource = prior?.let {
            CorrectionCommit(dialog.input, it, correctionOwner, correctionLookup ?: return expired)
        }
        val saved = withContext(Dispatchers.IO) {
            ProjectLessons.change(root(), id, dialog.book, change,
                LessonApproval(dialog.confirmationId, trace, prior?.source, binding), lessonStorage, checkSource)
        }
        if (!saved) return expired
        if (proposal?.sendCorrection == true && valid(dialog)) return ProjectResult.Send(learned = true, lessonTrace = trace)
        return ProjectResult.Notice.LEARNED
    }

    private suspend fun valid(dialog: ProjectDialog): Boolean =
        current() == dialog.input && dialog.input.memoryOn && dialog.input.scope.projectId != null &&
            activeProject(dialog.input) == dialog.project && current() == dialog.input

    suspend fun resume(dialog: ProjectDialog.Resume, here: Boolean): ProjectResult {
        val input = dialog.input
        if (!input.empty || input.hasAttachments || ProjectResume.parse(input.text) != dialog.order || !valid(dialog)) return expired
        if (here) return ProjectResult.Send()
        val target = dialog.target ?: return expired
        // Repeat the SQL and live-busy filter. Never substitute another chat after consent.
        val fresh = lookup(input, dialog.order)
        if (fresh != target || current() != input) return expired
        return ProjectResult.Open(target.id)
    }

    /** One slot per explicit request. Never use one approval to install a bundle of preferences. */
    suspend fun suggest(dialog: ProjectDialog.Preferences, slot: ReplyKey = ReplyKey.RESEARCH): ProjectResult {
        if (dialog.proposal != null || !pendingPreferences.compareAndSet(dialog, null)) return expired
        val input = dialog.input
        val id = input.scope.projectId ?: return expired
        if (!isPrefs(input.text) || input.hasAttachments || !valid(dialog) ||
            slot != ReplyKey.RESEARCH && slot !in ProjectStyle.slots) return ProjectResult.Notice.NO_SUGGESTION
        val next = withContext(Dispatchers.IO) {
            // Previously managed slots (including removals) are never mined again.
            if (replyStorage == null || lessonStorage == null || !ProjectReplies.canPropose(root(), id, replyStorage, dialog.profile, slot))
                return@withContext null
            val book = ProjectLessons.read(root(), id, lessonStorage)
            if (slot == ReplyKey.RESEARCH) {
                val idea = AnalysisSuggestion.extract(book, id, orderLookup) ?: return@withContext null
                ProjectDialog.Preferences(input, dialog.project, dialog.profile,
                    ReplyProposal(idea.choice, localOnly = true), suggestion = idea)
            } else {
                val idea = StyleSuggestion.extract(book, id, slot, orderLookup) ?: return@withContext null
                ProjectDialog.Preferences(input, dialog.project, dialog.profile,
                    ReplyProposal(idea.choice, localOnly = true), style = idea)
            }
        } ?: return ProjectResult.Notice.NO_SUGGESTION
        if (!valid(dialog)) return expired
        if (!pendingPreferences.compareAndSet(null, next)) return expired
        return ProjectResult.Show(next)
    }

    suspend fun sendOnce(dialog: ProjectDialog.Preferences): ProjectResult {
        if (dialog.suggestion != null || dialog.style != null) return expired
        val proposal = dialog.proposal ?: return expired
        if ((proposal.localOnly && proposal.onceText == null) || dialog.input.hasAttachments ||
            ProjectReplies.parse(dialog.input.text) != proposal || !valid(dialog) ||
            !pendingPreferences.compareAndSet(dialog, null)) return expired
        return ProjectResult.Send()
    }

    /** key is non-null only for the individual Remove buttons in /prefs. */
    suspend fun apply(dialog: ProjectDialog.Preferences, key: ReplyKey? = null): ProjectResult {
        val change = dialog.proposal
        val slot = when {
            key == null && change != null -> change.choice.key
            key != null && change == null && key in dialog.profile.values -> key
            else -> return expired
        }
        if (!valid(dialog) || !pendingPreferences.compareAndSet(dialog, null)) return expired
        val suggested = dialog.suggestion?.choice ?: dialog.style?.choice
        if (suggested != null) {
            if (change != ReplyProposal(suggested, true) || !isPrefs(dialog.input.text) ||
                dialog.input.hasAttachments || replyStorage == null || lessonStorage == null) return expired
        } else if (change != null && (dialog.input.hasAttachments || ProjectReplies.parse(dialog.input.text) != change)) return expired
        val id = dialog.input.scope.projectId ?: return expired
        val written = withContext(Dispatchers.IO) {
            // Re-check evidence and the preferences head before writing while
            // holding the same project lock used by Undo, Forget and Clear.
            val guard: ((File) -> Boolean)? = if (suggested == null) null else { dir ->
                val fresh = ProjectLessons.readLocked(dir, id, checkNotNull(lessonStorage))
                if (dialog.style != null) StyleSuggestion.extract(fresh, id, slot, orderLookup) == dialog.style
                else AnalysisSuggestion.extract(fresh, id, orderLookup) == dialog.suggestion
            }
            ProjectReplies.update(root(), id, dialog.profile, slot, change?.choice, replyStorage,
                PreferenceApproval(dialog.confirmationId, dialog.input.scope, dialog.input.revision, dialog.input.draft), guard)
        }
        if (!written) return expired
        if (change == null) return ProjectResult.Notice.REMOVED
        // Saving was authorized. A later draft or scope change must not authorize sending it.
        if (change.localOnly || !valid(dialog)) return ProjectResult.Notice.SAVED
        return ProjectResult.Send(saved = true)
    }
}

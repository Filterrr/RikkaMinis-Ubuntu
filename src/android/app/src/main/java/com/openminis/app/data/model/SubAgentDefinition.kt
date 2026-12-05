package com.openminis.app.data.model

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * [T-sub-agents-v1] Hard limits on the Sub Agent roster.
 *
 * Port of iOS `SubAgentLimits` (Providers/SubAgentDefinition.swift).
 *
 * These are not defensive "just in case" numbers: the roster is injected into
 * the main conversation's system prompt on every turn, so the count and the
 * description length ARE the fixed per-request cost. Bounding the input is what
 * removes the need for a runtime token warning — a user cannot configure a
 * roster that blows the budget. At the maximum (10 x (40 + 200) chars) the
 * roster is ~800 tokens.
 *
 * Shared by the editor UI, the load-time clamp and the roster generator, so the
 * three cannot drift apart.
 */
object SubAgentLimits {
    /** Including the built-in one. */
    const val MAX_COUNT = 10
    const val NAME_MAX_LENGTH = 40

    /** The only free text that reaches the main conversation. */
    const val DESCRIPTION_MAX_LENGTH = 200

    /** Child-session only; bounded so one definition cannot eat the child's context. */
    const val INSTRUCTIONS_MAX_LENGTH = 4000

    /**
     * [feat/subagent-role-limits] Bounds for the roster's standing budgets.
     *
     * Minutes follow the spawn knob's own ceiling (a role that said "9999
     * minutes" would silently outlive every run the user can reason about);
     * tokens are bounded so the ×4 suffix clamp in the editor cannot overflow.
     */
    const val ROLE_MAX_MINUTES = 120
    const val ROLE_MAX_TOKENS = 2_000_000L
    const val ROLE_MAX_TOOLS = 64
}

/**
 * [T-sub-agents-v1] One named sub agent the main model can delegate to by name.
 *
 * Port of iOS `SubAgentDefinition`. Field names are the iOS wire names verbatim
 * — this rides the existing provider-config blob, which both platforms read.
 *
 * Replaces the old anonymous delegation, where a child's whole identity was the
 * free-text `task` string and its model was a binary primary/sub tier. A
 * definition now carries the identity (name, description, instructions) and the
 * model (a pinned group, or Auto).
 */
@Serializable
data class SubAgentDefinition(
    val id: String = UUID.randomUUID().toString(),
    /**
     * The wire identifier, NOT a label.
     *
     * This is the `enum` of `subagent_task.agent`, the value the model has to
     * emit, and the key the runtime matches on. It is deliberately
     * never localized: localizing it would put the UI language into the tool
     * schema, make the model emit non-ASCII identifiers, and — worse — break
     * every stored reference the moment the user switched language or synced to
     * a device set to another one. [displayName] localizes the built-in for
     * presentation only.
     */
    var name: String,
    /**
     * What the main model reads to decide whether to pick this agent. Bounded
     * because it is the only part that costs main-conversation tokens, and not
     * localized for the same reason as [name] — the model is not the user.
     */
    var description: String,
    /** Appended to the child session's brief. Empty = nothing appended. */
    var instructions: String = "",
    /** null = Auto: the delegating model chooses with `model_choice`. */
    var modelGroupId: String? = null,
    /**
     * [T-subagent-thinking-override] Reasoning intensity for runs of this sub
     * agent, overriding whatever the resolved model group defaults to.
     *
     * null = inherit (the group's `defaultThinkingLevel`, else the delegating
     * conversation) — the existing behaviour, and what every definition has
     * until the user sets one. Mirrors [ModelGroup.defaultThinkingLevel]: a
     * group sets the default for sessions bound to it, and this overrides that
     * for this sub agent, the same way a session-level pick overrides a group.
     */
    var thinkingLevelOverride: ThinkingLevel? = null,
    /**
     * [feat/subagent-role-limits] Tool allowlist for runs of this agent.
     *
     * The roster used to describe WHO an agent is and never WHAT it may touch:
     * a "read-only reviewer" ran with the general runtime's whole tool set, so
     * "only read" was a sentence in a prompt. The skill's SKILL.md allowlist
     * is the AUTHOR's default; this is the user's decision for this agent.
     *
     * NARROW-ONLY: the effective set is the intersection with the skill's own
     * allowlist, and a tool the runtime forbids stays forbidden no matter what
     * is written here. Empty/null = "no opinion" (not "no tools") — see
     * [com.openminis.app.tools.SubagentRoleLimits.narrowAllowed].
     */
    var allowedTools: List<String>? = null,
    /** Extra denials; unions with the skill's. A role can never un-deny. */
    var disallowedTools: List<String> = emptyList(),
    /**
     * [feat/subagent-role-limits] Standing wall-clock budget for this agent,
     * in minutes. 0 = no opinion. When the parent supplies `max_minutes` the
     * SMALLER value wins: a budget is a ceiling, not a request.
     */
    var maxMinutes: Int = 0,
    /** Standing per-run token ceiling. 0 = no opinion; smaller wins. */
    var maxTokens: Long = 0L,
    val isBuiltIn: Boolean = false,
    var sortOrder: Int = 0,
    /**
     * [T-android-provider-iso8601-wire] Epoch millis in memory, but
     * serialized as an ISO-8601 string on the wire (see
     * [com.openminis.app.backup.Iso8601MillisSerializer]). iOS
     * `SubAgentDefinition.updatedAt` is a `Date`, encoded with
     * `.iso8601` in the backup exporter — a bare Long here made a restore
     * of an iOS-produced provider_config.json fail JSON decoding entirely
     * (kotlinx.serialization aborts the whole document on one bad element),
     * dragging every provider/model/sub-agent in the same file down to
     * imported=0. The serializer still accepts a legacy plain numeric epoch
     * for old Android-written packages.
     */
    @kotlinx.serialization.Serializable(with = com.openminis.app.backup.Iso8601MillisSerializer::class)
    var updatedAt: Long = System.currentTimeMillis(),
) {
    /**
     * [T-sub-agents-v1] Localized label for the settings list and editor.
     *
     * ONLY the built-in has one — a user-created agent is shown exactly as the
     * user named it. This is presentation only: [name] stays canonical English
     * because it is the tool-schema enum value the model must emit.
     */
    fun displayName(context: android.content.Context): String =
        if (isBuiltIn) context.getString(com.openminis.app.R.string.sub_agent_builtin_name) else name

    /** Localized description for the settings screen, mirroring [displayName]. */
    fun displayDescription(context: android.content.Context): String =
        if (isBuiltIn) context.getString(com.openminis.app.R.string.sub_agent_builtin_description) else description

    /**
     * Field-level clamp applied on load and on save.
     *
     * Synced data can come from a future build or a hand-edited file, so the UI
     * limits alone are not enough — see [SubAgentRoster.normalize].
     */
    fun clamped(): SubAgentDefinition = copy(
        name = name.take(SubAgentLimits.NAME_MAX_LENGTH),
        description = description.take(SubAgentLimits.DESCRIPTION_MAX_LENGTH),
        instructions = instructions.take(SubAgentLimits.INSTRUCTIONS_MAX_LENGTH),
        // [feat/subagent-role-limits] Bounded on EVERY load — the editor is
        // not the only writer (sync, backup restore and hand-edited files
        // all land here), and a negative limit would otherwise be read as
        // "no limit" downstream.
        allowedTools = allowedTools
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            ?.take(SubAgentLimits.ROLE_MAX_TOOLS),
        disallowedTools = disallowedTools
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(SubAgentLimits.ROLE_MAX_TOOLS),
        maxMinutes = maxMinutes.coerceIn(0, SubAgentLimits.ROLE_MAX_MINUTES),
        maxTokens = maxTokens.coerceIn(0L, SubAgentLimits.ROLE_MAX_TOKENS),
    )

    /** Whether any field was over its limit — used only to decide whether to log. */
    val exceedsLimits: Boolean
        get() = name.length > SubAgentLimits.NAME_MAX_LENGTH ||
            description.length > SubAgentLimits.DESCRIPTION_MAX_LENGTH ||
            instructions.length > SubAgentLimits.INSTRUCTIONS_MAX_LENGTH

    companion object {
        /**
         * The built-in definition's fixed id. Its display name is localizable
         * and user-editable; the id is what code and persisted payloads key on.
         */
        const val BUILT_IN_ID = "builtin.general"

        /**
         * [T-sub-agents-v1] The sub agent tool's wire name.
         *
         * Renamed from `delegate_task` so it reads as "the sub agent tool"
         * rather than a generic verb. The separate `agent_status` tool is
         * folded in as an `action`, so the model sees ONE tool for delegating
         * and for inspecting or stopping what it delegated.
         */
        const val TOOL_NAME = "subagent_task"

        /** The built-in's stored name, deliberately NOT localized. See [name]. */
        const val BUILT_IN_NAME = "General Sub Agent"

        /** Also not localized: this goes into the system-prompt roster. */
        const val BUILT_IN_DESCRIPTION =
            "Open-ended work that needs its own tool loop: exploring a codebase or the web over many rounds, " +
                "digesting bulk output into a conclusion, or running independent branches in parallel."

        /** The built-in general sub agent, inserted by normalize when absent. */
        fun makeBuiltIn(sortOrder: Int = 0): SubAgentDefinition = SubAgentDefinition(
            id = BUILT_IN_ID,
            name = BUILT_IN_NAME,
            description = BUILT_IN_DESCRIPTION,
            instructions = "",
            modelGroupId = null,
            isBuiltIn = true,
            sortOrder = sortOrder,
        )
    }
}

/**
 * [T-sub-agents-v1] Roster-level rules: the built-in must exist, the list is
 * bounded, ordering is the disclosure order.
 *
 * Free functions on the list rather than a store type, so the load path, the
 * sync merge and the tests all share one implementation.
 */
object SubAgentRoster {

    /**
     * Normalise a decoded roster: guarantee the built-in, clamp every field,
     * bound the count, and renumber [SubAgentDefinition.sortOrder] densely
     * from 0.
     *
     * NEVER throws and never drops the built-in: this runs on data that may
     * have arrived from a possibly newer build, and a bad roster must not be
     * able to block startup. Anything discarded is logged.
     */
    fun normalize(
        input: List<SubAgentDefinition>,
        log: ((String) -> Unit)? = null,
    ): List<SubAgentDefinition> {
        val list = input.toMutableList()

        // The built-in is pinned to the front regardless of its stored
        // sortOrder, so a synced roster that reordered it cannot bury it or
        // cost it its slot in the count bound below.
        val builtInIndex = list.indexOfFirst { it.id == SubAgentDefinition.BUILT_IN_ID }
        var builtIn: SubAgentDefinition
        if (builtInIndex >= 0) {
            builtIn = list.removeAt(builtInIndex)
            // The built-in's name and description are canonical English (they
            // are the tool-schema enum and the roster the model reads). Restore
            // them on every load: a row written before they were fixed carries
            // whatever the UI language was at the time, and one written by a
            // device set to another language would otherwise arrive here and
            // change what the model has to emit. The user's own fields — model
            // group, instructions, order — are untouched.
            if (builtIn.name != SubAgentDefinition.BUILT_IN_NAME ||
                builtIn.description != SubAgentDefinition.BUILT_IN_DESCRIPTION
            ) {
                log?.invoke("[SubAgents] restoring the built-in's canonical name/description")
                builtIn = builtIn.copy(
                    name = SubAgentDefinition.BUILT_IN_NAME,
                    description = SubAgentDefinition.BUILT_IN_DESCRIPTION,
                )
            }
        } else {
            builtIn = SubAgentDefinition.makeBuiltIn()
            log?.invoke("[SubAgents] built-in definition missing — reinserting")
        }

        // Custom entries keep the user's order; ties break by id so the result
        // is deterministic across devices.
        list.sortWith(compareBy({ it.sortOrder }, { it.id }))

        // Drop anything past the bound (the built-in already holds one slot).
        val allowedCustom = maxOf(0, SubAgentLimits.MAX_COUNT - 1)
        var custom: List<SubAgentDefinition> = list
        if (custom.size > allowedCustom) {
            val dropped = custom.drop(allowedCustom).map { it.name }
            log?.invoke(
                "[SubAgents] roster over the limit — keeping $allowedCustom of ${custom.size} " +
                    "custom definitions, dropping: ${dropped.joinToString(", ")}",
            )
            custom = custom.take(allowedCustom)
        }

        if (builtIn.exceedsLimits || custom.any { it.exceedsLimits }) {
            log?.invoke("[SubAgents] one or more definitions exceeded field limits — truncating")
        }

        val out = mutableListOf(builtIn.clamped().copy(sortOrder = 0))
        val seenNames = mutableSetOf(nameKey(builtIn.name))
        var next = 1
        for (def in custom) {
            // A custom definition must not claim the built-in flag: isBuiltIn
            // drives "cannot delete" in the UI, and a synced row could assert
            // it. Same for stealing the built-in's id.
            if (def.isBuiltIn || def.id == SubAgentDefinition.BUILT_IN_ID) continue
            // A nameless definition cannot be addressed: the name IS the enum
            // value the model emits and the key resolve() matches on. Left in,
            // it would advertise an empty string in the tool schema and put a
            // blank line in the roster the model reads. The settings screen
            // creates one the moment "Add" is tapped, so this is the ordinary
            // state of a row the user backed out of, not a corrupt one.
            if (def.name.isBlank()) continue
            // Two rows sharing a name make resolution ambiguous — first match
            // wins and the user cannot see why the other never runs.
            if (seenNames.contains(nameKey(def.name))) continue
            seenNames.add(nameKey(def.name))
            out.add(def.clamped().copy(sortOrder = next))
            next += 1
        }
        return out
    }

    /**
     * The comparison form of a name: trimmed, case-folded and diacritic-folded.
     *
     * The name comes back from a MODEL, which may not reproduce accents exactly,
     * and the stored side is user-typed and may carry stray whitespace. Folding
     * both is what stops a roster entry named " Résumé-agent " from resolving on
     * one platform and failing with `unknown_agent` on the other. Matches iOS
     * SubAgentDefinition.nameKey.
     */
    /**
     * [feat/subagent-roster-routing] Delegates to the tools layer's
     * normaliser, which is now the single definition.
     *
     * The folding rule used to exist TWICE — here (with diacritics folded)
     * and in the tools layer (without). The two disagreed, so a roster
     * entry named "Résumé-agent" could be listed by one layer and
     * matched by the other, and the same delegation could work or fail
     * depending on which layer answered. One definition, one behaviour.
     */
    fun nameKey(s: String): String = com.openminis.app.tools.SubagentNameKey.normalize(s)

    /**
     * [batch2] Would [name] collide with an existing roster entry?
     *
     * The editor used to validate only blank/format, then save — and
     * [normalize] silently DROPPED the later duplicate, so the user saw a
     * successful save whose entry vanished on reload. `SubAgentsCollection`
     * (the minis-config path) already refused duplicates; this is the same
     * rule for the UI, sharing [nameKey] so both fold identically.
     *
     * [excludingId] skips the row being edited (renaming "Foo" to "foo" is
     * not a conflict with itself). Blank names never conflict — the blank
     * check owns that error.
     */
    fun nameConflict(
        name: String,
        definitions: List<SubAgentDefinition>,
        excludingId: String?,
    ): Boolean {
        val key = nameKey(name)
        if (key.isEmpty()) return false
        return definitions.any { it.id != excludingId && nameKey(it.name) == key }
    }

    /**
     * [fix/role-diagnostics] The ONE name rule, shared by the editor and the
     * pre-spawn diagnostics.
     *
     * Unicode letters are allowed on purpose: the name is resolved through
     * [nameKey] (trim + case/diacritic folding) and `spawn_agent.agent` is a
     * plain string parameter, not an enum — a name like 调研员 runs fine. What
     * a name must not do is differ from its own identifier: a leading digit or
     * a separator makes it unaddressable in practice, so those stay refused.
     *
     * Two layers used to carry two different regexes (the editor a Unicode one,
     * the diagnostics an ASCII one), so the same screen accepted a name and then
     * reported it invalid. One definition, one behaviour.
     */
    fun isValidName(name: String): Boolean = NAME_PATTERN.matches(name)

    private val NAME_PATTERN = Regex("^[\\p{L}][\\p{L}\\p{N}_-]*$")

    /** Outcome of [mergeBackup]: the roster to save plus the report counts. */
    data class BackupMerge(val roster: List<SubAgentDefinition>, val written: Int, val skipped: Int)

    /**
     * [T-android-backup-subagents] Fold a backup package's custom sub agents
     * into the local roster, with iOS's restore rules
     * (BackupImporter+Categories importSubAgents -> SubAgentRoster.merge):
     *  - an id not known locally is added, unless its NAME matches a local
     *    agent: the model picks agents by name, so two entries it cannot tell
     *    apart would make one unreachable; the local one stays;
     *  - a known id is replaced only when the package's copy is newer, so
     *    restoring an old package cannot roll back an agent edited since;
     *  - the built-in is never touched, and nothing is deleted.
     * The result is normalized (count bound, dense sortOrder).
     */
    fun mergeBackup(
        local: List<SubAgentDefinition>,
        incoming: List<SubAgentDefinition>,
        log: ((String) -> Unit)? = null,
    ): BackupMerge {
        val out = local.toMutableList()
        var written = 0
        var skipped = 0
        for (r in incoming) {
            if (r.isBuiltIn || r.id == SubAgentDefinition.BUILT_IN_ID) { skipped++; continue }
            val at = out.indexOfFirst { it.id == r.id }
            if (at >= 0) {
                if (r.updatedAt > out[at].updatedAt) { out[at] = r.copy(isBuiltIn = false); written++ } else skipped++
                continue
            }
            if (out.any { nameKey(it.name) == nameKey(r.name) }) {
                log?.invoke("backup sub agent '${r.name}' skipped: a local agent already has that name")
                skipped++
                continue
            }
            out.add(r.copy(isBuiltIn = false))
            written++
        }
        return BackupMerge(normalize(out, log), written, skipped)
    }
}

package com.openminis.app.tools

/**
 * [batch3-role-diagnostics] "Test this role" — a pure, side-effect-free
 * resolver that explains how the runtime would execute a roster entry.
 *
 * The roster is a multi-layer composition (a definition + an optional skill
 * + a model group + a thinking override + the default runtime), and the
 * editor only shows the raw inputs. A user who picks a group that was
 * deleted elsewhere, or leaves instructions empty expecting them to be
 * "the skill's", had no way to see what would actually run. Worse, some of
 * those states only fail AT SPAWN — after the model already committed to
 * the delegation.
 *
 * This object answers the question PRE-SPAWN, with the same resolution
 * rules [SubagentDelegation.resolve] uses:
 *  - which runtime actually runs (installed skill with this name, else the
 *    default runtime);
 *  - where the instructions come from (this role's own text vs the runtime
 *    default);
 *  - whether the pinned model group still exists;
 *  - the thinking level actually applied;
 *  - the workspace template the run will write into.
 *
 * It is deliberately primitive-only (no Android, no repositories) so the
 * unit tests can cover the decision table; the editor passes the live
 * lookups in.
 */
object SubagentRoleDiagnostics {

    /** One displayed fact: a label and its resolved value. */
    data class Line(val label: String, val value: String)

    /** A problem the user can fix before spawning. */
    data class Warning(val text: String)

    data class Report(
        val lines: List<Line>,
        val warnings: List<Warning>,
    ) {
        /** True when nothing blocks a spawn (duplicates/groups are warnings). */
        val ok: Boolean get() = warnings.isEmpty()
    }

    /**
     * Everything the resolver needs, already looked up by the caller.
     *
     * @param installedSkillNames names of installed sub-agent skills. A
     *   definition whose name matches one runs THAT skill; otherwise the
     *   default runtime runs with the definition's instructions appended —
     *   which is a normal, supported setup, not an error.
     * @param modelGroupNames id → display name for every existing group.
     * @param conflictName the name of another entry that folds to this one
     *   (the editor already refuses to save it, but a synced/legacy roster
     *   can contain it) — null when unique.
     */
    data class Input(
        val name: String,
        val description: String,
        val instructions: String,
        val modelGroupId: String?,
        val thinkingLabel: String?,
        val isBuiltIn: Boolean,
        val conflictName: String?,
        val installedSkillNames: Set<String>,
        val modelGroupNames: Map<String, String>,
        val defaultRuntime: String = SubagentDelegation.GENERAL_SKILL_NAME,
        val artifactsDirTemplate: String,
        val nameMaxLength: Int = 40,
        val descriptionMaxLength: Int = 200,
        val instructionsMaxLength: Int = 4000,
    )

    fun diagnose(input: Input): Report {
        val lines = mutableListOf<Line>()
        val warnings = mutableListOf<Warning>()

        // 1. Runtime: a matching installed skill runs AS that skill; every
        //    other name runs on the default runtime with the role's
        //    instructions appended. Both are supported — say which one.
        val runtime = when {
            input.isBuiltIn -> input.defaultRuntime
            input.installedSkillNames.any { it == input.name } -> input.name
            else -> input.defaultRuntime
        }
        val runtimeNote = when {
            input.isBuiltIn -> "built-in default"
            runtime == input.name -> "installed skill"
            else -> "no installed skill named '${input.name}' — runs on $runtime"
        }
        lines += Line("runtime", "$runtime ($runtimeNote)")

        // 2. Instructions: whose text the child actually receives.
        val instrLength = input.instructions.length
        lines += when {
            input.isBuiltIn && instrLength == 0 ->
                Line("instructions", "runtime default only (built-in)")
            instrLength == 0 ->
                Line("instructions", "runtime default only — this role adds no instructions")
            else ->
                Line("instructions", "$instrLength chars appended to the runtime's own prompt")
        }
        if (instrLength > input.instructionsMaxLength) {
            warnings += Warning(
                "instructions are ${instrLength - input.instructionsMaxLength} chars over the " +
                    "${input.instructionsMaxLength}-char limit — the tail will be truncated",
            )
        }

        // 3. Model group: Auto is valid; a dangling id is the bug the old
        //    editor could neither show nor clear.
        val groupId = input.modelGroupId?.takeIf { it.isNotBlank() }
        when {
            groupId == null -> lines += Line("model group", "Auto — the delegating model decides")
            input.modelGroupNames.containsKey(groupId) ->
                lines += Line("model group", "${input.modelGroupNames[groupId]} (pinned)")
            else -> {
                lines += Line("model group", "MISSING (${groupId.take(12)}…) — falls back to Auto")
                warnings += Warning(
                    "the pinned model group no longer exists — pick another or clear it " +
                        "to Auto, or the run silently uses the delegating model",
                )
            }
        }

        // 4. Thinking: explicit override vs inherit.
        lines += Line(
            "thinking",
            input.thinkingLabel?.takeIf { it.isNotBlank() }
                ?.let { "$it (override)" }
                ?: "inherit from the resolved model group",
        )

        // 5. Wire/name validity. The built-in's "General Sub Agent" has a
        //    space on purpose; every custom name must be a token the model
        //    can emit as an enum value.
        if (!input.isBuiltIn) {
            val valid = Regex("^[A-Za-z][A-Za-z0-9_-]*$").matches(input.name)
            if (!valid) {
                warnings += Warning(
                    "the name must start with a letter and use only letters, digits, " +
                        "'-' or '_' — the model cannot emit it as an agent enum otherwise",
                )
            }
            if (input.name.length > input.nameMaxLength) {
                warnings += Warning("the name is over ${input.nameMaxLength} chars and will be truncated")
            }
        }

        // 6. Description: the ONLY text the parent model sees when choosing.
        if (input.description.isBlank()) {
            warnings += Warning(
                "the description is empty — the main agent has no reason to pick this role",
            )
        } else if (input.description.length > input.descriptionMaxLength) {
            warnings += Warning(
                "the description is over ${input.descriptionMaxLength} chars — the tail " +
                    "will be truncated in the parent's roster",
            )
        }

        // 7. Duplicate folded names (synced rosters can carry them even
        //    though the editor refuses to create them).
        input.conflictName?.let {
            warnings += Warning(
                "another entry named '$it' folds to the same key — one of them will be " +
                    "dropped when the roster loads",
            )
        }

        // 8. Workspace.
        lines += Line("workspace", "${input.artifactsDirTemplate}/<run-id>")

        return Report(lines = lines, warnings = warnings)
    }
}

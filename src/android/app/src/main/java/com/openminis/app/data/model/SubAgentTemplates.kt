package com.openminis.app.data.model

/** Opt-in editor seeds only. Never add these to the persisted roster automatically. */
object SubAgentTemplates {
    enum class Kind { BLANK, RESEARCH, CODING, READ_ONLY_REVIEW, DATA_ANALYSIS }

    /** The exchange format permits display names; the roster editor requires identifiers. */
    fun editorDraft(definition: SubAgentDefinition, existing: List<SubAgentDefinition>): SubAgentDefinition {
        if (SubAgentRoster.isValidName(definition.name) &&
            definition.name.length <= SubAgentLimits.NAME_MAX_LENGTH &&
            !SubAgentRoster.nameConflict(definition.name, existing, excludingId = definition.id)
        ) return definition
        val cleaned = buildString {
            definition.name.codePoints().forEach { cp ->
                appendCodePoint(if (Character.isLetterOrDigit(cp) || cp == '_'.code || cp == '-'.code) cp else '_'.code)
            }
        }.let { if (it.isNotEmpty() && Character.isLetter(it.codePointAt(0))) it else "Agent_$it" }
        var number = 1
        var candidate: String
        do {
            val suffix = if (number == 1) "" else "_$number"
            var prefix = cleaned.take(SubAgentLimits.NAME_MAX_LENGTH - suffix.length)
            if (prefix.lastOrNull()?.isHighSurrogate() == true) prefix = prefix.dropLast(1)
            candidate = prefix + suffix
            number++
        } while (SubAgentRoster.nameConflict(candidate, existing, excludingId = definition.id))
        return definition.copy(name = candidate)
    }

    fun draft(kind: Kind): SubAgentDefinition = when (kind) {
        Kind.BLANK -> SubAgentDefinition(name = "", description = "")
        Kind.RESEARCH -> SubAgentDefinition(
            name = "Researcher",
            description = "Research a question, compare reliable sources, and report evidence and uncertainty.",
            instructions = "Clarify the research question. Compare primary sources, cite links, separate facts from inference, and report limitations. Do not claim to have verified inaccessible sources.",
            allowedTools = listOf("file_read", "web_search", "browser_use"),
            disallowedTools = listOf("shell_execute", "file_write", "file_edit", "apply_patch"),
        )
        Kind.CODING -> SubAgentDefinition(
            name = "Implementer",
            description = "Implement a focused code change, run relevant checks, and report changes and risks.",
            instructions = "Inspect the existing implementation and tests first. Make focused changes, preserve unrelated work, and run targeted tests. Report modified files, actual test results, and remaining risks. Do not commit or push unless asked.",
        )
        Kind.READ_ONLY_REVIEW -> SubAgentDefinition(
            name = "Reviewer",
            description = "Review files without modifying them; report concrete findings with locations and severity.",
            instructions = "Read and assess the supplied files. Prioritize correctness, security, and regressions. Cite file locations and explain impact. Do not modify files or execute commands. If a check requires unavailable tools, report that limitation rather than claiming it passed.",
            // browser_use can execute JS and submit mutations: not a read-only capability.
            // A nonempty allowlist is essential: null/empty means NO OPINION in role scope.
            allowedTools = listOf("file_read", "web_search"),
            disallowedTools = listOf("shell_execute", "browser_use", "file_write", "file_edit", "apply_patch"),
        )
        Kind.DATA_ANALYSIS -> SubAgentDefinition(
            name = "DataAnalyst",
            description = "Analyze supplied data reproducibly and explain assumptions, quality issues, and conclusions.",
            instructions = "Inspect schema, missing values, units, and sampling before analysis. Use reproducible calculations and validate totals. Distinguish correlation from causation. Preserve source data and write derived artifacts separately. Report methods, uncertainty, and output paths.",
        )
    }
}

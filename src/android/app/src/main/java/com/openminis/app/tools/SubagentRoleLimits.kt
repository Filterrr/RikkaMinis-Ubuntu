package com.openminis.app.tools

/**
 * [feat/subagent-role-limits] A configured roster entry's HARD limits, applied
 * to a spawn.
 *
 * Before this, the roster carried identity (name/description/instructions) and
 * routing (model group / thinking) — but nothing about capability. A user who
 * configured "security-reviewer" as a read-only auditor had no way to say so:
 * the role ran on the general runtime's full tool set, so "review only" was a
 * sentence in a prompt, not a boundary. The only place a tool allowlist could
 * live was the skill's SKILL.md, which is the AUTHOR's default, not this
 * user's decision for this agent.
 *
 * Narrow-only by construction. A role can REMOVE capability and SHRINK a
 * budget; it can never add a tool the skill denies, extend a deadline the
 * parent set, or grant a capability the runtime forbids. Anything else would
 * turn the editor into a privilege-escalation UI that looks like a settings
 * page.
 */
object SubagentRoleLimits {

    /**
     * Intersection of the non-null allowlists.
     *
     * `null` means "unrestricted" at that layer, so:
     *  - all null → null (still unrestricted);
     *  - one null → the other (the only restriction there is);
     *  - both → intersection.
     *
     * An EMPTY role list is treated as "no role restriction", not "no tools":
     * the editor's default state for a fresh entry is an empty list, and
     * reading that as "this agent may do nothing" would make every configured
     * agent fail to spawn. A user who wants zero tools sets it on the skill.
     */
    fun narrowAllowed(
        roleAllowed: Collection<String>?,
        skillAllowed: Collection<String>?,
    ): Set<String>? {
        val role = roleAllowed?.filter { it.isNotBlank() }?.toSet()?.takeIf { it.isNotEmpty() }
        val skill = skillAllowed?.filter { it.isNotBlank() }?.toSet()
        return when {
            role == null && skill == null -> null
            role == null -> skill
            skill == null -> role
            else -> role.intersect(skill)
        }
    }

    /** Denials union — a role can only ever add denials. */
    fun unionDenied(
        roleDenied: Collection<String>?,
        skillDenied: Collection<String>?,
    ): Set<String> =
        (roleDenied.orEmpty() + skillDenied.orEmpty())
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    /**
     * The run's wall-clock budget, in minutes.
     *
     * 0 means "this layer has no opinion" — the same convention
     * `max_minutes` uses. A role cap applies even when the parent supplied no
     * estimate (the role is the user's standing answer for this agent); when
     * both exist the SMALLER wins, because a budget is a ceiling, not a
     * request.
     */
    fun clampMinutes(roleMaxMinutes: Int, requestedMinutes: Int): Int {
        val role = roleMaxMinutes.coerceAtLeast(0)
        val requested = requestedMinutes.coerceAtLeast(0)
        return when {
            role == 0 -> requested
            requested == 0 -> role
            else -> minOf(role, requested)
        }
    }

    /** Token ceiling, same convention (0 = no opinion). */
    fun clampTokens(roleMaxTokens: Long, requestedTokens: Long): Long {
        val role = roleMaxTokens.coerceAtLeast(0L)
        val requested = requestedTokens.coerceAtLeast(0L)
        return when {
            role == 0L -> requested
            requested == 0L -> role
            else -> minOf(role, requested)
        }
    }

    /**
     * Convenience for the editor/preview: a human line describing what this
     * role will actually be allowed to do. Used by the roster screen so the
     * user sees the effective scope before saving, not after a spawn fails.
     */
    fun describe(
        allowedTools: List<String>?,
        disallowedTools: List<String>,
        maxMinutes: Int,
        maxTokens: Long,
    ): String {
        val parts = mutableListOf<String>()
        val allowed = allowedTools?.filter { it.isNotBlank() }?.toSet().orEmpty()
        parts += when {
            allowed.isEmpty() -> "tools: runtime default"
            allowed.size <= 6 -> "tools: " + allowed.sorted().joinToString(", ")
            else -> "tools: " + allowed.sorted().take(6).joinToString(", ") + ", +${allowed.size - 6} more"
        }
        if (disallowedTools.isNotEmpty()) {
            parts += "denied: " + disallowedTools.sorted().take(6).joinToString(", ")
        }
        if (maxMinutes > 0) parts += "≤ $maxMinutes min"
        if (maxTokens > 0) parts += "≤ $maxTokens tok"
        return parts.joinToString(" · ")
    }
}
package com.openminis.app.tools

import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import org.json.JSONObject

/**
 * [T-agent-data-tools] Installed skills (the ones in /var/minis/skills) —
 * list them and read a skill's SKILL.md body without guessing paths.
 */
object SkillListTool {
    const val NAME = "skill_list"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "List installed skills (name, version, enabled, short description, and whether it is a sub-agent skill). " +
            "Use skill_read to read a skill's full SKILL.md body.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. List installed skills."),
            "filter" to AgentToolParam("string", "Optional case-insensitive substring filter on name/description."),
        ),
        required = listOf("tool_title"),
        propertyOrdering = listOf("tool_title", "filter"),
    )

    /** Minimal view of SkillRepository.Skill needed here (keeps this file Android-free). */
    data class Row(
        val id: String,
        val name: String,
        val description: String,
        val version: String,
        val enabled: Boolean,
        val frontmatter: String?,
    )

    fun execute(argsJson: String, skills: List<Row>): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid skill_list arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val filter = args.optString("filter", "").trim().lowercase()
        val rows = if (filter.isEmpty()) skills else skills.filter {
            it.name.lowercase().contains(filter) || it.description.lowercase().contains(filter)
        }
        if (rows.isEmpty()) {
            return ToolExecutionResult("[skill_list | ${skills.size} installed | 0 match]", true, toolTitle = title)
        }
        val body = rows.sortedBy { it.name }.joinToString("\n") { s ->
            val sub = if (s.frontmatter?.contains("subagent:") == true) " | subagent" else ""
            val desc = s.description.replace('\n', ' ').take(120)
            "- ${s.name}${if (s.enabled) "" else " (disabled)"} | v${s.version} | id=${s.id}$sub | $desc"
        }
        return ToolExecutionResult("[skill_list | ${skills.size} installed | showing ${rows.size}]\n$body", true, toolTitle = title)
    }
}

/**
 * [T-agent-data-tools] Read one skill's SKILL.md (frontmatter + body).
 */
object SkillReadTool {
    const val NAME = "skill_read"
    private const val MAX_BODY_CHARS = 20_000

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Read one installed skill's SKILL.md body (and frontmatter). " +
            "Pass the skill name or id from skill_list. Body is truncated to $MAX_BODY_CHARS characters.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Read the github-ops skill."),
            "name" to AgentToolParam("string", "Skill name or id."),
            "max_chars" to AgentToolParam("integer", "Maximum body characters (default $MAX_BODY_CHARS)."),
        ),
        required = listOf("tool_title", "name"),
        propertyOrdering = listOf("tool_title", "name", "max_chars"),
    )

    data class Row(
        val id: String,
        val name: String,
        val version: String,
        val body: String,
        val frontmatter: String?,
    )

    fun execute(argsJson: String, skills: List<Row>): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid skill_read arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val name = args.optString("name", "").trim()
        if (name.isEmpty()) {
            return ToolExecutionResult("Error: 'name' is required (use skill_list to see names).", false, toolTitle = title)
        }
        val maxChars = args.optInt("max_chars", MAX_BODY_CHARS).coerceIn(1, 100_000)
        val skill = skills.firstOrNull { it.name.equals(name, true) || it.id.equals(name, true) }
            ?: skills.firstOrNull { it.name.contains(name, ignoreCase = true) }
            ?: return ToolExecutionResult("Error: no skill named '$name'. Use skill_list.", false, toolTitle = title)
        val fm = skill.frontmatter?.takeIf { it.isNotBlank() }?.let { "---\n$it\n---\n" }.orEmpty()
        val full = fm + skill.body
        val truncated = full.length > maxChars
        return ToolExecutionResult(
            "[skill_read | ${skill.name} | v${skill.version} | ${full.length} chars${if (truncated) " | TRUNCATED to $maxChars" else ""}]\n" +
                full.take(maxChars),
            true, toolTitle = title,
        )
    }
}

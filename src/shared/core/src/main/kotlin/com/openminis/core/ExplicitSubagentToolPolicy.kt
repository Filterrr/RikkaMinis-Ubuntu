package com.openminis.core

import com.openminis.app.tools.SubagentAllowedTools
import kotlinx.serialization.json.*

/** Explicit per-launch selection, never a role default, inherited grant or executable backup. */
object ExplicitSubagentToolPolicy {
    const val TEXT_ONLY = "text-only"
    const val READ_ONLY = "read-only-tools"
    val FIELDS: Set<String> = setOf("toolMode", "workspaceTools", "mcpRefs", "scopeRevision")
    private val revision = Regex("[0-9a-f]{64}")

    /** Preview has no revision; admission requires the exact scope fingerprint reviewed by the user. */
    fun normalize(options: JsonObject, requireRevision: Boolean = true): JsonObject {
        require(options.keys.all { it in FIELDS }) { "Unsupported subagent tool option" }
        val mode = options["toolMode"]?.let { text(it, "toolMode") } ?: "off"
        require(mode == "off" || mode == "read_only") { "Subagents accept only off or explicit read_only tools" }
        if (mode == "off") {
            require(options.keys.none { it != "toolMode" }) { "Tools-off children cannot select a scope" }
            return buildJsonObject { }
        }
        val local = options["workspaceTools"] as? JsonPrimitive
        require(local != null && !local.isString && local.booleanOrNull != null) {
            "Read-only children must explicitly select workspaceTools as a boolean"
        }
        val rawRefs = if ("mcpRefs" in options) options["mcpRefs"] as? JsonArray else JsonArray(emptyList())
        require(rawRefs != null && rawRefs.size <= 4) { "Select at most four MCP resource servers" }
        val seen = mutableSetOf<String>()
        val refs = rawRefs.map { value ->
            val ref = value as? JsonObject
            require(ref != null && ref.keys == setOf("id", "revision")) { "Expected exact MCP id and revision" }
            val id = text(ref.getValue("id"), "MCP id")
            require(id.isNotBlank() && id.length <= 128 && id.none { it.code < 32 || it.code == 127 } && seen.add(id)) {
                "MCP identities must be bounded, nonblank and distinct"
            }
            val version = text(ref.getValue("revision"), "MCP revision")
            require(revision.matches(version)) { "Invalid MCP configuration revision" }
            buildJsonObject { put("id", id); put("revision", version) }
        }.sortedBy { it.getValue("id").jsonPrimitive.content }
        require(local.boolean || refs.isNotEmpty()) { "Select at least one explicit read-only scope" }
        val scope = if (requireRevision) {
            val value = options["scopeRevision"]?.let { text(it, "scopeRevision") }
            require(value != null && revision.matches(value)) { "A reviewed scopeRevision is required" }
            value
        } else {
            require("scopeRevision" !in options) { "Preview must not supply a scopeRevision" }
            null
        }
        return buildJsonObject {
            put("toolMode", "read_only")
            put("workspaceTools", local.boolean)
            put("mcpRefs", JsonArray(refs))
            if (scope != null) put("scopeRevision", scope)
        }
    }

    /** These helpers consume normalized options; empty selection means no tools, never unrestricted. */
    fun capability(options: JsonObject): String =
        if (options["toolMode"] == JsonPrimitive("read_only")) READ_ONLY else TEXT_ONLY

    fun allowedTools(options: JsonObject): Set<String> = buildSet {
        if (capability(options) != READ_ONLY) return@buildSet
        if ((options["workspaceTools"] as? JsonPrimitive)?.booleanOrNull == true) addAll(listOf("file_list", "file_read"))
        if ((options["mcpRefs"] as? JsonArray)?.isNotEmpty() == true) addAll(listOf("mcp_resources_list", "mcp_resource_read"))
    }

    fun isAllowed(toolName: String, options: JsonObject): Boolean =
        SubagentAllowedTools.isAllowed(toolName, allowedTools(options))

    private fun text(value: JsonElement, label: String): String {
        require(value is JsonPrimitive && value.isString) { "$label must be a string" }
        return value.content
    }
}

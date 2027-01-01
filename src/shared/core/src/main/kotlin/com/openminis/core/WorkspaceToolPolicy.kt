package com.openminis.core

import kotlinx.serialization.json.*

/** Read-only allowlist; approvals and call budgets are enforced by the caller. */
object WorkspaceToolPolicy {
    const val MAX_CALLS = 8
    const val MAX_ROUNDS = 4
    const val APPROVAL_SECONDS = 300

    fun definitions(): JsonArray = buildJsonArray {
        for (name in listOf("file_list", "file_read")) add(buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", name)
                put("description", if (name == "file_list") "List a project-relative directory; empty path lists the root." else "Read a project-relative UTF-8 text file (up to 64 KiB).")
                put("strict", true)
                putJsonObject("parameters") {
                    put("type", "object")
                    putJsonObject("properties") { putJsonObject("path") { put("type", "string") } }
                    putJsonArray("required") { add("path") }
                    put("additionalProperties", false)
                }
            }
        })
    }

    fun path(name: String, arguments: JsonObject): String {
        require(name == "file_list" || name == "file_read") { "Unsupported workspace tool" }
        require(arguments.keys == setOf("path")) { "Expected only a path argument" }
        val value = arguments["path"] as? JsonPrimitive
        require(value != null && value.isString) { "Path must be a string" }
        val path = value.content
        require(path.encodeToByteArray(throwOnInvalidSequence = true).size <= 4096) { "Path exceeds 4096 UTF-8 bytes" }
        require('\u0000' !in path && '\\' !in path && !path.startsWith('/') &&
            !Regex("^[A-Za-z]:").containsMatchIn(path) && path.split('/').none { it == ".." }) { "Only project-relative paths are allowed" }
        require(name != "file_read" || path.isNotEmpty()) { "File path is required" }
        return path
    }

    enum class State { PENDING, APPROVED, DENIED, RUNNING, COMPLETE, ERROR, EXPIRED, CANCELLED, INTERRUPTED }

    fun transition(from: State, to: State): State {
        val allowed = when (from) {
            State.PENDING -> setOf(State.APPROVED, State.DENIED, State.EXPIRED, State.CANCELLED, State.INTERRUPTED)
            State.APPROVED -> setOf(State.RUNNING, State.EXPIRED, State.CANCELLED, State.INTERRUPTED)
            State.RUNNING -> setOf(State.COMPLETE, State.ERROR, State.CANCELLED, State.INTERRUPTED)
            else -> emptySet()
        }
        require(to in allowed) { "Illegal workspace tool state transition" }
        return to
    }
}

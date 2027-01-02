package com.openminis.core

import kotlinx.serialization.json.*

/** Optional high-risk scopes. Definition/validation never grants permission to execute. */
object HostToolPolicy {
    const val MAX_WRITE_BYTES = 32 * 1024
    const val MAX_COMMAND_BYTES = 16 * 1024
    const val MAX_TIMEOUT_SECONDS = 120
    data class Write(val path: String, val content: String, val expectedSha256: String)
    data class Command(val command: String, val timeoutSeconds: Int)
    fun isTool(name: String) = name == "file_write" || name == "shell_execute"
    private fun string(arguments: JsonObject, name: String): String {
        val value = arguments[name] as? JsonPrimitive
        require(value != null && value.isString) { "$name must be a string" }
        return value.content.also { text ->
            try { text.encodeToByteArray(throwOnInvalidSequence = true) }
            catch (_: Exception) { throw IllegalArgumentException("$name must be valid Unicode") }
        }
    }
    fun writeArguments(arguments: JsonObject): Write {
        require(arguments.keys == setOf("path", "content", "expectedSha256")) { "Expected only path, content and expectedSha256" }
        val path = string(arguments, "path")
        WorkspaceToolPolicy.path("file_read", buildJsonObject { put("path", path) })
        require(path.split('/').last().let { it.isNotEmpty() && it != "." } && path.none { it.code < 32 || it.code in 127..159 }) { "A regular project-relative file path is required" }
        val content = string(arguments, "content")
        require(content.encodeToByteArray(throwOnInvalidSequence = true).size <= MAX_WRITE_BYTES) { "Write content exceeds 32 KiB" }
        require(content.none { (it.code < 32 && it !in "\t\r\n") || it.code in 127..159 }) { "Only UTF-8 text may be written" }
        val expected = string(arguments, "expectedSha256")
        require(expected.isEmpty() || Regex("[a-f0-9]{64}").matches(expected)) { "Expected hash must be empty or lowercase SHA-256" }
        return Write(path, content, expected)
    }
    fun commandArguments(arguments: JsonObject): Command {
        require(arguments.keys == setOf("command", "timeoutSeconds")) { "Expected only command and timeoutSeconds" }
        val command = string(arguments, "command")
        require(command.isNotBlank() && '\u0000' !in command && command.encodeToByteArray(throwOnInvalidSequence = true).size <= MAX_COMMAND_BYTES) { "A bounded nonempty command is required" }
        val timeout = arguments["timeoutSeconds"] as? JsonPrimitive
        require(timeout != null && !timeout.isString && timeout.intOrNull in 1..MAX_TIMEOUT_SECONDS) { "Timeout must be an integer from 1 to 120 seconds" }
        return Command(command, timeout.int)
    }
    fun validate(name: String, arguments: JsonObject) {
        when (name) {
            "file_write" -> writeArguments(arguments)
            "shell_execute" -> commandArguments(arguments)
            else -> throw IllegalArgumentException("Unsupported host tool")
        }
    }
    fun definitions(writeTools: Boolean, commandTools: Boolean): JsonArray = buildJsonArray {
        if (writeTools) add(definition("file_write", "Write project-relative UTF-8 text only after separate human approval. Empty expectedSha256 creates a missing file only; otherwise use the exact sha256 from file_read to replace unchanged content. No automatic directory creation. Max 32 KiB.",
            linkedMapOf("path" to scalar("string"), "content" to scalar("string"), "expectedSha256" to scalar("string"))))
        if (commandTools) add(definition("shell_execute", "Execute this exact HOST shell command only after separate high-risk human approval. The project is only the starting directory, NOT a sandbox: commands may change or delete other files or access the network. Noninteractive stdin, bounded output and 1..120 second deadline. Never claim side effects can be undone.",
            linkedMapOf("command" to scalar("string"), "timeoutSeconds" to buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", MAX_TIMEOUT_SECONDS) })))
    }
    private fun scalar(type: String) = buildJsonObject { put("type", type) }
    private fun definition(name: String, description: String, properties: Map<String, JsonObject>) = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", name); put("description", description); put("strict", true)
            putJsonObject("parameters") {
                put("type", "object"); put("properties", JsonObject(properties))
                put("required", JsonArray(properties.keys.map(::JsonPrimitive)))
                put("additionalProperties", false)
            }
        }
    }
}

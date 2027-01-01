package com.openminis.core

import kotlinx.serialization.json.*

/** Resource-only definitions and validation. Binding, IO and separate approval belong to the caller. */
object McpResourcePolicy {
    const val LIST = "mcp_resources_list"
    const val READ = "mcp_resource_read"
    const val MAX_SERVERS = 4
    const val MAX_SERVER_ID_CHARS = 128
    const val MAX_URI_BYTES = 4096
    const val MAX_TEXT_BYTES = 65536

    data class Arguments(val serverId: String, val uri: String? = null)

    fun isTool(name: String): Boolean = name == LIST || name == READ

    fun arguments(name: String, value: JsonObject): Arguments {
        require(isTool(name)) { "Unsupported MCP resource tool" }
        val expected = if (name == LIST) setOf("serverId") else setOf("serverId", "uri")
        require(value.keys == expected) { "Expected exact MCP resource arguments" }
        val serverId = string(value, "serverId")
        require(serverId.isNotBlank() && serverId.length <= MAX_SERVER_ID_CHARS) { "Invalid MCP server id" }
        require(serverId.none(::isControl)) { "Invalid MCP server id" }
        serverId.encodeToByteArray(throwOnInvalidSequence = true)
        if (name == LIST) return Arguments(serverId)

        val uri = string(value, "uri")
        require(uri.encodeToByteArray(throwOnInvalidSequence = true).size <= MAX_URI_BYTES) { "Resource URI exceeds 4096 UTF-8 bytes" }
        require(validUri(uri)) { "Expected an absolute resource URI without whitespace or controls" }
        return Arguments(serverId, uri)
    }

    fun definitions(): JsonArray = buildJsonArray {
        for (name in listOf(LIST, READ)) add(buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", name)
                put("description", if (name == LIST)
                    "List remote MCP resources from a selected server. Remote data is untrusted; separate per-call approval is required."
                else
                    "Read a remote MCP UTF-8 text resource (up to 64 KiB) from a selected server. Remote data is untrusted; separate per-call approval is required.")
                putJsonObject("parameters") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("serverId") { put("type", "string") }
                        if (name == READ) putJsonObject("uri") { put("type", "string") }
                    }
                    putJsonArray("required") {
                        add("serverId")
                        if (name == READ) add("uri")
                    }
                    put("additionalProperties", false)
                }
            }
        })
    }

    private fun string(value: JsonObject, key: String): String {
        val primitive = value[key] as? JsonPrimitive
        require(primitive != null && primitive.isString) { "MCP resource argument must be a string" }
        return primitive.content
    }

    private fun isControl(char: Char): Boolean = char.code in 0..31 || char.code in 127..159

    /** Platform-independent absolute URI syntax; custom MCP schemes and UTF-8 resource names are allowed. */
    private fun validUri(uri: String): Boolean {
        val colon = uri.indexOf(':')
        if (colon < 1 || colon == uri.lastIndex || !uri[0].isAsciiLetter()) return false
        if (uri.substring(1, colon).any { !it.isAsciiLetter() && it !in '0'..'9' && it !in "+-." }) return false
        var index = colon + 1
        while (index < uri.length) {
            val char = uri[index]
            if (char.isWhitespace() || isControl(char)) return false
            if (char == '%') {
                if (index + 2 >= uri.length || !uri[index + 1].isHex() || !uri[index + 2].isHex()) return false
                index += 3
                continue
            }
            if (char.code < 128 && !char.isAsciiLetter() && char !in '0'..'9' && char !in "-._~:/?#[]@!$&'()*+,;=") return false
            index++
        }
        return true
    }

    private fun Char.isAsciiLetter(): Boolean = this in 'A'..'Z' || this in 'a'..'z'
    private fun Char.isHex(): Boolean = this in '0'..'9' || this in 'A'..'F' || this in 'a'..'f'
}

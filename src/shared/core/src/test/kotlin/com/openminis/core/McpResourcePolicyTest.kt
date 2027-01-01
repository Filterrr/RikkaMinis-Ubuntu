package com.openminis.core

import kotlinx.serialization.json.*
import kotlin.test.*

class McpResourcePolicyTest {
    private fun list(id: String = "server-1") = buildJsonObject { put("serverId", id) }
    private fun read(uri: String = "docs://project/README", id: String = "server-1") = buildJsonObject {
        put("serverId", id)
        put("uri", uri)
    }

    @Test fun definitionsContainOnlyResourceToolsAndExactStringArguments() {
        val definitions = McpResourcePolicy.definitions().map { it.jsonObject }
        assertEquals(2, definitions.size)
        assertEquals(listOf(McpResourcePolicy.LIST, McpResourcePolicy.READ), definitions.map { it["function"]!!.jsonObject["name"]!!.jsonPrimitive.content })
        for (definition in definitions) {
            assertEquals(JsonPrimitive("function"), definition["type"])
            val function = definition["function"]!!.jsonObject
            val name = function["name"]!!.jsonPrimitive.content
            val keys = if (name == McpResourcePolicy.LIST) setOf("serverId") else setOf("serverId", "uri")
            assertTrue(function["strict"] == null || function["strict"] == JsonPrimitive(false))
            val description = function["description"]!!.jsonPrimitive.content
            assertTrue(description.contains("Remote data"))
            assertTrue(description.contains("separate per-call approval"))
            val parameters = function["parameters"]!!.jsonObject
            assertEquals(JsonPrimitive("object"), parameters["type"])
            assertEquals(JsonPrimitive(false), parameters["additionalProperties"])
            assertEquals(keys, parameters["properties"]!!.jsonObject.keys)
            assertEquals(keys, parameters["required"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
            for (property in parameters["properties"]!!.jsonObject.values) {
                assertEquals(buildJsonObject { put("type", "string") }, property)
            }
        }
        assertEquals(4, McpResourcePolicy.MAX_SERVERS)
        assertEquals(65536, McpResourcePolicy.MAX_TEXT_BYTES)
    }

    @Test fun toolNamesAreAnExactAllowlist() {
        for (name in listOf(McpResourcePolicy.LIST, McpResourcePolicy.READ)) assertTrue(McpResourcePolicy.isTool(name))
        for (name in listOf("", " ", "resources/list", "resources/read", "tools/call", "mcp_tools_call", "file_read", "MCP_RESOURCE_READ", "mcp_resource_read ")) {
            assertFalse(McpResourcePolicy.isTool(name), name)
            assertFailsWith<IllegalArgumentException>(name) { McpResourcePolicy.arguments(name, read()) }
        }
    }

    @Test fun listHasExactlyOneKeyAndReadHasExactlyTwo() {
        assertEquals(McpResourcePolicy.Arguments("server-1"), McpResourcePolicy.arguments(McpResourcePolicy.LIST, list()))
        assertEquals(McpResourcePolicy.Arguments("server-1", "docs://project/README"), McpResourcePolicy.arguments(McpResourcePolicy.READ, read()))
        for (value in listOf(buildJsonObject {}, read(), buildJsonObject { put("id", "server-1") }, buildJsonObject { put("serverId", "server-1"); put("extra", "x") })) {
            assertFailsWith<IllegalArgumentException> { McpResourcePolicy.arguments(McpResourcePolicy.LIST, value) }
        }
        for (value in listOf(buildJsonObject {}, list(), buildJsonObject { put("uri", "docs:x") }, buildJsonObject { put("serverId", "server-1"); put("URI", "docs:x") }, buildJsonObject { put("serverId", "server-1"); put("uri", "docs:x"); put("extra", "x") })) {
            assertFailsWith<IllegalArgumentException> { McpResourcePolicy.arguments(McpResourcePolicy.READ, value) }
        }
    }

    @Test fun everyArgumentRejectsNonStringJsonValues() {
        val invalid = listOf(JsonNull, JsonPrimitive(1), JsonPrimitive(1.5), JsonPrimitive(true), buildJsonObject {}, buildJsonArray {})
        for (value in invalid) {
            assertFailsWith<IllegalArgumentException> { McpResourcePolicy.arguments(McpResourcePolicy.LIST, buildJsonObject { put("serverId", value) }) }
            assertFailsWith<IllegalArgumentException> { McpResourcePolicy.arguments(McpResourcePolicy.READ, buildJsonObject { put("serverId", value); put("uri", "docs:x") }) }
            assertFailsWith<IllegalArgumentException> { McpResourcePolicy.arguments(McpResourcePolicy.READ, buildJsonObject { put("serverId", "server-1"); put("uri", value) }) }
        }
        assertEquals("123", McpResourcePolicy.arguments(McpResourcePolicy.LIST, list("123")).serverId)
    }

    @Test fun serverIdsAreNonblankBoundedUtf8AndNotNormalized() {
        for (id in listOf("", " ", "\t", "\n", "\u00a0", "\u3000", "x".repeat(129))) {
            for (name in listOf(McpResourcePolicy.LIST, McpResourcePolicy.READ)) {
                assertFailsWith<IllegalArgumentException> { McpResourcePolicy.arguments(name, if (name == McpResourcePolicy.LIST) list(id) else read(id = id)) }
            }
        }
        for (id in listOf("x".repeat(128), "界".repeat(128), "🦊".repeat(64), " server id ")) {
            assertEquals(id, McpResourcePolicy.arguments(McpResourcePolicy.LIST, list(id)).serverId)
            assertEquals(id, McpResourcePolicy.arguments(McpResourcePolicy.READ, read(id = id)).serverId)
        }
    }

    @Test fun rejectsMalformedUnicodeInEveryStringArgument() {
        for (invalid in listOf("\uD800", "\uDC00", "\uD800x", "x\uDFFF", "\uD800\uD800")) {
            assertFails { McpResourcePolicy.arguments(McpResourcePolicy.LIST, list(invalid)) }
            assertFails { McpResourcePolicy.arguments(McpResourcePolicy.READ, read(id = invalid)) }
            assertFails { McpResourcePolicy.arguments(McpResourcePolicy.READ, read("docs:$invalid")) }
        }
    }

    @Test fun rejectsAllC0AndC1ControlsInIdsAndUris() {
        for (code in (0..31) + (127..159)) {
            val control = code.toChar()
            assertFailsWith<IllegalArgumentException>("id control $code") { McpResourcePolicy.arguments(McpResourcePolicy.LIST, list("s${control}1")) }
            assertFailsWith<IllegalArgumentException>("read id control $code") { McpResourcePolicy.arguments(McpResourcePolicy.READ, read(id = "s${control}1")) }
            assertFailsWith<IllegalArgumentException>("uri control $code") { McpResourcePolicy.arguments(McpResourcePolicy.READ, read("docs:a${control}b")) }
        }
    }

    @Test fun acceptsAbsoluteCustomResourceSchemesWithoutNetworkUrlRestrictions() {
        for (uri in listOf("docs://project/README", "urn:example:item", "file:///tmp/example", "git+ssh://host/path", "A.b-c+1:opaque", "https://host/a?q=x#part", "mem:/你好/🦊", "docs:a%20b", "docs:a%2Fb", "docs:/")) {
            assertEquals(uri, McpResourcePolicy.arguments(McpResourcePolicy.READ, read(uri)).uri)
        }
    }

    @Test fun rejectsRelativeBlankMalformedAndWhitespaceUris() {
        for (uri in listOf("", " ", "docs:", ":x", "relative/path", "/absolute/path", "//host/path", "#fragment", "?query", "1docs:x", "+docs:x", "d_ocs:x", "döcs:x", "docs:a b", " docs:x", "docs:x ", "docs:a\u00a0b", "docs:a\u2003b", "docs:a\u2028b", "docs:a\u3000b", "docs:a\\b", "docs:<x>", "docs:\"x\"", "docs:{x}", "docs:|", "docs:^", "docs:`", "docs:%", "docs:%0", "docs:%gg")) {
            assertFailsWith<IllegalArgumentException>(uri) { McpResourcePolicy.arguments(McpResourcePolicy.READ, read(uri)) }
        }
    }

    @Test fun uriLimitIsUtf8BytesNotCharacterCount() {
        for (uri in listOf("m:" + "x".repeat(4094), "m:" + "é".repeat(2047), "m:" + "界".repeat(1364) + "xx", "m:" + "🦊".repeat(1023) + "xx")) {
            assertEquals(4096, uri.encodeToByteArray().size)
            assertEquals(uri, McpResourcePolicy.arguments(McpResourcePolicy.READ, read(uri)).uri)
            assertFailsWith<IllegalArgumentException> { McpResourcePolicy.arguments(McpResourcePolicy.READ, read(uri + "x")) }
        }
    }
}

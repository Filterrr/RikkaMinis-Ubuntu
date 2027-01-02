package com.openminis.core

import kotlinx.serialization.json.*
import kotlin.test.*

class HostToolPolicyTest {
    private fun write(path: JsonElement = JsonPrimitive("note.txt"), content: JsonElement = JsonPrimitive(""), hash: JsonElement = JsonPrimitive("")) = buildJsonObject { put("path", path); put("content", content); put("expectedSha256", hash) }
    private fun command(text: JsonElement = JsonPrimitive("printf safe"), timeout: JsonElement = JsonPrimitive(10)) = buildJsonObject { put("command", text); put("timeoutSeconds", timeout) }
    @Test fun definitionsAreSelectedExplicitlyAndUseExactStrictSchemas() {
        assertTrue(HostToolPolicy.definitions(false, false).isEmpty())
        assertEquals(listOf("file_write"), HostToolPolicy.definitions(true, false).map { it.jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content })
        assertEquals(listOf("shell_execute"), HostToolPolicy.definitions(false, true).map { it.jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content })
        val definitions = HostToolPolicy.definitions(true, true).map { it.jsonObject["function"]!!.jsonObject }
        assertEquals(listOf("file_write", "shell_execute"), definitions.map { it["name"]!!.jsonPrimitive.content })
        for (d in definitions) {
            assertTrue(d["strict"]!!.jsonPrimitive.boolean)
            val p = d["parameters"]!!.jsonObject
            assertFalse(p["additionalProperties"]!!.jsonPrimitive.boolean)
            assertEquals(p["properties"]!!.jsonObject.keys, p["required"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
        }
        assertTrue(definitions.last()["description"]!!.jsonPrimitive.content.contains("NOT a sandbox"))
    }
    @Test fun knownToolsOnly() {
        assertTrue(HostToolPolicy.isTool("file_write")); assertTrue(HostToolPolicy.isTool("shell_execute"))
        for (name in listOf("file_read", "shell", "FILE_WRITE", "", "mcp_resource_read")) {
            assertFalse(HostToolPolicy.isTool(name)); assertFailsWith<IllegalArgumentException> { HostToolPolicy.validate(name, write()) }
        }
    }
    @Test fun createAndHashPreconditionAcceptExactUnicodeText() {
        val body = "\n<script>quoted text</script>\r\n中文 🐧\t"
        val args = HostToolPolicy.writeArguments(write(content = JsonPrimitive(body)))
        assertEquals(body, args.content); assertEquals("", args.expectedSha256)
        assertEquals("a".repeat(64), HostToolPolicy.writeArguments(write(hash = JsonPrimitive("a".repeat(64)))).expectedSha256)
        assertEquals("a/..safe/你好.txt", HostToolPolicy.writeArguments(write(path = JsonPrimitive("a/..safe/你好.txt"))).path)
    }
    @Test fun rejectsAbsoluteTraversalWindowsPathsAndNonFileNames() {
        for (path in listOf("", ".", "a/.", "a/", "../x", "a/../b", "/etc/passwd", "C:x", "D:/x", "a\\x", "a\u0000b", "a\nb", "a\u007fb"))
            assertFailsWith<IllegalArgumentException>(path) { HostToolPolicy.writeArguments(write(path = JsonPrimitive(path))) }
        assertFailsWith<IllegalArgumentException> { HostToolPolicy.writeArguments(write(path = JsonPrimitive("é".repeat(2049)))) }
    }
    @Test fun rejectsMalformedHashesAndNonStringFields() {
        for (hash in listOf("A".repeat(64), "a".repeat(63), "a".repeat(65), "g".repeat(64), " "))
            assertFailsWith<IllegalArgumentException> { HostToolPolicy.writeArguments(write(hash = JsonPrimitive(hash))) }
        for (bad in listOf<JsonElement>(JsonNull, JsonPrimitive(1), JsonPrimitive(false), buildJsonObject {}, buildJsonArray {})) {
            assertFailsWith<IllegalArgumentException> { HostToolPolicy.writeArguments(write(path = bad)) }
            assertFailsWith<IllegalArgumentException> { HostToolPolicy.writeArguments(write(content = bad)) }
            assertFailsWith<IllegalArgumentException> { HostToolPolicy.writeArguments(write(hash = bad)) }
        }
    }
    @Test fun validatesWriteUtf8ByteBoundsAndInvalidSequences() {
        HostToolPolicy.writeArguments(write(content = JsonPrimitive("中".repeat(10922) + "ab")))
        assertFailsWith<IllegalArgumentException> { HostToolPolicy.writeArguments(write(content = JsonPrimitive("x".repeat(32769)))) }
        for (body in listOf("\u0000", "\u0001", "\u007f", "\u0085", "\ud800", "\udc00"))
            assertFailsWith<IllegalArgumentException> { HostToolPolicy.writeArguments(write(content = JsonPrimitive(body))) }
    }
    @Test fun rejectsMissingUnknownOrNestedArguments() {
        for (a in listOf(JsonObject(write() - "path"), JsonObject(write() + ("overwrite" to JsonPrimitive(true))), JsonObject(write() + ("path" to write()))))
            assertFailsWith<IllegalArgumentException> { HostToolPolicy.writeArguments(a) }
        for (a in listOf(JsonObject(command() - "timeoutSeconds"), JsonObject(command() + ("cwd" to JsonPrimitive("/tmp"))), JsonObject(command() + ("command" to command()))))
            assertFailsWith<IllegalArgumentException> { HostToolPolicy.commandArguments(a) }
    }
    @Test fun commandsAreBoundedExplicitAndNonInteractive() {
        for (n in listOf(1, 120)) assertEquals(n, HostToolPolicy.commandArguments(command(timeout = JsonPrimitive(n))).timeoutSeconds)
        assertEquals("echo first\necho second", HostToolPolicy.commandArguments(command(JsonPrimitive("echo first\necho second"))).command)
        HostToolPolicy.commandArguments(command(JsonPrimitive("x".repeat(16384))))
        for (text in listOf("", "  \n", "a\u0000b", "x".repeat(16385), "中".repeat(5462), "\ud800"))
            assertFailsWith<IllegalArgumentException> { HostToolPolicy.commandArguments(command(JsonPrimitive(text))) }
        for (timeout in listOf<JsonElement>(JsonPrimitive(0), JsonPrimitive(121), JsonPrimitive(-1), JsonPrimitive(1.5), JsonPrimitive("1"), JsonPrimitive(true), JsonNull, buildJsonObject {}))
            assertFailsWith<IllegalArgumentException> { HostToolPolicy.commandArguments(command(timeout = timeout)) }
    }
}

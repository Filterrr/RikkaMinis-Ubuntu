package com.openminis.core

import com.openminis.app.tools.SubagentAllowedTools
import kotlinx.serialization.json.*
import kotlin.test.*

class ExplicitSubagentToolPolicyTest {
    private val hash = "a".repeat(64)
    private fun ref(id: String, revision: String = hash): JsonObject = buildJsonObject { put("id", id); put("revision", revision) }
    private fun options(local: Boolean = true, refs: List<JsonElement> = emptyList(), start: Boolean = true): JsonObject = buildJsonObject {
        put("toolMode", "read_only"); put("workspaceTools", local); put("mcpRefs", JsonArray(refs))
        if (start) put("scopeRevision", hash)
    }
    private fun JsonObject.with(vararg fields: Pair<String, JsonElement>): JsonObject = JsonObject(this + fields)

    @Test fun legacyOffAndExplicitOffBothNormalizeToNoCapability() {
        for (input in listOf(buildJsonObject {}, buildJsonObject { put("toolMode", "off") })) {
            val normalized = ExplicitSubagentToolPolicy.normalize(input)
            assertTrue(normalized.isEmpty())
            assertEquals(ExplicitSubagentToolPolicy.TEXT_ONLY, ExplicitSubagentToolPolicy.capability(normalized))
            assertTrue(ExplicitSubagentToolPolicy.allowedTools(normalized).isEmpty())
            for (tool in listOf("file_list", "file_read", "mcp_resource_read", "shell_execute", "spawn_agent"))
                assertFalse(ExplicitSubagentToolPolicy.isAllowed(tool, normalized))
        }
    }

    @Test fun readOnlyHasNoImplicitLocalScopeAndRequiresAnActualSelection() {
        for (bad in listOf(
            JsonObject(options() - "workspaceTools"), options().with("workspaceTools" to JsonNull),
            options().with("workspaceTools" to JsonPrimitive("true")), options().with("workspaceTools" to JsonPrimitive(1)),
            options(false), options(false).with("mcpRefs" to JsonNull))) {
            assertFailsWith<IllegalArgumentException> { ExplicitSubagentToolPolicy.normalize(bad) }
        }
        val local = ExplicitSubagentToolPolicy.normalize(options())
        assertEquals(setOf("file_list", "file_read"), ExplicitSubagentToolPolicy.allowedTools(local))
        val remote = ExplicitSubagentToolPolicy.normalize(options(false, listOf(ref("remote"))))
        assertEquals(setOf("mcp_resources_list", "mcp_resource_read"), ExplicitSubagentToolPolicy.allowedTools(remote))
        val both = ExplicitSubagentToolPolicy.normalize(options(true, listOf(ref("remote"))))
        assertEquals(setOf("file_list", "file_read", "mcp_resources_list", "mcp_resource_read"), ExplicitSubagentToolPolicy.allowedTools(both))
        assertEquals(ExplicitSubagentToolPolicy.READ_ONLY, ExplicitSubagentToolPolicy.capability(both))
    }

    @Test fun evenFalseHostOrInheritanceFieldsAreNotPermissions() {
        for (key in listOf("writeTools", "commandTools", "contextRefs", "attachments", "inheritHistory", "spawn_agent", "allowedTools"))
            for (value in listOf(JsonPrimitive(false), JsonNull, JsonArray(emptyList())))
                assertFailsWith<IllegalArgumentException>("$key=$value") {
                    ExplicitSubagentToolPolicy.normalize(options().with(key to value))
                }
        for (mode in listOf(JsonPrimitive("approved"), JsonPrimitive("READ_ONLY"), JsonPrimitive(true), JsonNull))
            assertFailsWith<IllegalArgumentException> { ExplicitSubagentToolPolicy.normalize(options().with("toolMode" to mode)) }
    }

    @Test fun offCannotCarryLatentSelectionsOrRevision() {
        for (field in ExplicitSubagentToolPolicy.FIELDS - "toolMode")
            assertFailsWith<IllegalArgumentException> {
                ExplicitSubagentToolPolicy.normalize(buildJsonObject { put("toolMode", "off"); put(field, JsonNull) })
            }
    }

    @Test fun admissionNeedsRevisionAndPreviewRejectsIt() {
        val preview = options(start = false)
        assertFailsWith<IllegalArgumentException> { ExplicitSubagentToolPolicy.normalize(preview) }
        assertEquals(preview, ExplicitSubagentToolPolicy.normalize(preview, requireRevision = false))
        assertFailsWith<IllegalArgumentException> { ExplicitSubagentToolPolicy.normalize(options(), requireRevision = false) }
        for (value in listOf(JsonNull, JsonPrimitive(false), JsonPrimitive(hash.uppercase()), JsonPrimitive("a".repeat(63)), JsonPrimitive("")))
            assertFailsWith<IllegalArgumentException> { ExplicitSubagentToolPolicy.normalize(options().with("scopeRevision" to value)) }
    }

    @Test fun mcpRefsAreStrictBoundedDistinctAndCanonicallyOrdered() {
        val sorted = ExplicitSubagentToolPolicy.normalize(options(false, listOf(ref("b"), ref("a"))))
        val reversed = ExplicitSubagentToolPolicy.normalize(options(false, listOf(ref("a"), ref("b"))))
        assertEquals(sorted, reversed)
        assertEquals(listOf("a", "b"), sorted.getValue("mcpRefs").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        val bad = listOf<JsonElement>(JsonNull, JsonPrimitive("bad"), JsonObject(ref("one") + ("url" to JsonPrimitive("https://other"))),
            ref(""), ref(" "), ref("x".repeat(129)), ref("line\nfeed"), ref("nul\u0000byte"), ref("x", "bad"),
            ref("x", hash.uppercase()), JsonObject(ref("x") - "revision"), ref("x").with("id" to JsonPrimitive(3)))
        for (value in bad) assertFailsWith<IllegalArgumentException>(value.toString()) {
            ExplicitSubagentToolPolicy.normalize(options(false, listOf(value)))
        }
        assertFailsWith<IllegalArgumentException> { ExplicitSubagentToolPolicy.normalize(options(false, listOf(ref("same"), ref("same")))) }
        assertFailsWith<IllegalArgumentException> { ExplicitSubagentToolPolicy.normalize(options(false, (1..5).map { ref("r$it") })) }
        assertFailsWith<IllegalArgumentException> { ExplicitSubagentToolPolicy.normalize(options().with("mcpRefs" to JsonPrimitive("[]"))) }
    }

    @Test fun omittedMcpArrayHasTheSameCanonicalFingerprintShape() {
        val base = options()
        assertEquals(base, ExplicitSubagentToolPolicy.normalize(JsonObject(base - "mcpRefs")))
        assertEquals(base, ExplicitSubagentToolPolicy.normalize(base))
    }

    @Test fun commonRuntimeGateDeniesHostUnknownRecursiveAndOutsideSelection() {
        val local = ExplicitSubagentToolPolicy.normalize(options())
        for (name in listOf("file_write", "shell_execute", "spawn_agent", "join_subagents", "memory_get", "http_request", "mcp_resource_read", "not_a_tool"))
            assertFalse(ExplicitSubagentToolPolicy.isAllowed(name, local), name)
        for (name in listOf("file_list", "file_read")) assertTrue(ExplicitSubagentToolPolicy.isAllowed(name, local))
        assertFalse(SubagentAllowedTools.isAllowed("file_read", ExplicitSubagentToolPolicy.allowedTools(local), setOf("file_read")))
        assertFalse(SubagentAllowedTools.isAllowed("file_read", emptySet()))
        assertTrue(SubagentAllowedTools.isAllowed("file_read", null)) // Android's existing unrestricted-layer semantics stay unchanged.
    }
}

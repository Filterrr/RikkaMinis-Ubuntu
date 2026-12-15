package com.openminis.app.tools

import com.openminis.app.data.model.SubAgentDefinition
import com.openminis.app.data.model.SubAgentLimits
import com.openminis.app.data.model.SubAgentRoster
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.tools.SubagentRoleTransfer.Failure
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SubagentRoleTransferTest {
    private val source = SubAgentDefinition(
        id = "private-id", name = "Reviewer", description = "Read-only review",
        instructions = "Report risks\nNo mutations", modelGroupId = "group",
        thinkingLevelOverride = ThinkingLevel.HIGH,
        allowedTools = listOf("file_read", "mcp__remote__inspect"),
        disallowedTools = listOf("shell_execute"), maxMinutes = 7, maxTokens = 12345,
        sortOrder = 3, updatedAt = 12,
    )
    private fun envelope() = Json.parseToJsonElement(SubagentRoleTransfer.encode(source)).jsonObject
    private fun edited(vararg changes: Pair<String, JsonElement>, remove: String? = null): String {
        val root = envelope().toMutableMap()
        val role = root.getValue("role").jsonObject.toMutableMap()
        changes.forEach { role[it.first] = it.second }
        remove?.let { role.remove(it) }
        root["role"] = JsonObject(role)
        return JsonObject(root).toString()
    }
    private fun decode(text: String) = SubagentRoleTransfer.decode(text, emptyList(), setOf("group"), 99)
    private fun rejects(reason: Failure, action: () -> Unit) {
        try { action(); fail("Expected $reason") }
        catch (e: SubagentRoleTransfer.TransferException) { assertEquals(reason, e.reason) }
    }
    private fun rejectsRole(text: String) = rejects(Failure.INVALID_ROLE) { decode(text) }

    @Test fun roundTripPreservesEveryRestrictionAndReplacesIdentity() {
        val result = decode(SubagentRoleTransfer.encode(source))
        val actual = result.definition
        assertFalse(result.modelGroupReset)
        assertNotEquals(source.id, actual.id)
        assertEquals(source.copy(id = actual.id, updatedAt = 99, sortOrder = 0, maxTokens = 0L), actual)
        assertFalse(actual.isBuiltIn)
    }

    @Test fun exportsExactlyThePortableEnvelopeAndFields() {
        val root = envelope()
        assertEquals(setOf("format", "version", "role"), root.keys)
        assertEquals("minis-subagent-role", root.getValue("format").jsonPrimitive.content)
        assertEquals("1", root.getValue("version").jsonPrimitive.content)
        assertEquals(setOf("name", "description", "instructions", "modelGroupId",
            "thinkingLevelOverride", "allowedTools", "disallowedTools", "maxMinutes", "maxTokens"),
            root.getValue("role").jsonObject.keys)
        assertEquals("high", root.getValue("role").jsonObject.getValue("thinkingLevelOverride").jsonPrimitive.content)
        assertEquals("0", root.getValue("role").jsonObject.getValue("maxTokens").jsonPrimitive.content)
        val defaults = source.copy(modelGroupId = null, thinkingLevelOverride = null,
            allowedTools = null, disallowedTools = emptyList(), maxMinutes = 0, maxTokens = 0)
        val actual = decode(SubagentRoleTransfer.encode(defaults)).definition
        assertNull(actual.allowedTools)
        assertEquals(emptyList<String>(), actual.disallowedTools)
        assertEquals(0L, actual.maxTokens)
    }

    @Test fun builtInCanExportButCannotImportProtectionFlags() {
        val builtIn = SubAgentDefinition.makeBuiltIn()
        val result = SubagentRoleTransfer.decode(SubagentRoleTransfer.encode(builtIn), listOf(builtIn), emptySet(), 45)
        assertFalse(result.definition.isBuiltIn)
        assertNotEquals(SubAgentDefinition.BUILT_IN_ID, result.definition.id)
        assertEquals("General_Sub_Agent_copy", result.definition.name)
        for (key in listOf("id", "isBuiltIn", "sortOrder", "updatedAt", "futureRestriction")) {
            rejectsRole(edited(key to JsonPrimitive(true)))
        }
    }

    @Test fun missingModelGroupIsTheOnlyReset() {
        val result = SubagentRoleTransfer.decode(SubagentRoleTransfer.encode(source), emptyList(), emptySet(), 99)
        assertTrue(result.modelGroupReset)
        assertNull(result.definition.modelGroupId)
        assertEquals(source.allowedTools, result.definition.allowedTools)
        assertEquals(source.disallowedTools, result.definition.disallowedTools)
        assertEquals(ThinkingLevel.HIGH, result.definition.thinkingLevelOverride)
        assertFalse(decode(SubagentRoleTransfer.encode(source.copy(modelGroupId = null))).modelGroupReset)
    }

    @Test fun duplicateUsesFoldedUniqueNamesAndDoesNotMutateSource() {
        val existing = listOf(source, source.copy(id = "2", name = "Réviewer_COPY"),
            source.copy(id = "3", name = "reviewer_copy_2"))
        val copy = SubagentRoleTransfer.duplicate(source, existing, 88)
        assertEquals("Reviewer_copy_3", copy.name)
        assertEquals(88L, copy.updatedAt)
        assertEquals(3, copy.sortOrder)
        assertFalse(copy.id in existing.map { it.id })
        assertEquals("private-id", source.id)
        assertEquals("Reviewer", source.name)
        assertEquals(source.allowedTools, copy.allowedTools)
        assertEquals(0L, copy.maxTokens)
        assertEquals(copy.name, SubagentRoleTransfer.decode(SubagentRoleTransfer.encode(source), existing, setOf("group"), 88).definition.name)
    }

    @Test fun unicodeNamesAndLongCopySuffixStayBounded() {
        val long = source.copy(name = "调".repeat(40))
        val first = SubagentRoleTransfer.duplicate(long, emptyList())
        val second = SubagentRoleTransfer.duplicate(long, listOf(first.copy(name = first.name.uppercase())))
        assertEquals(40, first.name.length)
        assertEquals(40, second.name.length)
        assertTrue(second.name.endsWith("_copy_2"))
        assertFalse(SubAgentRoster.nameConflict(second.name, listOf(first), null))
        val astral = source.copy(name = "\uD801\uDC00".repeat(20))
        val copy = SubagentRoleTransfer.duplicate(astral, emptyList())
        assertTrue(copy.name.length <= 40)
        assertNotNull(decode(SubagentRoleTransfer.encode(copy)).definition)
    }

    @Test fun everyImportedOrDuplicatedNameIsAnEditorSaveableIdentifier() {
        for (name in listOf("General Sub Agent", "Réviewer", "调研员", "123 task", "---",
            "name.with/slashes", "e\u0301quipe", "\uD801\uDC00".repeat(20))) {
            val input = source.copy(name = name)
            val decoded = decode(SubagentRoleTransfer.encode(input)).definition
            val copied = SubagentRoleTransfer.duplicate(input, listOf(decoded))
            for (draft in listOf(decoded, copied)) {
                assertTrue("Not editor-saveable: ${draft.name}", SubAgentRoster.isValidName(draft.name))
                assertTrue(draft.name.length <= SubAgentLimits.NAME_MAX_LENGTH)
            }
            assertFalse(SubAgentRoster.nameConflict(copied.name, listOf(decoded), null))
        }
        // Normalisation can create a collision even when the wire name did not collide.
        val occupied = source.copy(id = "occupied", name = "General_Sub_Agent")
        val imported = SubagentRoleTransfer.decode(
            SubagentRoleTransfer.encode(source.copy(name = "General Sub Agent")),
            listOf(occupied), setOf("group"), 42,
        ).definition
        assertEquals("General_Sub_Agent_copy", imported.name)
        assertTrue(SubAgentRoster.isValidName(imported.name))
    }

    @Test fun rosterFullFailsWithoutDroppingAnyExistingRow() {
        val full = List(10) { source.copy(id = "id$it", name = "Role$it") }
        rejects(Failure.ROSTER_FULL) { SubagentRoleTransfer.duplicate(source, full) }
        rejects(Failure.ROSTER_FULL) { SubagentRoleTransfer.decode(SubagentRoleTransfer.encode(source), full, emptySet()) }
        assertNotNull(SubagentRoleTransfer.duplicate(source, full.take(9)))
        val a = SubagentRoleTransfer.duplicate(source, emptyList())
        val b = SubagentRoleTransfer.duplicate(source, listOf(a))
        assertNotEquals(a.id, b.id)
    }

    @Test fun unknownVersionAndInvalidEnvelopeAreTyped() {
        val root = envelope().toMutableMap()
        root["version"] = JsonPrimitive(2)
        rejects(Failure.UNSUPPORTED_VERSION) { decode(JsonObject(root).toString()) }
        for (version in listOf(JsonPrimitive("1"), JsonPrimitive(1.0), JsonNull, JsonPrimitive(true))) {
            root["version"] = version
            rejects(Failure.INVALID_FORMAT) { decode(JsonObject(root).toString()) }
        }
        for (text in listOf("", "[]", "null", "{}", "{", SubagentRoleTransfer.encode(source) + "{}")) {
            rejects(Failure.INVALID_FORMAT) { decode(text) }
        }
        root["version"] = JsonPrimitive(1)
        root["format"] = JsonPrimitive("other")
        rejects(Failure.INVALID_FORMAT) { decode(JsonObject(root).toString()) }
        root["format"] = JsonPrimitive("minis-subagent-role")
        root["extra"] = JsonPrimitive(true)
        rejects(Failure.INVALID_FORMAT) { decode(JsonObject(root).toString()) }
    }

    @Test fun rejectsMissingFieldsRatherThanDroppingRestrictions() {
        for (key in envelope().getValue("role").jsonObject.keys) rejectsRole(edited(remove = key))
    }

    @Test fun rejectsWrongPrimitiveTypes() {
        for (key in listOf("name", "description", "instructions", "modelGroupId", "thinkingLevelOverride")) {
            for (value in listOf(JsonPrimitive(123), JsonPrimitive(false), JsonArray(emptyList()), JsonObject(emptyMap()))) {
                rejectsRole(edited(key to value))
            }
        }
        for (key in listOf("maxMinutes", "maxTokens")) {
            for (value in listOf(JsonPrimitive("7"), JsonPrimitive(1.5), JsonPrimitive(true), JsonNull,
                JsonPrimitive("999999999999999999999"))) rejectsRole(edited(key to value))
        }
        for (legacy in listOf(Long.MIN_VALUE, -1L, 0L, 2_000_001L, Long.MAX_VALUE)) {
            assertEquals(0L, decode(edited("maxTokens" to JsonPrimitive(legacy))).definition.maxTokens)
        }
        rejectsRole(edited("name" to JsonNull))
        rejectsRole(edited("instructions" to JsonNull))
        rejectsRole(edited("disallowedTools" to JsonNull))
    }

    @Test fun rejectsBlankAndOversizedTextAndUnknownThinking() {
        for (name in listOf("", "  ", "x".repeat(41), "bad\nname", "\u0301")) rejectsRole(edited("name" to JsonPrimitive(name)))
        for (description in listOf("", "  ", "x".repeat(201))) rejectsRole(edited("description" to JsonPrimitive(description)))
        rejectsRole(edited("instructions" to JsonPrimitive("x".repeat(4001))))
        rejectsRole(edited("modelGroupId" to JsonPrimitive("")))
        rejectsRole(edited("modelGroupId" to JsonPrimitive("x".repeat(257))))
        rejectsRole(edited("thinkingLevelOverride" to JsonPrimitive("future-level")))
        assertEquals(ThinkingLevel.HIGH, decode(edited("thinkingLevelOverride" to JsonPrimitive("HIGH"))).definition.thinkingLevelOverride)
    }

    @Test fun roleMinutesRemainBoundedButLegacyTokensAreIgnored() {
        for (minutes in listOf(-1, 121)) rejectsRole(edited("maxMinutes" to JsonPrimitive(minutes)))
        for (tokens in listOf(Long.MIN_VALUE, -1L, 0L, 2_000_001L, Long.MAX_VALUE)) {
            val legacy = source.copy(maxTokens = tokens)
            val encoded = SubagentRoleTransfer.encode(legacy)
            val role = Json.parseToJsonElement(encoded).jsonObject.getValue("role").jsonObject
            assertEquals(JsonPrimitive(0), role.getValue("maxTokens"))
            assertEquals(0L, decode(edited("maxTokens" to JsonPrimitive(tokens))).definition.maxTokens)
            assertEquals(0L, SubagentRoleTransfer.duplicate(legacy, emptyList()).maxTokens)
            assertEquals(tokens, legacy.maxTokens)
        }
        val maximum = source.copy(maxMinutes = 120, maxTokens = 2_000_000,
            name = "x".repeat(40), description = "x".repeat(200), instructions = "x".repeat(4000))
        val actual = decode(SubagentRoleTransfer.encode(maximum)).definition
        assertEquals(120, actual.maxMinutes)
        assertEquals(0L, actual.maxTokens)
    }

    @Test fun legacyTokensStillRequireStrictJsonLongSyntax() {
        val encoded = SubagentRoleTransfer.encode(source)
        for (raw in listOf("9223372036854775808", "-9223372036854775809", "1.0", "1e3",
            "+1", "01", "-01", "true", "null", "[]", "{}")) {
            val text = encoded.replace("\"maxTokens\":0", "\"maxTokens\":$raw")
            assertNotEquals("Fixture must change for $raw", encoded, text)
            try { decode(text); fail("Accepted invalid Long: $raw") }
            catch (e: SubagentRoleTransfer.TransferException) {
                assertTrue(e.reason == Failure.INVALID_FORMAT || e.reason == Failure.INVALID_ROLE)
            }
        }
    }

    @Test fun toolRestrictionsAreNeverTrimmedDroppedOrWidened() {
        rejectsRole(edited("allowedTools" to JsonArray(emptyList())))
        for (key in listOf("allowedTools", "disallowedTools")) {
            for (value in listOf<JsonElement>(JsonPrimitive("file_read"), JsonObject(emptyMap()),
                JsonArray(listOf(JsonPrimitive(1))), JsonArray(listOf(JsonNull)),
                JsonArray(List(65) { JsonPrimitive("tool$it") }),
                JsonArray(listOf(JsonPrimitive("file_read"), JsonPrimitive("file_read"))))) {
                rejectsRole(edited(key to value))
            }
            for (tool in listOf("", " ", " file_read", "file_read ", "file read", "*", "a".repeat(257), "x\n")) {
                rejectsRole(edited(key to JsonArray(listOf(JsonPrimitive(tool)))))
            }
        }
        val remote = source.copy(allowedTools = listOf("mcp__remote__new_tool"),
            disallowedTools = listOf("future_tool"))
        val actual = decode(SubagentRoleTransfer.encode(remote)).definition
        assertEquals(remote.allowedTools, actual.allowedTools)
        assertEquals(remote.disallowedTools, actual.disallowedTools)
    }

    @Test fun validatesEncodeAndDuplicateToo() {
        for (bad in listOf(source.copy(allowedTools = emptyList()),
            source.copy(description = ""), source.copy(disallowedTools = listOf(" bad")))) {
            rejects(Failure.INVALID_ROLE) { SubagentRoleTransfer.encode(bad) }
            rejects(Failure.INVALID_ROLE) { SubagentRoleTransfer.duplicate(bad, emptyList()) }
        }
    }

    @Test fun utf8ByteLimitIncludesEnvelopeAndWhitespace() {
        val encoded = SubagentRoleTransfer.encode(source)
        val bytes = encoded.toByteArray(Charsets.UTF_8).size
        val atLimit = encoded + " ".repeat(SubagentRoleTransfer.MAX_BYTES - bytes)
        assertNotNull(decode(atLimit))
        rejects(Failure.TOO_LARGE) { decode(atLimit + " ") }
        val oversized = "中".repeat(22_000)
        assertTrue(oversized.length < SubagentRoleTransfer.MAX_BYTES)
        rejects(Failure.TOO_LARGE) { decode(oversized) }
        val ascii = " ".repeat(SubagentRoleTransfer.MAX_BYTES + 1)
        rejects(Failure.TOO_LARGE) { decode(ascii) }
    }

    @Test fun malformedInputNeverLeaksUntypedParserErrors() {
        val random = java.util.Random(20261207)
        val alphabet = "{}[],:\\\"\\\\012xtrue null\n\t"
        repeat(1000) {
            val text = buildString {
                repeat(random.nextInt(100)) { append(alphabet[random.nextInt(alphabet.length)]) }
            }
            rejects(Failure.INVALID_FORMAT) { decode(text) }
        }
    }

    @Test fun duplicateKeysDeepNestingAndMalformedUnicodeFailClosed() {
        val encoded = SubagentRoleTransfer.encode(source)
        for (text in listOf(
            encoded.replace("\"version\":1", "\"version\":2,\"version\":1"),
            encoded.replace("\"maxTokens\":0", "\"maxTokens\":1,\"maxTokens\":0"),
            encoded.replace("\"name\":", "\"na\\u006de\":\"intruder\",\"name\":"),
            "[".repeat(500) + "]".repeat(500),
            encoded.replace("Reviewer", "\\uD800"),
            encoded.replace("Reviewer", "Reviewer\n"),
            encoded.replace("Reviewer", "Reviewer\t"),
        )) {
            try { decode(text); fail("Accepted malformed input") }
            catch (e: SubagentRoleTransfer.TransferException) {
                assertTrue(e.reason == Failure.INVALID_FORMAT || e.reason == Failure.INVALID_ROLE)
            }
        }
        rejects(Failure.INVALID_FORMAT) { decode(encoded + '\uD800') }
        // Braces/colons/quotes in ordinary prompt strings must not confuse the structural guard.
        val tricky = source.copy(instructions = "{\"name\":\"one\",\"name\":\"two\"} [ ] \\")
        assertEquals(tricky.instructions, decode(SubagentRoleTransfer.encode(tricky)).definition.instructions)
    }
}

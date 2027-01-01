package com.openminis.core

import kotlinx.serialization.json.*
import kotlin.test.*

class WorkspaceToolPolicyTest {
    private fun args(path: String) = buildJsonObject { put("path", path) }

    @Test fun definitionsAreStrictAndReadOnly() {
        val definitions = WorkspaceToolPolicy.definitions().map { it.jsonObject["function"]!!.jsonObject }
        assertEquals(listOf("file_list", "file_read"), definitions.map { it["name"]!!.jsonPrimitive.content })
        for (definition in definitions) {
            assertEquals(JsonPrimitive(true), definition["strict"])
            val parameters = definition["parameters"]!!.jsonObject
            assertEquals(setOf("path"), parameters["properties"]!!.jsonObject.keys)
            assertEquals(buildJsonArray { add("path") }, parameters["required"])
            assertEquals(JsonPrimitive(false), parameters["additionalProperties"])
        }
        assertEquals(8, WorkspaceToolPolicy.MAX_CALLS)
        assertEquals(4, WorkspaceToolPolicy.MAX_ROUNDS)
        assertEquals(300, WorkspaceToolPolicy.APPROVAL_SECONDS)
    }

    @Test fun rejectsTraversalAbsoluteWindowsAndNulPaths() {
        for (path in listOf("..", "a/../b", "../secret", "/etc/passwd", "//server/share", "C:/file", "c:file", "C:\\file", "a\\b", "\\\\host\\share", "a\u0000b")) {
            for (name in listOf("file_list", "file_read")) assertFailsWith<IllegalArgumentException>(path) { WorkspaceToolPolicy.path(name, args(path)) }
        }
        assertEquals("a/..safe/你好.txt", WorkspaceToolPolicy.path("file_read", args("a/..safe/你好.txt")))
    }

    @Test fun validatesNamesExactKeysTypesAndEmptyPaths() {
        for (name in listOf("file_write", "terminal", "network", "FILE_READ", "")) assertFailsWith<IllegalArgumentException> { WorkspaceToolPolicy.path(name, args("x")) }
        for (arguments in listOf(buildJsonObject {}, buildJsonObject { put("path", "x"); put("extra", "no") },
            buildJsonObject { put("path", 1) }, buildJsonObject { put("path", true) },
            buildJsonObject { put("path", JsonNull) }, buildJsonObject { putJsonArray("path") {} },
            buildJsonObject { putJsonObject("path") {} })) {
            assertFailsWith<IllegalArgumentException> { WorkspaceToolPolicy.path("file_read", arguments) }
        }
        assertEquals("", WorkspaceToolPolicy.path("file_list", args("")))
        assertFailsWith<IllegalArgumentException> { WorkspaceToolPolicy.path("file_read", args("")) }
        assertEquals("x".repeat(4096), WorkspaceToolPolicy.path("file_read", args("x".repeat(4096))))
        assertFailsWith<IllegalArgumentException> { WorkspaceToolPolicy.path("file_read", args("x".repeat(4097))) }
        assertEquals("é".repeat(2048), WorkspaceToolPolicy.path("file_read", args("é".repeat(2048))))
        assertFailsWith<IllegalArgumentException> { WorkspaceToolPolicy.path("file_read", args("é".repeat(2049))) }
        assertFails { WorkspaceToolPolicy.path("file_read", args("\uD800")) }
    }

    @Test fun everyStatePairHasExactlyTheAgreedTransition() {
        val allowed = mapOf(
            WorkspaceToolPolicy.State.PENDING to setOf("APPROVED", "DENIED", "EXPIRED", "CANCELLED", "INTERRUPTED"),
            WorkspaceToolPolicy.State.APPROVED to setOf("RUNNING", "EXPIRED", "CANCELLED", "INTERRUPTED"),
            WorkspaceToolPolicy.State.RUNNING to setOf("COMPLETE", "ERROR", "CANCELLED", "INTERRUPTED")
        )
        for (from in WorkspaceToolPolicy.State.entries) for (to in WorkspaceToolPolicy.State.entries) {
            if (to.name in allowed[from].orEmpty()) assertEquals(to, WorkspaceToolPolicy.transition(from, to))
            else assertFailsWith<IllegalArgumentException>("$from -> $to") { WorkspaceToolPolicy.transition(from, to) }
        }
    }
}

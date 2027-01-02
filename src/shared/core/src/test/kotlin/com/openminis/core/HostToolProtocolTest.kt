package com.openminis.core

import com.openminis.app.data.model.ThinkingLevel
import kotlinx.serialization.json.*
import kotlin.test.*

/** Keep encoded host payload admission separate from actual filesystem/command authorization. */
class HostToolProtocolTest {
    private fun write(content: String) = buildJsonObject {
        put("path", "note.txt"); put("content", content); put("expectedSha256", "")
    }
    private fun command(content: String) = buildJsonObject { put("command", content); put("timeoutSeconds", 1) }
    private fun oai(c: ToolProtocol.Collector, id: String, name: String, raw: String, index: Int = 0) {
        c.accept(buildJsonObject { putJsonArray("choices") { add(buildJsonObject {
            put("index", 0); putJsonObject("delta") { putJsonArray("tool_calls") { add(buildJsonObject {
                put("index", index); put("id", id); put("type", "function")
                putJsonObject("function") { put("name", name); put("arguments", raw) }
            }) } }
        }) } }.toString())
    }
    private fun collect(type: String, name: String, arguments: JsonObject, raw: String = arguments.toString(), allow: Boolean = true): List<ToolProtocol.Call> {
        val c = ToolProtocol.Collector(type, allowHostTools = allow)
        when (type) {
            "anthropic" -> {
                c.accept(buildJsonObject { put("type", "content_block_start"); put("index", 0); putJsonObject("content_block") {
                    put("type", "tool_use"); put("id", "call"); put("name", name); put("input", buildJsonObject {})
                } }.toString())
                for (part in raw.chunked(997)) c.accept(buildJsonObject {
                    put("type", "content_block_delta"); put("index", 0); putJsonObject("delta") {
                        put("type", "input_json_delta"); put("partial_json", part)
                    }
                }.toString())
                c.accept("""{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""")
                c.accept("""{"type":"message_stop"}""")
            }
            "gemini" -> c.accept(buildJsonObject { putJsonArray("candidates") { add(buildJsonObject {
                put("index", 0); put("finishReason", "STOP"); putJsonObject("content") { putJsonArray("parts") { add(buildJsonObject {
                    putJsonObject("functionCall") { put("id", "call"); put("name", name); put("args", arguments) }
                    put("thoughtSignature", "opaque-signature-not-thought-text")
                }) } }
            }) } }.toString())
            else -> {
                val parts = raw.chunked(997)
                oai(c, "call", name, parts.first())
                for (part in parts.drop(1)) oai(c, "", "", part)
                c.accept("""{"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""")
                c.accept("[DONE]")
            }
        }
        c.validateCompletion()
        return c.calls()
    }
    @Test fun maximumEscapedWriteWorksAcrossAllNativeProtocolsAndHistoryReplay() {
        val content = "\n".repeat(HostToolPolicy.MAX_WRITE_BYTES)
        val args = write(content)
        assertTrue(args.toString().toByteArray().size > ToolProtocol.MAX_ARGUMENT_BYTES)
        HostToolPolicy.writeArguments(args)
        for (type in listOf("openai", "anthropic", "gemini")) {
            val calls = collect(type, "file_write", args)
            assertEquals(args, calls.single().arguments)
            val history = buildJsonArray {
                add(ToolProtocol.assistant("", calls)); add(ToolProtocol.result(calls.single(), "{}"))
                add(ToolProtocol.assistant("done", emptyList()))
            }
            for (target in listOf("openai", "anthropic", "gemini")) {
                val request = ToolProtocol.request(target, "model", history, "", ThinkingLevel.HIGH, JsonArray(emptyList()))
                assertFalse("tools" in request, "History must not grant new authority")
                assertTrue("messages" in request || "contents" in request)
            }
        }
    }
    @Test fun unicodeEscapedMaximumWriteAndMaximumCommandAreAdmittedWithoutChangingBytes() {
        val content = "\n".repeat(HostToolPolicy.MAX_WRITE_BYTES)
        val args = write(content)
        val expanded = args.toString().replace("\\n", "\\u000a")
        assertTrue(expanded.toByteArray().size < ToolProtocol.MAX_HOST_ARGUMENT_BYTES)
        for (type in listOf("openai", "anthropic")) {
            assertEquals(content, collect(type, "file_write", args, expanded).single().arguments["content"]!!.jsonPrimitive.content)
            val command = "\n".repeat(HostToolPolicy.MAX_COMMAND_BYTES - 1) + "x"
            val commandArgs = command(command)
            HostToolPolicy.commandArguments(commandArgs)
            assertEquals(commandArgs, collect(type, "shell_execute", commandArgs, commandArgs.toString().replace("\\n", "\\u000a")).single().arguments)
        }
    }
    @Test fun highEncodedBudgetRequiresExplicitCollectorOptIn() {
        val args = write("\n".repeat(HostToolPolicy.MAX_WRITE_BYTES))
        for (type in listOf("openai", "anthropic", "gemini")) {
            assertFailsWith<IllegalArgumentException> { collect(type, "file_write", args, allow = false) }
        }
    }
    @Test fun hostOptInDoesNotExpandCanonicalOrdinaryToolBudget() {
        val tooLarge = buildJsonObject { put("path", "x".repeat(ToolProtocol.MAX_ARGUMENT_BYTES)) }
        for (type in listOf("openai", "anthropic", "gemini")) {
            assertFailsWith<IllegalArgumentException> { collect(type, "file_read", tooLarge) }
        }
        assertFailsWith<IllegalArgumentException> {
            ToolProtocol.assistant("", listOf(ToolProtocol.Call("call", "file_read", tooLarge)))
        }
    }
    @Test fun aggregateCanonicalHostBudgetRemainsBoundedAcrossCalls() {
        val args = write("\n".repeat(HostToolPolicy.MAX_WRITE_BYTES))
        val calls = (1..4).map { ToolProtocol.Call("call-$it", "file_write", args) }
        assertTrue(calls.sumOf { it.arguments.toString().toByteArray().size } > ToolProtocol.MAX_HOST_ARGUMENT_BYTES)
        assertFailsWith<IllegalArgumentException> { ToolProtocol.assistant("", calls) }
        val c = ToolProtocol.Collector("openai", allowHostTools = true)
        calls.take(3).forEachIndexed { i, call -> oai(c, call.id, call.name, args.toString(), i) }
        assertEquals(3, c.calls().size)
        assertFailsWith<IllegalArgumentException> { oai(c, "call-4", "file_write", args.toString(), 3) }
        assertTrue(c.hasCalls())
        assertFailsWith<IllegalArgumentException> { c.calls() }
    }
    @Test fun largeMalformedHostPayloadPermanentlyPoisonsCollectorWithoutLeakingContent() {
        val c = ToolProtocol.Collector("openai", allowHostTools = true)
        val failure = assertFailsWith<IllegalArgumentException> {
            oai(c, "call", "file_write", "private-payload" + " ".repeat(ToolProtocol.MAX_HOST_ARGUMENT_BYTES))
        }
        assertEquals("Invalid tool protocol data", failure.message)
        assertNull(failure.cause)
        assertTrue(c.hasCalls())
        assertFailsWith<IllegalArgumentException> { c.accept("[DONE]") }
        assertFailsWith<IllegalArgumentException> { c.calls() }
    }
    @Test fun encodedAdmissionDoesNotReplaceContentPolicyValidation() {
        val args = write("x".repeat(HostToolPolicy.MAX_WRITE_BYTES + 1))
        val call = collect("openai", "file_write", args).single()
        assertFailsWith<IllegalArgumentException> { HostToolPolicy.validate(call.name, call.arguments) }
    }
}

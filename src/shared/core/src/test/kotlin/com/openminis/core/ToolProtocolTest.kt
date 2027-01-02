package com.openminis.core

import com.openminis.app.data.model.ThinkingLevel
import kotlinx.serialization.json.*
import kotlin.test.*

class ToolProtocolTest {
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private val empty = obj("{}")
    private val tools = Json.parseToJsonElement("""[{"type":"function","function":{"name":"file_read","description":"Read a file","parameters":{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]},"strict":true}}]""").jsonArray
    private fun request(type: String, messages: JsonArray, definitions: JsonArray = tools) =
        ToolProtocol.request(type, "model", messages, "soul", ThinkingLevel.HIGH, definitions)
    private fun oai(c: ToolProtocol.Collector, index: Int, id: String? = null, name: String? = null, args: String? = null, choice: Int = 0) {
        c.accept(buildJsonObject { putJsonArray("choices") { add(buildJsonObject {
            put("index", choice)
            putJsonObject("delta") { putJsonArray("tool_calls") { add(buildJsonObject {
                put("index", index); id?.let { put("id", it) }
                putJsonObject("function") { name?.let { put("name", it) }; args?.let { put("arguments", it) } }
            }) } }
        }) } }.toString())
    }
    private fun end(c: ToolProtocol.Collector, reason: String = "tool_calls") = c.accept("""{"choices":[{"index":0,"finish_reason":"$reason","delta":{}}]}""")
    private fun start(c: ToolProtocol.Collector, index: Int, id: String, name: String = "file_read", input: JsonObject = empty) =
        c.accept(buildJsonObject {
            put("type", "content_block_start"); put("index", index)
            putJsonObject("content_block") { put("type", "tool_use"); put("id", id); put("name", name); put("input", input) }
        }.toString())
    private fun anthropicFragment(c: ToolProtocol.Collector, index: Int, fragment: String) = c.accept(buildJsonObject {
        put("type", "content_block_delta"); put("index", index)
        putJsonObject("delta") { put("type", "input_json_delta"); put("partial_json", fragment) }
    }.toString())
    private fun gemini(c: ToolProtocol.Collector, parts: JsonArray, index: Int = 0) = c.accept(buildJsonObject {
        putJsonArray("candidates") { add(buildJsonObject { put("index", index); putJsonObject("content") { put("parts", parts) } }) }
    }.toString())
    private fun function(name: String = "file_read", id: String? = "call1", args: JsonElement = empty, signature: String? = null) = buildJsonObject {
        putJsonObject("functionCall") { put("name", name); id?.let { put("id", it) }; put("args", args) }
        signature?.let { put("thoughtSignature", it) }
    }
    private fun sanitized(block: () -> Unit) {
        val e = assertFailsWith<IllegalArgumentException>(block = block)
        assertEquals("Invalid tool protocol data", e.message)
        assertNull(e.cause)
    }

    @Test fun callerNamespacesMissingGeminiIdsAcrossMultipleResponses() {
        val first = ToolProtocol.Collector("gemini", "round_one_")
        val second = ToolProtocol.Collector("gemini", "round_two_")
        for (collector in listOf(first, second)) {
            gemini(collector, JsonArray(listOf(function(id = null))))
            collector.accept("""{"candidates":[{"index":0,"finishReason":"STOP"}]}""")
            collector.validateCompletion()
        }
        assertNotEquals(first.calls().single().id, second.calls().single().id)
        assertEquals("round_one_gemini_call_0", first.calls().single().id)
    }

    @Test fun emptyToolsPreserveEveryPlainTextAndThinkingRequest() {
        val messages = JsonArray(listOf(ToolProtocol.assistant("你好", emptyList())))
        for ((type, model) in listOf("compatible" to "gpt-5", "anthropic" to "claude-sonnet-4-6", "gemini" to "gemini-3-pro")) {
            for (thinking in ThinkingLevel.entries) assertEquals(
                ProviderProtocol.request(type, model, messages, "system", thinking),
                ToolProtocol.request(type, model, messages, "system", thinking, JsonArray(emptyList())))
        }
    }

    @Test fun toolDefinitionsPreserveThinkingForOtherProtocols() {
        for ((type, model) in listOf("openai" to "o3", "gemini" to "gemini-2.5-pro")) {
            val messages = JsonArray(listOf(obj("""{"role":"user","content":"hello"}""")))
            val base = ProviderProtocol.request(type, model, messages, "soul", ThinkingLevel.HIGH)
            val native = ToolProtocol.request(type, model, messages, "soul", ThinkingLevel.HIGH, tools)
            assertEquals(base.filterKeys { it !in setOf("messages", "contents") }, native.filterKeys { it !in setOf("messages", "contents", "tools") })
        }
    }

    @Test fun anthropicToolsAndLaterToolHistoryDisableThinkingWithoutReconstructingPrivateBlocks() {
        val call = ToolProtocol.Call("read-one", "file_read", obj("""{"path":"note.txt"}"""))
        val initial = JsonArray(listOf(obj("""{"role":"user","content":"read"}""")))
        val history = JsonArray(initial + ToolProtocol.assistant("", listOf(call)) + ToolProtocol.result(call, "text") +
            ToolProtocol.assistant("done", emptyList()) + obj("""{"role":"user","content":"follow up"}"""))
        for (model in listOf("claude-sonnet-4-5", "claude-sonnet-4-6", "claude-fable-5.2")) {
            for (level in ThinkingLevel.entries) {
                for ((messages, definitions) in listOf(initial to tools, history to tools, history to JsonArray(emptyList()))) {
                    val native = ToolProtocol.request("anthropic", model, messages, "soul", level, definitions)
                    assertFalse("thinking" in native)
                    assertFalse("output_config" in native)
                    assertEquals(4096, native["max_tokens"]!!.jsonPrimitive.int)
                }
                assertEquals(ProviderProtocol.request("anthropic", model, initial, "soul", level),
                    ToolProtocol.request("anthropic", model, initial, "soul", level, JsonArray(emptyList())))
            }
        }
    }

    @Test fun unexpectedAnthropicThinkingInAToolExchangeFailsClosedWithoutRetainingPayload() {
        for (kind in listOf("thinking", "redacted_thinking")) {
            val collector = ToolProtocol.Collector("anthropic", rejectAnthropicThinking = true)
            sanitized { collector.accept("""{"type":"content_block_start","index":0,"content_block":{"type":"$kind"}}""") }
            sanitized { collector.calls() }
        }
        for (kind in listOf("thinking_delta", "signature_delta")) {
            val collector = ToolProtocol.Collector("anthropic", rejectAnthropicThinking = true)
            sanitized { collector.accept("""{"type":"content_block_delta","index":0,"delta":{"type":"$kind"}}""") }
            sanitized { collector.validateCompletion() }
        }
    }

    @Test fun canonicalHelpersProduceOpenAiMessages() {
        val call = ToolProtocol.Call("id", "file_read", obj("""{"path":"目录/企鹅.txt"}"""))
        val assistant = ToolProtocol.assistant("checking", listOf(call))
        assertEquals("assistant", assistant["role"]!!.jsonPrimitive.content)
        assertEquals(call.arguments.toString(), assistant["tool_calls"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["arguments"]!!.jsonPrimitive.content)
        assertEquals(obj("""{"role":"tool","tool_call_id":"id","name":"file_read","content":"你好"}"""), ToolProtocol.result(call, "你好"))
        assertFalse(ToolProtocol.assistant("text", emptyList()).containsKey("tool_calls"))
    }

    @Test fun openAiFragmentationInterleavesCallsAndSortsByIndex() {
        val c = ToolProtocol.Collector("compatible")
        assertFalse(c.hasCalls())
        oai(c, 1, "id", "file_", "{")
        assertTrue(c.hasCalls())
        oai(c, 0, "first", "file_list", "{}")
        oai(c, 1, "2", "read", "\"path\":\"目录/")
        oai(c, 1, args = "企鹅😀.txt\"}")
        end(c); c.accept("[DONE]"); c.validateCompletion()
        assertEquals("tool_calls", c.completionReason)
        assertEquals(listOf("first", "id2"), c.calls().map { it.id })
        assertEquals("file_read", c.calls()[1].name)
        assertEquals("目录/企鹅😀.txt", c.calls()[1].arguments["path"]!!.jsonPrimitive.content)
        assertEquals(c.calls(), c.calls())
    }

    @Test fun everyCharacterCanBeItsOwnArgumentFragment() {
        val c = ToolProtocol.Collector("openai")
        oai(c, 0, "id", "f")
        val arguments = """{"text":"企鹅😀","nested":{"n":1},"array":[true,null]}"""
        arguments.forEach { oai(c, 0, args = it.toString()) }
        end(c); c.validate()
        assertEquals(obj(arguments), c.calls().single().arguments)
    }

    @Test fun selectedOpenAiChoiceOnly() {
        val c = ToolProtocol.Collector("openai")
        oai(c, 0, "other", "wrong", "invalid", choice = 1)
        assertFalse(c.hasCalls())
        c.accept("""{"choices":[{"index":1,"finish_reason":"length"},{"index":0,"delta":{"tool_calls":[{"index":0,"id":"right","function":{"name":"file_read","arguments":"{}"}}]}}]}""")
        end(c); c.validateCompletion()
        assertEquals("right", c.calls().single().id)
    }

    @Test fun anthropicFragmentsMultipleIndicesAndZeroArguments() {
        val c = ToolProtocol.Collector("anthropic")
        start(c, 3, "id2"); start(c, 1, "id1", "file_list")
        anthropicFragment(c, 3, "{\"path\":")
        anthropicFragment(c, 3, "\"目录😀\"}")
        c.accept("""{"type":"content_block_stop","index":3}""")
        c.accept("""{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""")
        c.accept("""{"type":"message_stop"}"""); c.validateCompletion()
        assertEquals(listOf("id1", "id2"), c.calls().map { it.id })
        assertEquals(empty, c.calls()[0].arguments)
        assertEquals(obj("""{"path":"目录😀"}"""), c.calls()[1].arguments)
    }

    @Test fun anthropicNonemptyInitialInputIsSupported() {
        val c = ToolProtocol.Collector("anthropic")
        start(c, 0, "id", input = obj("""{"a":1}"""))
        assertEquals(obj("""{"a":1}"""), c.calls().single().arguments)
        sanitized { anthropicFragment(c, 0, "{}") }
        sanitized { c.calls() }
    }

    @Test fun openAiRoundtripKeepsNativeDefinitionsAndCanonicalHistory() {
        val c = ToolProtocol.Collector("compatible"); oai(c, 0, "id", "file_read", "{\"path\":\"x\"}"); end(c)
        val call = c.calls().single()
        val messages = JsonArray(listOf(ToolProtocol.assistant("read", listOf(call)), ToolProtocol.result(call, "contents")))
        val r = request("compatible", messages)
        assertEquals(tools, r["tools"])
        assertEquals(messages, JsonArray(r["messages"]!!.jsonArray.drop(1)))
        assertEquals("system", r["messages"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
    }

    @Test fun anthropicRoundtripMergesParallelResults() {
        val c = ToolProtocol.Collector("anthropic")
        start(c, 0, "one"); start(c, 1, "two")
        val calls = c.calls()
        val messages = JsonArray(listOf(ToolProtocol.assistant("", calls)) + calls.map { ToolProtocol.result(it, "ok") })
        val r = request("anthropic", messages)
        val out = r["messages"]!!.jsonArray
        assertEquals(2, out.size)
        assertEquals(2, out[0].jsonObject["content"]!!.jsonArray.size)
        assertEquals("tool_use", out[0].jsonObject["content"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(listOf("one", "two"), out[1].jsonObject["content"]!!.jsonArray.map { it.jsonObject["tool_use_id"]!!.jsonPrimitive.content })
        val definition = r["tools"]!!.jsonArray[0].jsonObject
        assertEquals(tools[0].jsonObject["function"]!!.jsonObject["parameters"], definition["input_schema"])
        assertFalse(definition.containsKey("strict"))
    }

    @Test fun geminiRoundtripKeepsNamesIdsAndOpaqueSignatureOnly() {
        val c = ToolProtocol.Collector("gemini")
        gemini(c, JsonArray(listOf(function(signature = "opaque-token"), function("file_list", "call2"))))
        c.accept("""{"candidates":[{"index":0,"finishReason":"STOP"}]}"""); c.validateCompletion()
        val calls = c.calls()
        val r = request("gemini", JsonArray(listOf(ToolProtocol.assistant("", calls)) + calls.map { ToolProtocol.result(it, "你好") }))
        val contents = r["contents"]!!.jsonArray
        assertEquals("model", contents[0].jsonObject["role"]!!.jsonPrimitive.content)
        val part = contents[0].jsonObject["parts"]!!.jsonArray[0].jsonObject
        assertEquals("opaque-token", part["thoughtSignature"]!!.jsonPrimitive.content)
        assertEquals("call1", part["functionCall"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        val responses = contents[1].jsonObject["parts"]!!.jsonArray
        assertEquals(2, responses.size)
        assertEquals("file_read", responses[0].jsonObject["functionResponse"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("call2", responses[1].jsonObject["functionResponse"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertNotNull(r["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"])
        assertFalse(request("openai", JsonArray(listOf(ToolProtocol.assistant("", calls)))).toString().contains("opaque-token"))
    }

    @Test fun geminiMissingIdsAreStableAndSeparateEventsAccumulate() {
        val c = ToolProtocol.Collector("gemini")
        gemini(c, JsonArray(listOf(function(id = null))))
        gemini(c, JsonArray(listOf(function(id = null))))
        assertEquals(listOf("gemini_call_0", "gemini_call_1"), c.calls().map { it.id })
    }

    @Test fun geminiPrivateThoughtAndOtherCandidateAreNeverCalls() {
        val c = ToolProtocol.Collector("gemini")
        val thought = JsonObject(function(signature = "private") + ("thought" to JsonPrimitive(true)) + ("text" to JsonPrimitive("private thought")))
        gemini(c, JsonArray(listOf(thought)))
        gemini(c, JsonArray(listOf(function())), index = 1)
        assertFalse(c.hasCalls()); assertEquals(emptyList(), c.calls())
        c.accept("""{"candidates":[{"index":1,"finishReason":"SAFETY"},{"index":0,"finishReason":"STOP"}]}""")
        c.validateCompletion()
    }

    @Test fun textAndUsageOnlyEventsAreIgnored() {
        val c = ToolProtocol.Collector("openai")
        c.accept("""{"choices":[{"index":0,"delta":{"content":"hello"}}]}""")
        c.accept("""{"choices":[],"usage":{"total_tokens":5}}""")
        end(c, "stop"); c.validateCompletion(); assertEquals(emptyList(), c.calls())
        val a = ToolProtocol.Collector("anthropic")
        a.accept("""{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"not retained"}}""")
        a.accept("""{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"not retained"}}""")
        assertEquals(emptyList(), a.calls())
    }

    @Test fun duplicateIdsAreRejectedAcrossAllProviders() {
        val o = ToolProtocol.Collector("openai"); oai(o, 0, "same", "f", "{}"); oai(o, 1, "same", "g", "{}")
        sanitized { o.calls() }
        val a = ToolProtocol.Collector("anthropic"); start(a, 0, "same"); start(a, 1, "same")
        sanitized { a.calls() }
        val g = ToolProtocol.Collector("gemini"); gemini(g, JsonArray(listOf(function(), function())))
        sanitized { g.calls() }
    }

    @Test fun ninthCallIsRejectedForEveryProvider() {
        for (type in listOf("openai", "anthropic", "gemini")) {
            val c = ToolProtocol.Collector(type)
            repeat(8) { i -> when (type) {
                "openai" -> oai(c, i, "id$i", "f", "{}")
                "anthropic" -> start(c, i, "id$i")
                else -> gemini(c, JsonArray(listOf(function(id = "id$i"))))
            } }
            assertEquals(8, c.calls().size)
            sanitized { when (type) {
                "openai" -> oai(c, 8, "ninth", "f", "{}")
                "anthropic" -> start(c, 8, "ninth")
                else -> gemini(c, JsonArray(listOf(function(id = "ninth"))))
            } }
            sanitized { c.calls() }
        }
    }

    @Test fun labelsAreBoundedAndMandatory() {
        for (label in listOf("", " ", "x".repeat(129))) {
            val c = ToolProtocol.Collector("openai")
            sanitized { oai(c, 0, label, "f", "{}"); c.calls() }
            val d = ToolProtocol.Collector("openai")
            sanitized { oai(d, 0, "id", label, "{}"); d.calls() }
        }
        val c = ToolProtocol.Collector("openai")
        oai(c, 0, "x".repeat(128), "n".repeat(128), "{}")
        assertEquals(128, c.calls().single().id.length)
    }

    @Test fun argumentsHaveStrictObjectShapeAndMustBeComplete() {
        for (args in listOf("", "{", "[]", "null", "123", "\"x\"", "{\"a\":}", "{} trailing", "{a:1}")) {
            val c = ToolProtocol.Collector("openai"); oai(c, 0, "id", "f", args)
            sanitized { c.calls() }
            sanitized { c.accept("{}") }
        }
        val g = ToolProtocol.Collector("gemini")
        sanitized { gemini(g, JsonArray(listOf(function(args = JsonArray(emptyList()))))) }
    }

    @Test fun malformedEventsAndErrorsNeverExposeSecretPayloadOrCause() {
        for (data in listOf("secret-invalid-json", "[]", """{"error":{"message":"secret"}}""", """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":"secret"}]}}]}""")) {
            val c = ToolProtocol.Collector("openai")
            sanitized { c.accept(data) }; sanitized { c.calls() }
        }
        val a = ToolProtocol.Collector("anthropic")
        sanitized { anthropicFragment(a, 9, "secret") }
    }

    @Test fun argumentLimitIsUtf8BytesAcrossAllCallsAndFragments() {
        val exact = "{\"x\":\"" + "a".repeat(65528) + "\"}"
        assertEquals(65536, exact.toByteArray(Charsets.UTF_8).size)
        val c = ToolProtocol.Collector("openai"); oai(c, 0, "id", "f", exact)
        assertEquals(1, c.calls().size)
        sanitized { oai(c, 1, "id2", "f", "{}") }
        val unicode = ToolProtocol.Collector("openai")
        sanitized { oai(unicode, 0, "id", "f", "{\"x\":\"" + "界".repeat(22000) + "\"}") }
        val a = ToolProtocol.Collector("anthropic"); start(a, 0, "id")
        sanitized { anthropicFragment(a, 0, " ".repeat(65537)) }
        val g = ToolProtocol.Collector("gemini")
        sanitized { gemini(g, JsonArray(listOf(function(args = buildJsonObject { put("x", "界".repeat(22000)) })))) }
    }

    @Test fun prohibitedOrTruncatedCompletionFailsEvenWithParseableArguments() {
        for (reason in listOf("length", "content_filter", "function_call", "unknown")) {
            val c = ToolProtocol.Collector("openai"); oai(c, 0, "id", "f", "{}")
            sanitized { end(c, reason) }; sanitized { c.calls() }
        }
        for (reason in listOf("max_tokens", "refusal", "pause_turn")) {
            val c = ToolProtocol.Collector("anthropic"); start(c, 0, "id")
            sanitized { c.accept("""{"type":"message_delta","delta":{"stop_reason":"$reason"}}""") }
        }
        for (reason in listOf("MAX_TOKENS", "SAFETY", "MALFORMED_FUNCTION_CALL", "RECITATION")) {
            val c = ToolProtocol.Collector("gemini"); gemini(c, JsonArray(listOf(function())))
            sanitized { c.accept("""{"candidates":[{"index":0,"finishReason":"$reason"}]}""") }
        }
        val g = ToolProtocol.Collector("gemini")
        sanitized { g.accept("""{"promptFeedback":{"blockReason":"SAFETY"}}""") }
    }

    @Test fun completionValidationRequiresReasonForCallsAndExplicitTerminalForText() {
        val c = ToolProtocol.Collector("openai"); oai(c, 0, "id", "f", "{}")
        c.accept("[DONE]"); sanitized { c.validateCompletion() }
        val a = ToolProtocol.Collector("anthropic"); start(a, 0, "id"); a.accept("""{"type":"message_stop"}""")
        sanitized { a.validateCompletion() }
        val text = ToolProtocol.Collector("openai"); text.accept("[DONE]"); text.validateCompletion()
        sanitized { ToolProtocol.Collector("openai").validateCompletion() }
    }

    @Test fun toolPresenceMustAgreeWithTheNativeFinishReason() {
        val openAiCall = ToolProtocol.Collector("openai")
        oai(openAiCall, 0, "id", "file_read", "{}"); end(openAiCall, "stop")
        sanitized { openAiCall.validateCompletion() }
        val openAiEmpty = ToolProtocol.Collector("openai"); end(openAiEmpty, "tool_calls")
        sanitized { openAiEmpty.validateCompletion() }
        for (hasCall in listOf(true, false)) {
            val anthropic = ToolProtocol.Collector("anthropic")
            if (hasCall) start(anthropic, 0, "id")
            val reason = if (hasCall) "end_turn" else "tool_use"
            anthropic.accept("""{"type":"message_delta","delta":{"stop_reason":"$reason"}}""")
            anthropic.accept("""{"type":"message_stop"}""")
            sanitized { anthropic.validateCompletion() }
        }
    }

    @Test fun geminiOmittedArgsMeanZeroArgumentsAndMalformedContainersFail() {
        val c = ToolProtocol.Collector("gemini")
        gemini(c, JsonArray(listOf(obj("""{"functionCall":{"name":"file_list"}}"""))))
        assertEquals(empty, c.calls().single().arguments)
        sanitized { ToolProtocol.Collector("gemini").accept("""{"candidates":{}}""") }
        sanitized { ToolProtocol.Collector("gemini").accept("""{"candidates":[{"index":0,"content":{"parts":{}}}]}""") }
        sanitized { ToolProtocol.Collector("openai").accept("""{"choices":{}}""") }
    }

    @Test fun historyRemainsEncodedWhenNewToolsAreDisabled() {
        val call = ToolProtocol.Call("id", "file_read", empty)
        val history = JsonArray(listOf(ToolProtocol.assistant("", listOf(call)), ToolProtocol.result(call, "ok")))
        val a = request("anthropic", history, JsonArray(emptyList()))
        assertEquals("tool_use", a["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertFalse(a.containsKey("tools"))
        val g = request("gemini", history, JsonArray(emptyList()))
        assertNotNull(g["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["functionCall"])
        assertFalse(g.containsKey("tools"))
    }

    @Test fun malformedRoutingEnvelopesCannotHideAnObservedFirstTool() {
        val badIndexes = listOf<JsonElement?>(JsonPrimitive("0"), JsonPrimitive("invalid"), JsonNull,
            JsonPrimitive(true), JsonPrimitive(0.5), empty, JsonArray(emptyList()), null)
        for (type in listOf("openai", "gemini")) {
            val call = if (type == "openai") obj("""{"delta":{"tool_calls":[{"index":0,"id":"routing-call","function":{"name":"file_read","arguments":"{}"}}]}}""")
                else obj("""{"content":{"parts":[{"functionCall":{"id":"routing-call","name":"file_read","args":{}}}]}}""")
            val key = if (type == "openai") "choices" else "candidates"
            fun checkEnvelope(candidates: JsonArray, error: Boolean = false) {
                val collector = ToolProtocol.Collector(type)
                val event = buildJsonObject {
                    put(key, candidates)
                    if (error) putJsonObject("error") { put("message", "synthetic protocol error") }
                }
                sanitized { collector.accept(event.toString()) }
                assertTrue(collector.hasCalls(), "$type lost first tool observation before routing validation")
                sanitized { collector.calls() }
            }
            for (index in badIndexes) {
                val candidate = JsonObject(call + if (index == null) emptyMap() else mapOf("index" to index))
                // Missing index only becomes ambiguous when multiple candidates are present.
                val candidates = if (index == null) JsonArray(listOf(candidate, obj("""{"index":1}""")))
                    else JsonArray(listOf(candidate))
                checkEnvelope(candidates)
            }
            val selected = JsonObject(call + ("index" to JsonPrimitive(0)))
            checkEnvelope(JsonArray(listOf(JsonPrimitive("invalid sibling"), selected)))
            checkEnvelope(JsonArray(listOf(selected)), error = true)
        }
    }

    @Test fun explicitOtherCandidatesAndThoughtPartsDoNotBecomeSelectedToolObservations() {
        for (type in listOf("openai", "gemini")) for (index in listOf(1, 2)) {
            val collector = ToolProtocol.Collector(type)
            if (type == "openai") oai(collector, 0, "other", "file_read", "{}", choice = index)
            else gemini(collector, JsonArray(listOf(function())), index = index)
            assertFalse(collector.hasCalls())
            assertTrue(collector.calls().isEmpty())
        }
        val thought = ToolProtocol.Collector("gemini")
        gemini(thought, JsonArray(listOf(buildJsonObject {
            put("thought", true); put("functionCall", function()["functionCall"]!!)
        })))
        assertFalse(thought.hasCalls())
        assertTrue(thought.calls().isEmpty())
    }

    @Test fun malformedFirstToolSignalsRemainObservedAndCannotEnableFallback() {
        val fragments = listOf(
            "openai" to """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":"invalid"}]}}]}""",
            "openai" to """{"choices":[{"index":0,"finish_reason":"length","delta":{"tool_calls":[{"index":0}]}}]}""",
            "anthropic" to """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"","name":"file_read","input":{}}}""",
            "anthropic" to """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{"}}""",
            "anthropic" to """{"type":"content_block_delta","delta":{"type":"input_json_delta","partial_json":"{"}}""",
            "anthropic" to """{"type":"content_block_delta","index":"invalid","delta":{"type":"input_json_delta","partial_json":"{"}}""",
            "anthropic" to """{"type":"content_block_delta","index":-1,"delta":{"type":"input_json_delta","partial_json":7}}""",
            "gemini" to """{"candidates":[{"index":0,"content":{"parts":[{"functionCall":[]}]}}]}""",
            "gemini" to """{"candidates":[{"index":0,"content":{"parts":[{"functionCall":{"name":"file_read","args":{}}}]},"finishReason":"MAX_TOKENS"}]}""")
        for ((type, fragment) in fragments) {
            val collector = ToolProtocol.Collector(type)
            sanitized { collector.accept(fragment) }
            assertTrue(collector.hasCalls())
            sanitized { collector.calls() }
        }
    }

    @Test fun geminiOpaqueSignatureUsesTheSameBoundAtCollectionAndEncoding() {
        // Above the former history-only 1 MiB bound is legal, including multibyte text.
        for (signature in listOf("x".repeat(1024 * 1024 + 1), "中".repeat(400000),
            "x".repeat(ToolProtocol.MAX_SIGNATURE_UNITS))) {
            val collector = ToolProtocol.Collector("gemini")
            gemini(collector, JsonArray(listOf(function(signature = signature))))
            collector.accept("""{"candidates":[{"index":0,"finishReason":"STOP"}]}""")
            collector.validateCompletion()
            val calls = collector.calls()
            assertEquals(signature, calls.single().providerMetadata["thoughtSignature"]!!.jsonPrimitive.content)
            assertNotNull(ToolProtocol.assistant("", calls)["tool_calls"])
        }
        for (signature in listOf("x".repeat(ToolProtocol.MAX_SIGNATURE_UNITS + 1),
            "中".repeat(ToolProtocol.MAX_SIGNATURE_UNITS + 1))) {
            val collector = ToolProtocol.Collector("gemini")
            sanitized { gemini(collector, JsonArray(listOf(function(signature = signature)))) }
            assertTrue(collector.hasCalls())
            sanitized { collector.calls() }
            val call = ToolProtocol.Call("id", "file_read", empty,
                buildJsonObject { put("thoughtSignature", signature) })
            sanitized { ToolProtocol.assistant("", listOf(call)) }
        }
    }

    @Test fun invalidCanonicalCallsAndUnmatchedResultsAreRejected() {
        val duplicate = ToolProtocol.Call("same", "f", empty)
        sanitized { ToolProtocol.assistant("", listOf(duplicate, duplicate)) }
        val badMetadata = duplicate.copy(providerMetadata = obj("""{"thinking":"secret"}"""))
        sanitized { ToolProtocol.assistant("", listOf(badMetadata)) }
        for (type in listOf("gemini", "anthropic")) {
            sanitized { request(type, JsonArray(listOf(ToolProtocol.result(duplicate, "secret")))) }
            sanitized { request(type, JsonArray(listOf(ToolProtocol.assistant("", listOf(duplicate)), ToolProtocol.result(duplicate.copy(name = "wrong"), "secret")))) }
        }
    }
}

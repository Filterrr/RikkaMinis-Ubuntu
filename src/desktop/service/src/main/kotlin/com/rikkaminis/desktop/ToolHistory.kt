package com.rikkaminis.desktop

import com.openminis.core.HostToolPolicy
import com.openminis.core.McpResourcePolicy
import com.openminis.core.ToolProtocol
import com.openminis.core.WorkspaceToolPolicy
import kotlinx.serialization.json.*

/** Canonical approved-tool history only. No provider wire blocks, authority, or thought text.
 * Validation returns the ORIGINAL array: in particular tool result strings are never normalized.
 * This proves structure, not provenance or trustworthiness of user-imported tool data.
 */
object ToolHistory {
    private fun invalid(): Nothing = throw ApiError(400, "Invalid tool history")
    private fun check(value: Boolean) { if (!value) invalid() }
    private fun objectOf(value: JsonElement?): JsonObject = value as? JsonObject ?: invalid()
    private fun text(value: JsonElement?): String = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()
    private fun bytes(value: String): Int = try { value.encodeToByteArray(throwOnInvalidSequence = true).size } catch (_: Exception) { invalid() }
    private fun label(value: JsonElement?): String = text(value).also { check(it.isNotBlank() && it.length <= 128); bytes(it) }
    private fun fields(value: JsonObject, required: Set<String>, optional: Set<String> = emptySet()) {
        check(value.keys.containsAll(required) && value.keys.all { it in required || it in optional })
    }
    private fun parsedObject(value: String): JsonObject = try { objectOf(Json.parseToJsonElement(value)) } catch (_: Exception) { invalid() }
    private fun timestamp(value: JsonElement?) {
        check(value is JsonPrimitive && !value.isString && value.longOrNull != null && value.long >= 0)
    }
    private fun arguments(name: String, value: JsonObject) {
        try {
            if (McpResourcePolicy.isTool(name)) McpResourcePolicy.arguments(name, value)
            else if (HostToolPolicy.isTool(name)) HostToolPolicy.validate(name, value)
            else WorkspaceToolPolicy.path(name, value)
        } catch (_: Exception) { invalid() }
    }
    private data class Call(val id: String, val name: String, val arguments: JsonObject)
    private data class Exchange(val call: Call, val result: JsonObject)
    private data class Transcript(val original: JsonArray, val exchanges: List<Exchange>, val visibleText: String)

    /** Complete batches in call order, globally unique IDs, then exactly one final assistant text. */
    fun validatedTranscript(value: JsonElement): JsonArray = inspect(value).original

    private fun inspect(value: JsonElement): Transcript {
        val array = value as? JsonArray ?: invalid()
        check(array.size in 3..(WorkspaceToolPolicy.MAX_CALLS + WorkspaceToolPolicy.MAX_ROUNDS + 1))
        val ids = mutableSetOf<String>()
        val exchanges = mutableListOf<Exchange>()
        val visible = StringBuilder()
        var textUnits = 0L
        var index = 0
        var rounds = 0
        while (index < array.size) {
            val assistant = objectOf(array[index++])
            fields(assistant, setOf("role", "content"), setOf("tool_calls"))
            check(text(assistant["role"]) == "assistant")
            val content = text(assistant["content"])
            textUnits += content.length
            check(textUnits <= ToolProtocol.MAX_RESPONSE_TEXT_UNITS)
            if (content.isNotEmpty()) {
                if (visible.isNotEmpty()) visible.append("\n\n")
                visible.append(content)
            }
            if ("tool_calls" !in assistant) {
                check(rounds > 0 && index == array.size && content.isNotEmpty())
                return Transcript(array, exchanges, visible.toString())
            }
            val calls = assistant["tool_calls"] as? JsonArray ?: invalid()
            check(calls.isNotEmpty() && ++rounds <= WorkspaceToolPolicy.MAX_ROUNDS && ids.size + calls.size <= WorkspaceToolPolicy.MAX_CALLS)
            var argumentBytes = 0L
            val hostBatch = calls.any { value ->
                val function = objectOf(objectOf(value)["function"])
                HostToolPolicy.isTool(text(function["name"]))
            }
            val argumentLimit = if (hostBatch) ToolProtocol.MAX_HOST_ARGUMENT_BYTES else ToolProtocol.MAX_ARGUMENT_BYTES
            val batch = calls.map { element ->
                val call = objectOf(element)
                fields(call, setOf("id", "type", "function"), setOf("provider_metadata"))
                check(text(call["type"]) == "function")
                val callId = label(call["id"])
                check(ids.add(callId))
                val function = objectOf(call["function"])
                fields(function, setOf("name", "arguments"))
                val name = label(function["name"])
                val raw = text(function["arguments"])
                argumentBytes += bytes(raw)
                check(argumentBytes <= argumentLimit)
                val args = parsedObject(raw)
                // Both allowlists accept only flat string scalars. One structural colon per
                // distinct key rejects duplicate JSON keys without rewriting historical data.
                var quoted = false
                var escaped = false
                var colons = 0
                raw.forEach { character ->
                    if (escaped) escaped = false
                    else if (quoted && character == '\\') escaped = true
                    else if (character == '"') quoted = !quoted
                    else if (!quoted && character == ':') colons++
                }
                arguments(name, args)
                check(colons == args.size)
                call["provider_metadata"]?.let { metadata ->
                    val objectValue = objectOf(metadata)
                    fields(objectValue, emptySet(), setOf("thoughtSignature"))
                    objectValue["thoughtSignature"]?.let {
                        try { ToolProtocol.validatedSignature(text(it)) }
                        catch (_: Exception) { invalid() }
                    }
                }
                Call(callId, name, args)
            }
            batch.forEach { call ->
                check(index < array.size)
                val result = objectOf(array[index++])
                fields(result, setOf("role", "tool_call_id", "name", "content"))
                check(text(result["role"]) == "tool" && text(result["tool_call_id"]) == call.id && text(result["name"]) == call.name)
                val raw = text(result["content"])
                // A 64 KiB file may expand substantially when JSON-escaped. Data stays opaque.
                check(bytes(raw) <= 1024 * 1024)
                exchanges += Exchange(call, parsedObject(raw))
            }
        }
        invalid() // Missing final assistant is never eligible for replay.
    }

    private val invocationRequired = setOf("id", "callId", "name", "arguments", "status", "createdAt")
    private val invocationOptional = setOf("runId", "directory", "projectId", "expiresAt", "updatedAt", "result", "error", "imported", "serverId", "serverName", "endpoint")
    private val active = setOf("pending", "approved", "running")
    private val terminal = setOf("complete", "error", "denied", "expired", "cancelled", "interrupted")

    /** Validate visible invocation records separately from the replayable, complete transcript.
     * Interrupted histories legitimately have invocations without a complete transcript.
     * newApprovalId rejects duplicate SOURCE approval IDs across the whole import and allocates
     * fresh destination IDs; project maps only the explicit routing field, never user data.
     */
    fun importedMessage(message: JsonObject, newApprovalId: (String) -> String, project: (String) -> String): JsonObject {
        val hasInvocations = "toolInvocations" in message
        val hasTranscript = "toolTranscript" in message
        if (!hasInvocations && !hasTranscript) return obj()
        check(text(message["role"]) == "assistant")
        message["toolMode"]?.let { check(text(it) in setOf("read_only", "approved")) }
        val rawInvocations = if (hasInvocations) message["toolInvocations"] as? JsonArray ?: invalid() else JsonArray(emptyList())
        check(rawInvocations.size <= WorkspaceToolPolicy.MAX_CALLS)
        val callIds = mutableSetOf<String>()
        val sourceIds = mutableSetOf<String>()
        val validated = rawInvocations.map { value ->
            val record = objectOf(value)
            fields(record, invocationRequired, invocationOptional)
            check(sourceIds.add(label(record["id"])))
            check(callIds.add(label(record["callId"])))
            val name = label(record["name"])
            arguments(name, objectOf(record["arguments"]))
            if (McpResourcePolicy.isTool(name)) {
                check(text(record["serverId"]) == objectOf(record["arguments"])["serverId"]?.let(::text))
                for (key in listOf("serverName", "endpoint")) {
                    check(bytes(text(record[key])) <= 4096)
                }
            } else {
                check(record.keys.none { it in setOf("serverId", "serverName", "endpoint") })
            }
            val status = text(record["status"])
            check(status in active || status in terminal)
            listOf("runId", "directory", "projectId", "error").forEach { key -> record[key]?.let { text(it) } }
            timestamp(record["createdAt"])
            listOf("expiresAt", "updatedAt").forEach { key -> record[key]?.let { timestamp(it) } }
            record["imported"]?.let { check(it is JsonPrimitive && !it.isString && it.booleanOrNull == true) }
            record["result"]?.let { objectOf(it) }
            check((status == "complete") == ("result" in record))
            record
        }
        val transcript = if (hasTranscript) inspect(message["toolTranscript"] ?: invalid()) else null
        if (transcript != null) {
            check(validated.size == transcript.exchanges.size)
            check(text(message["content"]) == transcript.visibleText)
            validated.zip(transcript.exchanges).forEach { (record, exchange) ->
                val call = exchange.call
                check(text(record["callId"]) == call.id && text(record["name"]) == call.name && record["arguments"] == call.arguments)
                val status = text(record["status"])
                check(status in setOf("complete", "error", "denied", "expired"))
                if (status == "complete") check(record["result"] == exchange.result)
                else {
                    fields(exchange.result, setOf("error"))
                    text(exchange.result["error"])
                }
            }
        }
        val portable = validated.map { record ->
            // These are UI history, NOT objects that can be submitted to DesktopTools.decide.
            JsonObject(record - setOf("runId", "directory", "projectId")).patch(obj(
                "id" to str(newApprovalId(text(record["id"]))), "directory" to str(""), "runId" to str(""),
                "projectId" to str(project(record["projectId"]?.let(::text).orEmpty())), "imported" to bool(true),
                "status" to str(if (text(record["status"]) in active) "interrupted" else text(record["status"])),
            )).patch(if (McpResourcePolicy.isTool(text(record["name"]))) obj("endpoint" to str("")) else obj())
        }
        return obj("toolInvocations" to JsonArray(portable)).patch(
            transcript?.let { obj("toolTranscript" to it.original) } ?: obj())
    }

    /** Strip ONLY runtime binding metadata. Never recurse into tool arguments/results/transcript. */
    fun exportedMessage(message: JsonObject): JsonObject {
        if ("toolInvocations" !in message && "toolTranscript" !in message) return obj()
        // Validate before bypassing generic secret/path scrubbers. An unknown envelope
        // field is rejected, not accidentally exported as a private provider payload.
        importedMessage(message, { it }, { it })
        val invocations = message["toolInvocations"]?.let { it as? JsonArray ?: invalid() }
        val transcript = message["toolTranscript"]?.let(::validatedTranscript)
        return (invocations?.let { values -> obj("toolInvocations" to JsonArray(values.map { value ->
            objectOf(value).patch(obj("directory" to str(""), "runId" to str(""))).let { record ->
                if (McpResourcePolicy.isTool(record.s("name"))) record.patch(obj("endpoint" to str(""))) else record }
        })) } ?: obj()).patch(transcript?.let { obj("toolTranscript" to it) } ?: obj())
    }
}

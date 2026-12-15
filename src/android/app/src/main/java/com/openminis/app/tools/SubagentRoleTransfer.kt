package com.openminis.app.tools

import com.openminis.app.data.model.SubAgentDefinition
import com.openminis.app.data.model.SubAgentLimits
import com.openminis.app.data.model.SubAgentRoster
import com.openminis.app.data.model.ThinkingLevel
import java.util.UUID
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

/** A single-role, fail-closed exchange format. No repositories, Android APIs or writes. */
object SubagentRoleTransfer {
    const val MAX_BYTES = 65_536
    private const val FORMAT = "minis-subagent-role"
    private val json = Json { isLenient = false; ignoreUnknownKeys = false }
    private val roleKeys = setOf(
        "name", "description", "instructions", "modelGroupId", "thinkingLevelOverride",
        "allowedTools", "disallowedTools", "maxMinutes", "maxTokens",
    )
    // Preserve unknown-but-well-formed tool identifiers, including remote MCP tools.
    // A local catalogue is NOT authoritative for another device's capabilities.
    private val toolName = Regex("[A-Za-z_][A-Za-z0-9_.:-]{0,255}")

    enum class Failure { TOO_LARGE, INVALID_FORMAT, UNSUPPORTED_VERSION, INVALID_ROLE, ROSTER_FULL }
    class TransferException(val reason: Failure) : IllegalArgumentException(reason.name)
    data class ImportResult(val definition: SubAgentDefinition, val modelGroupReset: Boolean)

    /** Explicit fields (including null/default restrictions); never exports identity or built-in flags. */
    fun encode(definition: SubAgentDefinition): String {
        validate(definition)
        val role = buildJsonObject {
            put("name", definition.name)
            put("description", definition.description)
            put("instructions", definition.instructions)
            put("modelGroupId", definition.modelGroupId?.let(::JsonPrimitive) ?: JsonNull)
            put("thinkingLevelOverride", definition.thinkingLevelOverride?.name?.lowercase()
                ?.let(::JsonPrimitive) ?: JsonNull)
            put("allowedTools", definition.allowedTools?.let { tools ->
                JsonArray(tools.map(::JsonPrimitive))
            } ?: JsonNull)
            put("disallowedTools", JsonArray(definition.disallowedTools.map(::JsonPrimitive)))
            put("maxMinutes", definition.maxMinutes)
            put("maxTokens", 0)
        }
        val text = buildJsonObject {
            put("format", FORMAT)
            put("version", 1)
            put("role", role)
        }.toString()
        checkSize(text)
        return text
    }

    /** All nine role fields are required: missing restrictions must not become unrestricted defaults. */
    fun decode(
        text: String,
        existing: List<SubAgentDefinition>,
        availableModelGroupIds: Set<String>,
        now: Long = System.currentTimeMillis(),
    ): ImportResult {
        checkSize(text)
        val envelope = try {
            checkStructure(text)
            json.parseToJsonElement(text) as? JsonObject ?: fail(Failure.INVALID_FORMAT)
        } catch (e: SerializationException) {
            fail(Failure.INVALID_FORMAT)
        }
        if (envelope.keys != setOf("format", "version", "role")) fail(Failure.INVALID_FORMAT)
        if (string(envelope["format"], Failure.INVALID_FORMAT) != FORMAT) fail(Failure.INVALID_FORMAT)
        val version = integer(envelope["version"], Failure.INVALID_FORMAT)
        if (version != 1L) fail(Failure.UNSUPPORTED_VERSION)
        val role = envelope["role"] as? JsonObject ?: fail(Failure.INVALID_ROLE)
        // In particular, id/isBuiltIn/sortOrder/updatedAt cannot impersonate a protected row.
        if (role.keys != roleKeys) fail(Failure.INVALID_ROLE)
        val thinking = nullableString(role["thinkingLevelOverride"])?.let { raw ->
            ThinkingLevel.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                ?: fail(Failure.INVALID_ROLE)
        }
        val minutes = integer(role["maxMinutes"])
        if (minutes !in 0L..SubAgentLimits.ROLE_MAX_MINUTES.toLong()) fail(Failure.INVALID_ROLE)
        // v1 still requires a numeric Long, but its old quota has no effect.
        integer(role["maxTokens"])
        val source = SubAgentDefinition(
            name = string(role["name"]),
            description = string(role["description"]),
            instructions = string(role["instructions"]),
            modelGroupId = nullableString(role["modelGroupId"]),
            thinkingLevelOverride = thinking,
            allowedTools = if (role["allowedTools"] == JsonNull) null else tools(role["allowedTools"]),
            disallowedTools = tools(role["disallowedTools"]),
            maxMinutes = minutes.toInt(),
            maxTokens = 0L,
        )
        validate(source)
        checkCapacity(existing)
        val reset = source.modelGroupId != null && source.modelGroupId !in availableModelGroupIds
        val draft = fresh(source, existing, now, copyName =
            SubAgentRoster.nameConflict(source.name, existing, excludingId = null))
        return ImportResult(draft.copy(modelGroupId = if (reset) null else source.modelGroupId), reset)
    }

    /** Always a new editable identity, named '<source>_copy', then '_copy_2', etc. */
    fun duplicate(
        source: SubAgentDefinition,
        existing: List<SubAgentDefinition>,
        now: Long = System.currentTimeMillis(),
    ): SubAgentDefinition {
        validate(source)
        checkCapacity(existing)
        return fresh(source, existing, now, copyName = true)
    }

    private fun fresh(
        source: SubAgentDefinition,
        existing: List<SubAgentDefinition>,
        now: Long,
        copyName: Boolean,
    ): SubAgentDefinition {
        // Match the editor's Unicode identifier rule without depending on UI/template code.
        // Imported display names (notably the built-in) become saveable custom identifiers.
        val base = buildString {
            source.name.codePoints().forEach { cp ->
                appendCodePoint(if (Character.isLetterOrDigit(cp) || cp == '_'.code || cp == '-'.code) cp else '_'.code)
            }
        }.let { if (it.isNotEmpty() && Character.isLetter(it.codePointAt(0))) it else "Agent_$it" }
        fun bounded(suffix: String): String {
            var prefix = base.take(SubAgentLimits.NAME_MAX_LENGTH - suffix.length)
            if (prefix.lastOrNull()?.isHighSurrogate() == true) prefix = prefix.dropLast(1)
            return prefix + suffix
        }
        var name = bounded("")
        if (copyName || SubAgentRoster.nameConflict(name, existing, excludingId = null)) {
            var number = 1
            do {
                val suffix = if (number == 1) "_copy" else "_copy_$number"
                name = bounded(suffix)
                number++
            } while (SubAgentRoster.nameConflict(name, existing, excludingId = null))
        }
        val occupiedIds = existing.map { it.id }.toSet() + source.id + SubAgentDefinition.BUILT_IN_ID
        var id: String
        do { id = UUID.randomUUID().toString() } while (id in occupiedIds)
        return source.copy(
            id = id, name = name, isBuiltIn = false, sortOrder = existing.size, updatedAt = now,
            allowedTools = source.allowedTools?.toList(), disallowedTools = source.disallowedTools.toList(),
            maxTokens = 0L,
        )
    }

    private fun validate(role: SubAgentDefinition) {
        if (role.name.isBlank() || role.name.length > SubAgentLimits.NAME_MAX_LENGTH ||
            SubAgentRoster.nameKey(role.name).isBlank() || role.name.any { it.isISOControl() } ||
            role.description.isBlank() || role.description.length > SubAgentLimits.DESCRIPTION_MAX_LENGTH ||
            role.instructions.length > SubAgentLimits.INSTRUCTIONS_MAX_LENGTH ||
            role.modelGroupId?.let { it.isBlank() || it.length > 256 || it.any(Char::isISOControl) } == true ||
            role.maxMinutes !in 0..SubAgentLimits.ROLE_MAX_MINUTES
        ) fail(Failure.INVALID_ROLE)
        listOfNotNull(role.name, role.description, role.instructions, role.modelGroupId).forEach {
            if (!validUnicode(it)) fail(Failure.INVALID_ROLE)
        }
        role.allowedTools?.let {
            // Runtime interprets [] as unrestricted, not deny-all: refuse that ambiguous wire shape.
            if (it.isEmpty()) fail(Failure.INVALID_ROLE)
            validateTools(it)
        }
        validateTools(role.disallowedTools)
    }

    private fun validateTools(tools: List<String>) {
        if (tools.size > SubAgentLimits.ROLE_MAX_TOOLS || tools.distinct().size != tools.size ||
            tools.any { !toolName.matches(it) }
        ) fail(Failure.INVALID_ROLE)
    }

    private fun tools(value: JsonElement?): List<String> =
        (value as? JsonArray ?: fail(Failure.INVALID_ROLE)).map { string(it) }

    private fun nullableString(value: JsonElement?): String? =
        if (value == JsonNull) null else string(value)

    private fun string(value: JsonElement?, reason: Failure = Failure.INVALID_ROLE): String =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail(reason)

    private fun integer(value: JsonElement?, reason: Failure = Failure.INVALID_ROLE): Long {
        val primitive = value as? JsonPrimitive ?: fail(reason)
        if (primitive.isString || !Regex("-?(0|[1-9][0-9]*)").matches(primitive.content)) fail(reason)
        return primitive.content.toLongOrNull() ?: fail(reason)
    }

    private fun checkCapacity(existing: List<SubAgentDefinition>) {
        if (existing.size >= SubAgentLimits.MAX_COUNT) fail(Failure.ROSTER_FULL)
    }

    private fun checkSize(text: String) {
        if (text.length > MAX_BYTES || text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) fail(Failure.TOO_LARGE)
        if (!validUnicode(text)) fail(Failure.INVALID_FORMAT)
    }

    private fun validUnicode(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c.isHighSurrogate()) {
                if (i == text.length || !text[i++].isLowSurrogate()) return false
            } else if (c.isLowSurrogate()) return false
        }
        return true
    }

    /** Bound parser nesting and reject duplicate (even escaped) object keys before tree parsing. */
    private fun checkStructure(text: String) {
        val scopes = mutableListOf<MutableSet<String>?>()
        var i = 0
        while (i < text.length) {
            when (text[i]) {
                '{', '[' -> {
                    scopes.add(if (text[i] == '{') mutableSetOf() else null)
                    if (scopes.size > 16) fail(Failure.INVALID_FORMAT)
                    i++
                }
                '}', ']' -> {
                    if (scopes.isEmpty()) fail(Failure.INVALID_FORMAT)
                    scopes.removeAt(scopes.lastIndex)
                    i++
                }
                '"' -> {
                    val start = i++
                    var closed = false
                    while (i < text.length) {
                        when (val c = text[i++]) {
                            '\\' -> i++
                            '"' -> { closed = true; break }
                            else -> if (c < ' ') fail(Failure.INVALID_FORMAT)
                        }
                    }
                    if (!closed) fail(Failure.INVALID_FORMAT)
                    val end = i
                    while (i < text.length && text[i].isWhitespace()) i++
                    if (i < text.length && text[i] == ':') {
                        val keys = scopes.lastOrNull() ?: fail(Failure.INVALID_FORMAT)
                        val key = string(json.parseToJsonElement(text.substring(start, end)), Failure.INVALID_FORMAT)
                        if (!keys.add(key)) fail(Failure.INVALID_FORMAT)
                    }
                }
                else -> i++
            }
        }
        if (scopes.isNotEmpty()) fail(Failure.INVALID_FORMAT)
    }

    private fun fail(reason: Failure): Nothing = throw TransferException(reason)
}

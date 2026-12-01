package com.openminis.app.data.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * Provider-agnostic tool definition. Each tool registers with this structure,
 * and providers convert it to their native format (Anthropic input_schema,
 * Gemini function_declarations, OpenAI function calling).
 */
data class AgentToolDefinition(
    val name: String,
    val description: String,
    val parameters: Map<String, AgentToolParam>,
    val required: List<String> = emptyList(),
    val propertyOrdering: List<String>? = null,
) {
    /**
     * [T-port-nested-json-string] The arguments with every nested-schema
     * parameter that arrived as JSON-in-a-string decoded to the array / object
     * its schema declares. Some OpenAI-compatible stacks (DeepSeek V4 Flash via
     * SenseNova and Bailian, 5 of 7 user_ask calls on a Pixel 4a) send
     * `"questions":"[{...}]"` instead of a nested array. Returns the same
     * instance when nothing changed; a string that does not parse is left
     * as is, so the tool's own parser can tell the model exactly what is wrong.
     */
    fun coerceNestedJsonStrings(args: JSONObject): JSONObject {
        var out: JSONObject? = null
        for ((key, p) in parameters) {
            val node = p.schema ?: continue
            if (!args.has(key)) continue
            val v = args.opt(key)
            val c = node.coerce(v)
            if (c !== v) {
                if (out == null) out = JSONObject(args.toString())
                out.put(key, c)
            }
        }
        return out ?: args
    }

    /** Anthropic format: {name, description, input_schema: {type:object, properties, required}} */
    fun toAnthropicJson(): JSONObject {
        val props = JSONObject()
        for ((key, param) in parameters) {
            props.put(key, param.toJson())
        }
        val schema = JSONObject().apply {
            put("type", "object")
            put("properties", props)
            if (required.isNotEmpty()) put("required", JSONArray(required))
        }
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            put("input_schema", schema)
        }
    }

    /** Gemini format: {name, description, parameters: {type:OBJECT, properties, required}} */
    fun toGeminiJson(): JSONObject {
        val props = JSONObject()
        for ((key, param) in parameters) {
            props.put(key, param.toGeminiJson())
        }
        val params = JSONObject().apply {
            put("type", "OBJECT")
            put("properties", props)
            if (required.isNotEmpty()) put("required", JSONArray(required))
            if (propertyOrdering != null) put("propertyOrdering", JSONArray(propertyOrdering))
        }
        return JSONObject().apply {
            put("name", name)
            put("description", description)
            put("parameters", params)
        }
    }

    /** OpenAI format: {type:function, function: {name, description, parameters: {type:object, ...}}} */
    fun toOpenAIJson(): JSONObject {
        val props = JSONObject()
        for ((key, param) in parameters) {
            props.put(key, param.toJson())
        }
        val params = JSONObject().apply {
            put("type", "object")
            put("properties", props)
            if (required.isNotEmpty()) put("required", JSONArray(required))
        }
        return JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", name)
                put("description", description)
                put("parameters", params)
            })
        }
    }
}

data class AgentToolParam(
    val type: String,
    val description: String,
    val enumValues: List<String>? = null,
    /**
     * Schema for array item types (Gemini Schema requires `items` on ARRAY
     * nodes — v1internal rejects `function_declarations[n].parameters
     * .properties[todos].items: missing field` otherwise). Nested schemas
     * are expressed with [AgentToolSchema] so OBJECT items can carry their
     * own properties / required / propertyOrdering.
     */
    val items: AgentToolSchema? = null,
) {
    private fun JSONObject.putCommon(gemini: Boolean) {
        put("type", if (gemini) type.uppercase() else type)
        put("description", description)
        if (enumValues != null) put("enum", JSONArray(enumValues))
        // JSON Schema (OpenAI/Anthropic) and Gemini Schema alike: ARRAY nodes
        // carry an items schema. v1internal hard-rejects its absence; the
        // OpenAI/Anthropic emitters keep it for model-behaviour fidelity.
        if (items != null) put("items", if (gemini) items.toGeminiJson() else items.toJson())
    }

    fun toJson(): JSONObject = JSONObject().apply { putCommon(gemini = false) }

    fun toGeminiJson(): JSONObject = JSONObject().apply { putCommon(gemini = true) }
}

/**
 * Recursive schema node for structured [AgentToolParam.items]. Mirrors the
 * Gemini Schema subset RikkaMinis actually emits (object / string with
 * enum); extend as tools gain richer parameter shapes.
 */
data class AgentToolSchema(
    val type: String,
    val description: String? = null,
    val properties: Map<String, AgentToolParam>? = null,
    val required: List<String> = emptyList(),
    val propertyOrdering: List<String>? = null,
) {
    fun toGeminiJson(): JSONObject = JSONObject().apply {
        put("type", type.uppercase())
        if (description != null) put("description", description)
        if (properties != null) {
            val props = JSONObject()
            for ((key, param) in properties) props.put(key, param.toGeminiJson())
            put("properties", props)
            if (required.isNotEmpty()) put("required", JSONArray(required))
            if (propertyOrdering != null) put("propertyOrdering", JSONArray(propertyOrdering))
        }
    }

    /** Plain (lowercase, no propertyOrdering) variant for OpenAI/Anthropic. */
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        if (description != null) put("description", description)
        if (properties != null) {
            val props = JSONObject()
            for ((key, param) in properties) props.put(key, param.toJson())
            put("properties", props)
            if (required.isNotEmpty()) put("required", JSONArray(required))
        }
    }

    companion object {
        /**
         * Recursive parser for tool-definition JSON (lowercase OpenAI-ish
         * shape, as reconstructed by ModelExecutionService for nested
         * subagent tool declarations). Lowercase types normalise through
         * toGeminiJson()'s uppercase mapping on the way out.
         */
        fun fromJson(node: JSONObject?): AgentToolSchema? {
            node ?: return null
            val propsRaw = node.optJSONObject("properties")
            val props = propsRaw?.let { p ->
                val map = linkedMapOf<String, AgentToolParam>()
                val keys = p.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val n = p.optJSONObject(k) ?: continue
                    map[k] = AgentToolParam(
                        type = n.optString("type", "string"),
                        description = n.optString("description", ""),
                        enumValues = n.optJSONArray("enum")
                            ?.let { e -> (0 until e.length()).map { e.getString(it) } },
                        items = fromJson(n.optJSONObject("items")),
                    )
                }
                map
            }
            return AgentToolSchema(
                type = node.optString("type", "object"),
                description = node.optString("description").ifEmpty { null },
                properties = props,
                required = node.optJSONArray("required")
                    ?.let { r -> (0 until r.length()).map { r.getString(it) } }
                    ?: emptyList(),
            )
        }
    }
}

/**
 * [T-port-nested-schema] A provider-neutral JSON Schema subset (iOS
 * `AgentSchemaNode`): string with enum, integer, boolean, array with item
 * bounds, object with properties + required.
 *
 * Bounds and nested `required` lists are advisory - not every provider honours
 * them - so a tool that uses a nested schema must re-validate its input in its
 * own parser. Unlike iOS (whose Anthropic SDK types cannot nest objects
 * outside array items) Android builds raw JSON, so every provider receives the
 * full tree, objects at any depth included.
 */
sealed class AgentSchemaNode {
    abstract val description: String?

    data class Str(override val description: String? = null, val enumValues: List<String>? = null) : AgentSchemaNode()
    data class Integer(override val description: String? = null) : AgentSchemaNode()
    data class Bool(override val description: String? = null) : AgentSchemaNode()
    data class Arr(
        override val description: String? = null,
        val items: AgentSchemaNode,
        val minItems: Int? = null,
        val maxItems: Int? = null,
    ) : AgentSchemaNode()
    data class Obj(
        override val description: String? = null,
        /** Ordered: rendered in this order, the order the model reads them in. */
        val properties: List<Pair<String, AgentSchemaNode>>,
        val required: List<String> = emptyList(),
    ) : AgentSchemaNode()

    /**
     * Standard JSON Schema, or with [gemini] the Gemini dialect used by its
     * scalar path on iOS: upper-case types, a string enum folded into the
     * description as "(values: a, b)", and no array bounds.
     */
    fun toJsonSchema(gemini: Boolean): JSONObject {
        fun t(s: String) = if (gemini) s.uppercase() else s
        val o = JSONObject()
        when (this) {
            is Str -> {
                o.put("type", t("string"))
                if (gemini && !enumValues.isNullOrEmpty()) {
                    o.put("description", "${description ?: ""} (values: ${enumValues.joinToString(", ")})")
                } else {
                    description?.let { o.put("description", it) }
                    enumValues?.let { o.put("enum", JSONArray(it)) }
                }
            }
            is Integer -> {
                o.put("type", t("integer"))
                description?.let { o.put("description", it) }
            }
            is Bool -> {
                o.put("type", t("boolean"))
                description?.let { o.put("description", it) }
            }
            is Arr -> {
                o.put("type", t("array"))
                description?.let { o.put("description", it) }
                o.put("items", items.toJsonSchema(gemini))
                if (!gemini) {
                    minItems?.let { o.put("minItems", it) }
                    maxItems?.let { o.put("maxItems", it) }
                }
            }
            is Obj -> {
                o.put("type", t("object"))
                description?.let { o.put("description", it) }
                val props = JSONObject()
                for ((name, node) in properties) props.put(name, node.toJsonSchema(gemini))
                o.put("properties", props)
                if (required.isNotEmpty()) o.put("required", JSONArray(required))
            }
        }
        return o
    }

    /**
     * [T-port-nested-json-string] [value] decoded where it is JSON-in-a-string
     * for an array or object node, recursively; the same instance when nothing
     * changed (scalars, already-native values, strings that do not parse).
     */
    fun coerce(value: Any?): Any? = when (this) {
        is Arr -> {
            val arr = when (value) {
                is JSONArray -> value
                is String -> parseJsonOrNull(value) as? JSONArray
                else -> null
            }
            if (arr == null) value else {
                var changed = arr !== value
                val mapped = (0 until arr.length()).map { i ->
                    val item = arr.opt(i)
                    items.coerce(item).also { if (it !== item) changed = true }
                }
                if (changed) JSONArray(mapped) else value
            }
        }
        is Obj -> {
            val obj = when (value) {
                is JSONObject -> value
                is String -> parseJsonOrNull(value) as? JSONObject
                else -> null
            }
            if (obj == null) value else {
                var out: JSONObject? = if (obj !== value) obj else null
                for ((name, node) in properties) {
                    if (!obj.has(name)) continue
                    val v = obj.opt(name)
                    val c = node.coerce(v)
                    if (c !== v) {
                        if (out == null) out = JSONObject(obj.toString())
                        out.put(name, c)
                    }
                }
                out ?: value
            }
        }
        else -> value
    }

    private fun parseJsonOrNull(s: String): Any? {
        val t = s.trim()
        return when {
            t.startsWith("[") -> runCatching { JSONArray(t) }.getOrNull()
            t.startsWith("{") -> runCatching { JSONObject(t) }.getOrNull()
            else -> null
        }
    }

    /** Every description, name and enum value, for the context-size estimate. */
    val estimationText: String
        get() = when (this) {
            is Str -> listOfNotNull(description, enumValues?.joinToString(" ")).joinToString(" ")
            is Integer -> description ?: ""
            is Bool -> description ?: ""
            is Arr -> (description ?: "") + " " + items.estimationText
            is Obj -> (description ?: "") + " " +
                properties.joinToString(" ") { (name, node) -> name + " " + node.estimationText }
        }
}

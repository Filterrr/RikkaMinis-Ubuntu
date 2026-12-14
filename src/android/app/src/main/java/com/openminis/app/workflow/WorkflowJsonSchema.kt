package com.openminis.app.workflow

import com.openminis.app.workflow.AcceptanceEngine.JsonLite as Json

/** A strict, local JSON Schema subset. Compile the entire schema before looking at data:
 * unsupported keys in an absent optional property must not silently pass. */
internal class WorkflowJsonSchema private constructor(
    private val type: String?,
    private val required: Set<String>,
    private val properties: Map<String, WorkflowJsonSchema>,
    private val allowExtra: Boolean,
    private val items: WorkflowJsonSchema?,
    private val limits: Map<String, Double>,
) {
    fun mismatch(value: Json.Node, path: String = "$"): String? {
        val actual = if (value is Json.Bool) "boolean" else Json.typeOf(value)
        if (type != null && type != actual && !(type == "integer" && value is Json.Num && value.value % 1.0 == 0.0)) {
            return "$path: expected $type, got $actual"
        }
        when (value) {
            is Json.Obj -> {
                required.firstOrNull { it !in value.fields }?.let { return "$path: missing ${it.take(80)}" }
                for ((key, child) in value.fields) {
                    val rule = properties[key]
                    if (rule == null && !allowExtra) return "$path: unexpected ${key.take(80)}"
                    rule?.mismatch(child, "$path.${key.take(80)}")?.let { return it }
                }
            }
            is Json.Arr -> {
                bounds(value.items.size.toDouble(), "minItems", "maxItems", path)?.let { return it }
                if (items != null) value.items.forEachIndexed { i, item ->
                    items.mismatch(item, "$path[$i]")?.let { return it }
                }
            }
            is Json.Num -> return bounds(value.value, "minimum", "maximum", path)
            is Json.Str -> return bounds(value.value.codePointCount(0, value.value.length).toDouble(), "minLength", "maxLength", path)
            else -> Unit
        }
        return null
    }

    private fun bounds(value: Double, min: String, max: String, path: String): String? = when {
        value < (limits[min] ?: Double.NEGATIVE_INFINITY) -> "$path: below $min"
        value > (limits[max] ?: Double.POSITIVE_INFINITY) -> "$path: above $max"
        else -> null
    }

    companion object {
        private val numeric = setOf("minimum", "maximum", "minLength", "maxLength", "minItems", "maxItems")
        private val allowed = numeric + setOf("type", "required", "properties", "additionalProperties", "items")
        private val types = setOf("object", "array", "string", "integer", "number", "boolean", "null")

        fun compile(spec: String): WorkflowJsonSchema? {
            if (spec.length > 16_384) return null
            return parse(Json.parse(spec) ?: return null)
        }

        private fun parse(node: Json.Node): WorkflowJsonSchema? {
            val fields = (node as? Json.Obj)?.fields ?: return null
            if (!allowed.containsAll(fields.keys)) return null
            val type = fields["type"]?.let { (it as? Json.Str)?.value?.takeIf(types::contains) ?: return null }
            val properties = fields["properties"]?.let { obj ->
                (obj as? Json.Obj)?.fields?.mapValues { parse(it.value) ?: return null } ?: return null
            }.orEmpty()
            val required = fields["required"]?.let { arr ->
                (arr as? Json.Arr)?.items?.map { (it as? Json.Str)?.value ?: return null } ?: return null
            }.orEmpty()
            if (required.size != required.distinct().size) return null
            val extra = fields["additionalProperties"]?.let { (it as? Json.Bool)?.value ?: return null } ?: true
            val items = fields["items"]?.let { parse(it) ?: return null }
            val limits = fields.filterKeys { it in numeric }.mapValues { (key, v) ->
                val n = (v as? Json.Num)?.value ?: return null
                if (key != "minimum" && key != "maximum" && (n < 0 || n % 1.0 != 0.0)) return null
                n
            }
            return WorkflowJsonSchema(type, required.toSet(), properties, extra, items, limits)
        }
    }
}

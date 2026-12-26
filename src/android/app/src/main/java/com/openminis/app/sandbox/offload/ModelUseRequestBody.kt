package com.openminis.app.sandbox.offload

import com.openminis.app.data.SensitiveDataRedactor
import com.openminis.app.data.model.LLMMessage
import org.json.JSONArray
import org.json.JSONObject

/** Assemble the actual wire body. The baseline messages and system prompt have
 * already been protected by the caller. Transform each custom value exactly once,
 * including any override of messages, without touching transport headers. */
internal fun buildPassthroughBody(
    replace: Boolean,
    custom: Map<String, Any?>,
    modelId: String,
    messages: List<LLMMessage>,
    systemPrompt: String?,
    maxTokens: Int,
    session: SensitiveDataRedactor.Session?,
): JSONObject? {
    if (replace && custom.isEmpty()) return null
    val body = JSONObject()
    if (!replace && messages.isNotEmpty()) {
        val array = JSONArray()
        if (!systemPrompt.isNullOrEmpty()) {
            array.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        for (m in messages) array.put(JSONObject().put("role", m.role.value).put("content", m.content))
        body.put("messages", array).put("max_tokens", maxTokens).put("stream", false)
    }
    val extras = JSONObject()
    for ((key, value) in custom) extras.put(key, value ?: JSONObject.NULL)
    val protected = session?.redactJson(extras) ?: extras
    for (key in protected.keys()) body.put(key, protected.get(key))
    if (!replace) body.put("model", modelId)
    return body
}

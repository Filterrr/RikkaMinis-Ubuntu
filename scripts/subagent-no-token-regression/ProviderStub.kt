package com.openminis.app.provider

import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ProviderInstance

interface LLMProvider {
    var model: LLMModel
    var instanceContext: ProviderInstance?
    fun effectiveMaxOutputTokens(model: LLMModel): Int = model.maxOutputTokens ?: 16_384
}

package com.openminis.app.tools

/**
 * Pure selection / policy rules for native image generation. No Android types,
 * no provider clients — JVM tests compile this file directly.
 */
object ImageGeneratePolicy {
    /** A flattened view of one Agent-Loop model entry for eligibility checks. */
    data class Entry(
        val entryId: String,
        val instanceId: String,
        val modelId: String,
        val displayName: String,
        val outputModalities: List<String>?,
        val providerType: String,
        val enabled: Boolean,
    )

    private val SUPPORTED_PROVIDERS = setOf(
        "gemini", "openAI", "openRouter", "xAI",
    )

    private val GEMINI_IMAGE_ID = Regex("(?i)(imagen|image-gen|image_generation|flash-image|pro-image)")

    fun geminiImageIdMatches(modelId: String): Boolean = GEMINI_IMAGE_ID.containsMatchIn(modelId)

    fun supportsProvider(providerType: String): Boolean = providerType in SUPPORTED_PROVIDERS

    fun hasImageOutput(
        outputModalities: List<String>?,
        providerType: String?,
        modelId: String,
    ): Boolean {
        if (outputModalities != null) {
            return outputModalities.any { it.equals("image", ignoreCase = true) }
        }
        return providerType == "gemini" && GEMINI_IMAGE_ID.containsMatchIn(modelId)
    }

    fun eligible(entries: List<Entry>): List<Entry> = entries.filter { entry ->
        entry.enabled && supportsProvider(entry.providerType) &&
            hasImageOutput(entry.outputModalities, entry.providerType, entry.modelId)
    }

    fun select(entries: List<Entry>, selector: String?): Entry? {
        val candidates = eligible(entries)
        val key = selector?.trim().orEmpty()
        if (key.isEmpty()) return candidates.firstOrNull()
        return candidates.firstOrNull { it.entryId.equals(key, true) }
            ?: candidates.firstOrNull { it.modelId.equals(key, true) }
            ?: candidates.firstOrNull { it.displayName.equals(key, true) }
    }
}

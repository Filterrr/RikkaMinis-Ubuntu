package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageGeneratePolicyTest {
    private fun entry(
        id: String,
        instanceId: String = "i",
        modelId: String,
        displayName: String = modelId,
        outputs: List<String>? = listOf("image"),
        provider: String = "openAI",
        enabled: Boolean = true,
    ) = ImageGeneratePolicy.Entry(
        entryId = id,
        instanceId = instanceId,
        modelId = modelId,
        displayName = displayName,
        outputModalities = outputs,
        providerType = provider,
        enabled = enabled,
    )

    @Test
    fun `supported providers match the Android image response paths`() {
        assertTrue(ImageGeneratePolicy.supportsProvider("gemini"))
        assertTrue(ImageGeneratePolicy.supportsProvider("openAI"))
        assertTrue(ImageGeneratePolicy.supportsProvider("openRouter"))
        assertTrue(ImageGeneratePolicy.supportsProvider("xAI"))
        assertFalse(ImageGeneratePolicy.supportsProvider("kimiCode"))
        assertFalse(ImageGeneratePolicy.supportsProvider("anthropic"))
    }

    @Test
    fun `explicit output modality selects image models`() {
        assertTrue(ImageGeneratePolicy.hasImageOutput(listOf("image"), "openAI", "gpt-image-1"))
        assertFalse(ImageGeneratePolicy.hasImageOutput(listOf("text"), "openAI", "gpt-4o"))
        assertTrue(ImageGeneratePolicy.hasImageOutput(null, "gemini", "gemini-2.5-flash-image"))
        assertFalse(ImageGeneratePolicy.hasImageOutput(null, "gemini", "gemini-2.5-flash"))
    }

    @Test
    fun `eligible filters disabled providers and text models`() {
        val rows = listOf(
            entry("good", modelId = "gpt-image-1"),
            entry("disabled", modelId = "dall-e-3", enabled = false),
            entry("text", modelId = "gpt-4o", outputs = listOf("text")),
            entry("anthropic", modelId = "claude", provider = "anthropic"),
        )
        assertEquals(listOf("good"), ImageGeneratePolicy.eligible(rows).map { it.entryId })
    }

    @Test
    fun `select matches entry id, model id, display name, and rejects missing`() {
        val rows = listOf(
            entry("first", modelId = "gpt-image-1", displayName = "GPT Image 1"),
            entry("second", modelId = "gemini-2.5-flash-image", displayName = "Gemini Flash Image", provider = "gemini"),
        )
        assertEquals("first", ImageGeneratePolicy.select(rows, null)?.entryId)
        assertEquals("second", ImageGeneratePolicy.select(rows, "gemini-2.5-flash-image")?.entryId)
        assertEquals("first", ImageGeneratePolicy.select(rows, "gpt image 1")?.entryId)
        assertEquals("second", ImageGeneratePolicy.select(rows, "second")?.entryId)
        assertNull(ImageGeneratePolicy.select(rows, "missing"))
    }
}

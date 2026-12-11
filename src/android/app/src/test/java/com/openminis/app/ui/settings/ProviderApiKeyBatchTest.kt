package com.openminis.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderApiKeyBatchTest {
    @Test
    fun trimsBlankLinesAndRemovesDuplicateKeys() {
        assertEquals(
            listOf("alpha", "beta", "gamma"),
            parseApiKeyBatch("  alpha  \r\n\nbeta\nalpha\ngamma  \n"),
        )
    }

    @Test
    fun keepsFirstOccurrenceOrder() {
        assertEquals(
            listOf("b", "a"),
            parseApiKeyBatch("b\na\nb\na\n"),
        )
    }

    @Test
    fun emptyInputProducesNoKeys() {
        assertEquals(emptyList<String>(), parseApiKeyBatch(" \n\r\n "))
    }
}
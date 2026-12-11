package com.openminis.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderApiKeyBatchTest {
    @Test
    fun trimsBlankLinesAndPreservesOrderAndDuplicates() {
        assertEquals(
            listOf("alpha", "beta", "alpha", "gamma"),
            parseApiKeyBatch("  alpha  \r\n\nbeta\nalpha\ngamma  \n"),
        )
    }

    @Test
    fun emptyInputProducesNoKeys() {
        assertEquals(emptyList<String>(), parseApiKeyBatch(" \n\r\n "))
    }
}

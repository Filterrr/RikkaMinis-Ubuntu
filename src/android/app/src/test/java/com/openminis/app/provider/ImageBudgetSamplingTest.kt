package com.openminis.app.provider

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageBudgetSamplingTest {

    @Test
    fun `sample size keeps longest edge at or above max edge`() {
        assertEquals(1, ImageBudget.sampleSizeFor(2000, 1500, 2000))
        assertEquals(2, ImageBudget.sampleSizeFor(8000, 6000, 2000))
        assertEquals(4, ImageBudget.sampleSizeFor(16000, 12000, 2000))
    }

    @Test
    fun `invalid dimensions fall back to one`() {
        assertEquals(1, ImageBudget.sampleSizeFor(0, 0, 2000))
        assertEquals(1, ImageBudget.sampleSizeFor(-1, 100, 2000))
    }
}

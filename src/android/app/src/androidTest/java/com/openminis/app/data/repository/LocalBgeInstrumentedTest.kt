package com.openminis.app.data.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** No user logs, project state, settings changes, downloads or remote inference. */
@RunWith(AndroidJUnit4::class)
class LocalBgeInstrumentedTest {
    @Test fun packagedModelLoadsOnCpuAndProducesFiniteClsCosines() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        LocalBge.load { assets.open("recall/$it") }.use { bge ->
            val text = "南城图书馆几点关门？"
            val result = bge.scores(text, listOf(text, "新鲜的青苹果需要冷藏。"))
            assertEquals(2, result.size)
            assertEquals(1f, result[0], .001f)
            assertTrue(result[1].isFinite() && result[1] < result[0])
        }
    }
}

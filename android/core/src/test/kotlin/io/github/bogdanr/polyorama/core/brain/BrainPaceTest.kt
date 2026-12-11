package io.github.bogdanr.polyorama.core.brain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BrainPaceTest {
    @Test
    fun halfASecondLitOneSecondDarkNothingWithoutABand() {
        assertEquals(500, BrainPace.hopMs(museStreaming = true, lampOn = true))
        assertEquals(1000, BrainPace.hopMs(museStreaming = true, lampOn = false))
        assertNull(BrainPace.hopMs(museStreaming = false, lampOn = true))
        assertNull(BrainPace.hopMs(museStreaming = false, lampOn = false))
    }
}

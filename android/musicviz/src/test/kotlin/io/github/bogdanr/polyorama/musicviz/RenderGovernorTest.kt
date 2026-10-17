package io.github.bogdanr.polyorama.musicviz

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RenderGovernorTest {
    private val cfg = Visualizer.Thermal() // 80 / 86 / 72 degC, hold 30 s, recover 60 s

    @Test
    fun stepsDownOncePerHoldWhileHot() {
        val p = ThermalPolicy(cfg)
        assertFalse(p.update(0, 75.0, 2))
        assertTrue(p.update(5_000, 80.5, 2))   // crosses 80: one level at once
        assertEquals(1, p.drop)
        assertFalse(p.update(20_000, 82.0, 2)) // still hot, but within the 30 s hold
        assertTrue(p.update(35_000, 82.0, 2))  // hold over: one more
        assertEquals(2, p.drop)
        assertFalse(p.update(70_000, 83.0, 2)) // nothing left below
        assertEquals(2, p.drop)
        assertFalse(p.hot)
    }

    @Test
    fun hotCapsFpsUntilBelowStepDown() {
        val p = ThermalPolicy(cfg)
        p.update(0, 87.0, 0)
        assertTrue(p.hot)
        p.update(5_000, 81.0, 0) // between 80 and 86: stays capped
        assertTrue(p.hot)
        assertTrue(p.update(10_000, 79.0, 0))
        assertFalse(p.hot)
    }

    @Test
    fun recoversOneLevelPerMinuteOnlyWhenCool() {
        val p = ThermalPolicy(cfg)
        p.update(0, 81.0, 3)
        p.update(30_000, 81.0, 3)
        assertEquals(2, p.drop)
        p.update(40_000, 76.0, 3)  // 72..80: hysteresis band, no change, no cool timer
        p.update(100_000, 76.0, 3)
        assertEquals(2, p.drop)
        p.update(105_000, 70.0, 3) // cool from here
        p.update(160_000, 70.0, 3)
        assertEquals(2, p.drop)
        assertTrue(p.update(165_000, 70.0, 3))
        assertEquals(1, p.drop)
        p.update(200_000, 70.0, 3)
        assertEquals(1, p.drop)
        assertTrue(p.update(225_000, 70.0, 3))
        assertEquals(0, p.drop)
    }

    @Test
    fun dropNeverExceedsWhatExists() {
        val p = ThermalPolicy(cfg)
        p.update(0, 85.0, 2)
        p.update(30_000, 85.0, 2)
        assertEquals(2, p.drop)
        p.update(31_000, 85.0, 1) // the chosen quality was lowered meanwhile
        assertEquals(1, p.drop)
    }

    @Test
    fun pacerHoldsAFastHostToTheCap() {
        val f = FramePacer(30)
        assertEquals(0, f.waitNs(1_000_000_000L))
        f.started(1_000_000_000L)
        // A 60 Hz host comes back after 16.7 ms: wait until ~31.3 ms (period - 2 ms slack).
        assertEquals(33_333_333L - 2_000_000L - 16_700_000L, f.waitNs(1_016_700_000L))
        // A host already pacing at 30 fps (a little early from jitter) is not held.
        assertEquals(0, f.waitNs(1_000_000_000L + 32_000_000L))
        f.fps = 20
        assertEquals(50_000_000L, f.periodNs)
    }
}

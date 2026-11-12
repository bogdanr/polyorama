package io.github.bogdanr.polyorama.core.lamp

import io.github.bogdanr.polyorama.core.lamp.ScreenLight.Kind
import io.github.bogdanr.polyorama.core.lamp.ScreenLight.Mode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenLightTest {
    private fun lit(k: Kind, at: Long = 1000) = ScreenLight().apply { lamp(true, 0); kind(k, at) }

    @Test fun unknownUntilTheLauncherSays() {
        assertEquals(Mode.NONE, ScreenLight().mode(100))
    }

    @Test fun lampOffIsAlwaysMeasurable() {
        val s = lit(Kind.OTHER)
        assertEquals(Mode.NONE, s.mode(2000))
        s.lamp(false, 3000)
        assertEquals(Mode.OFF, s.mode(3000))
        s.kind(Kind.DRAWN, 3500) // a scene paused in the dark doesn't matter
        assertEquals(Mode.OFF, s.mode(9000))
    }

    @Test fun menuClockAndBlackAreDark() {
        for (k in listOf(Kind.MENU, Kind.CLOCK, Kind.BLACK)) assertEquals(Mode.LIT_DARK, lit(k).mode(2000), k.id)
        assertEquals(Mode.NONE, lit(Kind.OTHER).mode(2000))
    }

    @Test fun aSceneNeedsAFreshDarkMeter() {
        val s = lit(Kind.DRAWN, 1000)
        assertEquals(Mode.NONE, s.mode(1500)) // no meter yet
        s.meter(0.01, 2000)
        assertEquals(Mode.LIT_DARK, s.mode(2500))
        s.meter(0.2, 3000)
        assertEquals(Mode.NONE, s.mode(3000))
    }

    @Test fun aMeterFromTheSceneBeforeDoesNotCount() {
        val s = lit(Kind.DRAWN, 1000)
        s.meter(0.01, 2000)
        s.kind(Kind.OTHER, 3000)
        s.kind(Kind.DRAWN, 4000) // a new scene: the old dark value says nothing about it
        assertEquals(Mode.NONE, s.mode(4500))
    }

    @Test fun aReadInFlightAcrossASceneChangeDoesNotCount() {
        val s = lit(Kind.DRAWN, 0)
        s.kind(Kind.OTHER, 1000)
        s.kind(Kind.DRAWN, 1100)          // the bright scene took over
        s.meter(0.0, atMs = 1050, nowMs = 1200) // a frame of the black change-over, read back late
        assertEquals(Mode.NONE, s.mode(1200))
    }

    @Test fun twinklingSceneDoesNotFlap() {
        val s = lit(Kind.DRAWN, 0)
        s.meter(0.02, 1000)
        s.meter(ScreenLight.MAX_LIT * 1.3, 2000) // over the entry, under the leave threshold
        assertEquals(Mode.LIT_DARK, s.mode(2000))
        s.meter(ScreenLight.MAX_LIT * 2, 3000)
        assertEquals(Mode.NONE, s.mode(3000))
        s.meter(ScreenLight.MAX_LIT * 1.3, 4000) // back under the leave threshold is not enough to enter
        assertEquals(Mode.NONE, s.mode(4000))
    }

    @Test fun aSilentMeterGoesUnknownWhenItWentStale() {
        val s = lit(Kind.DRAWN, 0)
        s.meter(0.01, 1000)
        val staleAt = 1000 + ScreenLight.METER_FRESH_MS + 1
        assertEquals(Mode.NONE, s.mode(60_000))
        assertEquals(staleAt, s.since(60_000))
        // A burst that ended before the meter went stale still counts.
        assertTrue(s.covers(true, 1200, staleAt - 10, 60_000))
        assertFalse(s.covers(true, 1200, staleAt + 10, 60_000))
    }

    @Test fun coversNeedsOneModeOverTheWholeWindow() {
        val s = lit(Kind.MENU, 1000)
        assertTrue(s.covers(true, 1500, 2500, 3000))
        assertFalse(s.covers(false, 1500, 2500, 3000)) // a lamp-off reading while lit
        assertFalse(s.covers(true, 500, 2500, 3000))   // started before the menu showed
        s.kind(Kind.DRAWN, 4000)                        // a bright scene starts mid-burst
        s.meter(0.5, 4500)
        assertFalse(s.covers(true, 3500, 4600, 5000))
        assertTrue(s.covers(true, 2000, 3900, 5000))    // a burst over before it still counts
    }

    @Test fun lampOffWindow() {
        val s = lit(Kind.MENU, 0)
        s.lamp(false, 10_000)
        assertTrue(s.covers(false, 20_000, 22_000, 23_000))
        assertFalse(s.covers(false, 9_000, 11_000, 23_000))
        s.lamp(true, 30_000)
        assertFalse(s.covers(false, 29_000, 31_000, 32_000))
        assertTrue(s.covers(true, 30_500, 31_500, 32_000))
    }
}

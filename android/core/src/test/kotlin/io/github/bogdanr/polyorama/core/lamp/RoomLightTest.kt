package io.github.bogdanr.polyorama.core.lamp

import io.github.bogdanr.polyorama.core.lamp.RoomLight.Classifier
import io.github.bogdanr.polyorama.core.lamp.RoomLight.Gate
import io.github.bogdanr.polyorama.core.lamp.RoomLight.Level
import io.github.bogdanr.polyorama.core.lamp.RoomLight.Reading
import io.github.bogdanr.polyorama.core.lamp.RoomLight.Source
import io.github.bogdanr.polyorama.core.lamp.RoomLight.Thresholds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RoomLightTest {
    private val t = Thresholds(dimFrom = 2.0, brightFrom = 10.0, down = 0.75)

    @Test fun levelsByThreshold() {
        assertEquals(Level.DARK, RoomLight.level(0.5, t))
        assertEquals(Level.DIM, RoomLight.level(2.0, t))
        assertEquals(Level.DIM, RoomLight.level(9.9, t))
        assertEquals(Level.BRIGHT, RoomLight.level(10.0, t))
    }

    @Test fun firstReadingSetsTheLevelAtOnce() {
        assertEquals(Level.BRIGHT, Classifier(t).update(50.0))
    }

    @Test fun oneOddReadingDoesNotFlip() {
        val c = Classifier(t)
        c.update(1.0)
        assertEquals(Level.DARK, c.update(20.0)) // a door opened onto a lit hall
        assertEquals(Level.DARK, c.update(1.0))
        assertEquals(Level.DARK, c.update(20.0))
        assertEquals(Level.BRIGHT, c.update(20.0)) // two in a row
    }

    @Test fun goesDownOnlyBelowTheBand() {
        val c = Classifier(t)
        c.update(12.0)
        // 8 is under bright's start (10) but above 10 * 0.75: still bright.
        repeat(3) { assertEquals(Level.BRIGHT, c.update(8.0)) }
        c.update(7.0)
        assertEquals(Level.DIM, c.update(7.0))
        // 1.6 is dark by threshold but inside dim's band (2 * 0.75 = 1.5).
        repeat(3) { assertEquals(Level.DIM, c.update(1.6)) }
        c.update(1.0)
        assertEquals(Level.DARK, c.update(1.0))
    }

    @Test fun brightStraightToDark() {
        val c = Classifier(t)
        c.update(30.0)
        c.update(0.2)
        assertEquals(Level.DARK, c.update(0.2))
    }

    private fun r(unit: String, src: Source, level: Level = Level.DIM, at: Long = 1000, age: Long = 0) =
        Reading(unit, src, level, 1.0, at, age)

    @Test fun lowestKinectWins() {
        val now = 2000L
        val p = RoomLight.pick(listOf(r("u3", Source.KINECT), r("u1", Source.CAMERA), r("u2", Source.KINECT)), now)
        assertEquals("u2", p?.unit)
    }

    @Test fun cameraOnlyWithoutKinect() {
        val now = 2000L
        val p = RoomLight.pick(listOf(r("u3", Source.CAMERA), r("u2", Source.CAMERA)), now)
        assertEquals("u2", p?.unit)
    }

    @Test fun silentUnitGivesWay() {
        val now = RoomLight.FRESH_MS + 10_000
        val p = RoomLight.pick(listOf(r("u1", Source.KINECT, at = 0), r("u2", Source.KINECT, at = now - 1000)), now)
        assertEquals("u2", p?.unit)
        assertNull(RoomLight.pick(listOf(r("u1", Source.KINECT, at = 0)), now))
    }

    @Test fun gate() {
        val now = 10_000L
        val bright = r("u1", Source.KINECT, Level.BRIGHT, at = now)
        val dim = r("u1", Source.KINECT, Level.DIM, at = now)
        val dark = r("u1", Source.KINECT, Level.DARK, at = now)
        assertTrue(RoomLight.blocks(Gate.DIM, bright, now))
        assertFalse(RoomLight.blocks(Gate.DIM, dim, now))
        assertTrue(RoomLight.blocks(Gate.DARK, dim, now))
        assertFalse(RoomLight.blocks(Gate.DARK, dark, now))
        assertFalse(RoomLight.blocks(Gate.ANY, bright, now))
    }

    @Test fun noOrOldReadingNeverBlocks() {
        val now = 10_000L
        assertFalse(RoomLight.blocks(Gate.DARK, null, now))
        val old = r("u1", Source.KINECT, Level.BRIGHT, at = now, age = RoomLight.VALID_MS + 1)
        assertFalse(RoomLight.blocks(Gate.DARK, old, now))
    }

    @Test fun savedReadingRoundTrips() {
        val r = Reading("u1", Source.KINECT, Level.BRIGHT, 14.5, 0, 0)
        val line = RoomLight.encode(r, wallMs = 1_000_000)
        val back = RoomLight.decode(line, nowMs = 50, wallNowMs = 1_060_000)!!
        assertEquals(Level.BRIGHT, back.level)
        assertEquals(60_000L, back.ageMs)
        assertEquals(50L, back.atMs)
        assertNull(RoomLight.decode(line, 50, 1_000_000 + RoomLight.VALID_MS + 1))
        assertNull(RoomLight.decode("garbage", 50, 1_000_000))
    }

    @Test fun litReadingRoundTrips() {
        val r = Reading("u1", Source.KINECT, Level.DIM, 2.5, 0, 0, lit = true)
        val back = RoomLight.decode(RoomLight.encode(r, wallMs = 1_000_000), nowMs = 50, wallNowMs = 1_000_500)!!
        assertTrue(back.lit)
        assertFalse(RoomLight.decode("u1 kinect dim 2.5 1000000", 50, 1_000_500)!!.lit) // a v1 file
        assertNull(RoomLight.decode("u1 kinect dim 2.5 1000000 x", 50, 1_000_500))
    }

    @Test fun litReadingLosesTheLampsShare() {
        val o = t.copy(litOffset = 0.4)
        assertEquals(1.6, RoomLight.corrected(2.0, o, lit = true), 1e-9)
        assertEquals(2.0, RoomLight.corrected(2.0, o, lit = false), 1e-9)
        assertEquals(0.0, RoomLight.corrected(0.1, o, lit = true), 1e-9)
    }

    @Test fun seededClassifierKeepsItsLevel() {
        val c = Classifier(t)
        c.seed(Level.BRIGHT)
        assertEquals(Level.BRIGHT, c.update(1.0)) // one dark reading is not enough after a restart
    }

    @Test fun gateIds() {
        assertEquals(listOf("any", "dim", "dark"), Gate.ids)
        assertEquals(Gate.DIM, Gate.of(null))
        assertEquals(Gate.DARK, Gate.of("dark"))
    }
}

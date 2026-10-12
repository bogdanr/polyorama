package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.sky.Moon
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import io.github.bogdanr.polyorama.core.sky.Sun
import io.github.bogdanr.polyorama.core.sky.V3
import java.time.Instant
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MoonTest {
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test
    fun knownFullAndNewMoons() {
        // Full moon 2024-04-23 23:49 UTC, new moon 2024-04-08 18:21 UTC (the total eclipse).
        assertTrue(Moon.phase(ms("2024-04-23T23:49:00Z")).illuminated > 0.99)
        assertTrue(Moon.phase(ms("2024-04-08T18:21:00Z")).illuminated < 0.01)
        // First quarter 2024-04-15 19:13 UTC: half lit, waxing.
        val q = Moon.phase(ms("2024-04-15T19:13:00Z"))
        assertTrue(abs(q.illuminated - 0.5) < 0.03, "first quarter ${q.illuminated}")
        assertTrue(q.waxing)
        assertFalse(Moon.phase(ms("2024-04-30T11:27:00Z")).waxing) // last quarter
    }

    @Test
    fun librationStaysInItsRealRange() {
        var t = ms("2026-01-01T00:00:00Z")
        repeat(400) {
            val l = Moon.libration(t)
            assertTrue(abs(l.lonDeg) < 8.5 && abs(l.latDeg) < 7.0, "$l")
            t += 86_400_000L
        }
    }

    @Test
    fun sunDirectionMatchesThePhase() {
        val full = Moon.sunDir(0.0, true)
        assertTrue(full[2] > 0.99) // behind the viewer
        val half = Moon.sunDir(90.0, true)
        assertTrue(half[0] > 0.9 && abs(half[2]) < 1e-9) // from the right, waxing
        assertTrue(Moon.sunDir(90.0, false)[0] < -0.9)
        assertTrue(Moon.earthshine(150.0) > Moon.earthshine(60.0))
        assertTrue(Moon.earthshine(0.0) < 1e-9)
    }
}

class SunTest {
    @Test
    fun equatorTurnsFasterThanThePoles() {
        assertEquals(1.0, Sun.rateRatio(0.0), 1e-12)
        assertEquals(0.81, Sun.rateRatio(Math.toRadians(60.0)), 0.01) // ~25 vs ~31 days
    }

    @Test
    fun rotationMovesFeaturesLeftToRight() {
        val p = V3.ll(0.0, 0.0)
        val later = Sun.toView(p, 10.0, 600.0)
        assertTrue(later.x > 0.0) // west limb is on the right in sky images
        assertEquals(1.0, later.len(), 1e-9)
    }

    @Test
    fun aRigidTurnKeepsAFilamentsLength() {
        val a = V3.ll(0.0, Math.toRadians(20.0))
        val b = V3.ll(0.2, Math.toRadians(45.0))
        val len0 = (a - b).len()
        val ang = Sun.angle(Math.toRadians(32.5), 36_000.0, 600.0) // ten hours of "show" rotation
        assertEquals(len0, (Sun.toViewAt(a, ang) - Sun.toViewAt(b, ang)).len(), 1e-9)
        // Per-point rates would have torn it apart.
        assertTrue((Sun.toView(a, 36_000.0, 600.0) - Sun.toView(b, 36_000.0, 600.0)).len() > len0 * 1.5)
    }

    @Test
    fun spotsAndProminencesAreDeterministicAndBounded() {
        for (a in 0..2) {
            val s = Sun.spots(42, a)
            assertEquals(s, Sun.spots(42, a))
            assertTrue(s.size in 1..Sun.MAX_SPOTS)
            assertTrue(s.all { abs(Math.toDegrees(kotlin.math.asin(it.dir.y))) < 40 }, "royal belts only")
            assertTrue(Sun.prominences(42, a).size <= Sun.MAX_PROMINENCES)
        }
        assertTrue(Sun.spots(1, 2).size > Sun.spots(1, 0).size)
    }

    @Test
    fun eruptionsAreSharedRareAndFlashSafe() {
        val every = Sun.everyS("rare")
        assertNull(Sun.eruption(7, Sun.everyS("never"), 1234.0))
        // Over a day: about one per ten minutes, never overlapping.
        val starts = io.github.bogdanr.polyorama.core.scene.Events.between(7, Sun.KIND_ERUPTION, every, 0.0, 86_400.0)
        assertTrue(starts.size in 140..148)
        val e0 = starts.first()
        val mid = Sun.eruption(7, every, e0.startS + 20.0)
        assertNotNull(mid)
        assertEquals(mid, Sun.eruption(7, every, e0.startS + 20.0)) // every wall sees the same
        // Gain never jumps: at most MAX_GAIN, and less than 1/3 of it per 1/3 s (≤ 3 Hz rule).
        var prev = 0.0
        var t = 0.0
        while (t < Sun.ERUPTION_S) {
            val g = Sun.eruptionAt(t, 0.3, 0.7).gain
            assertTrue(g <= Sun.MAX_GAIN + 1e-9)
            assertTrue(abs(g - prev) < Sun.MAX_GAIN / 3, "gain step at $t")
            prev = g
            t += 1.0 / 3
        }
        val cme = Sun.eruptionAt(30.0, 0.9, 0.7)
        assertTrue(cme.cmeDist > 4.0, "the front reaches the side walls (${cme.cmeDist} radii)")
    }
}

class SkyLayoutTest {
    @Test
    fun heroIsNeverSplitBySeam() {
        for (walls in 1..5) {
            val x = SkyLayout.heroX(walls)
            val r = SkyLayout.heroRadius("fill", 0.9)
            val wall = SkyLayout.heroWall(walls)
            assertTrue(x - r >= wall * SkyLayout.W && x + r <= (wall + 1) * SkyLayout.W, "walls=$walls")
        }
        assertEquals(1, SkyLayout.heroWall(3))
        assertEquals(0, SkyLayout.heroWall(2))
    }

    @Test
    fun planetsStayOffTheHeroWallWhenThereIsRoom() {
        for (walls in 2..5) {
            val hero = SkyLayout.heroWall(walls)
            for (p in SkyLayout.planets(walls)) {
                val w = (p.x / SkyLayout.W).toInt()
                assertTrue(w != hero && w in 0 until walls, "walls=$walls $p")
                // Saturn's rings (2.3 r) stay on its wall.
                assertTrue(p.x - 2.3 * p.r >= w * SkyLayout.W && p.x + 2.3 * p.r <= (w + 1) * SkyLayout.W)
            }
        }
        // Alone: the planets sit beside the disc, not on it.
        val r = SkyLayout.heroRadius("fill", 0.9)
        for (p in SkyLayout.planets(1)) {
            val dx = p.x - SkyLayout.heroX(1); val dy = p.y - SkyLayout.HERO_Y
            assertTrue(kotlin.math.sqrt(dx * dx + dy * dy) > r + 2.3 * p.r, "$p")
        }
    }

    @Test
    fun outerPlanetsAreAlwaysNearlyFull() {
        for (k in SkyLayout.Kind.values()) for (side in listOf(-1.0, 1.0)) {
            val l = SkyLayout.planetLight(k, side)
            assertEquals(1.0, kotlin.math.sqrt(l[0] * l[0] + l[1] * l[1] + l[2] * l[2]), 1e-9)
            assertTrue(l[0] * side > 0, "$k lit from the Sun's side")
        }
        // Jupiter and Saturn never show a night side from Earth (phase angle < 12 degrees).
        for (k in listOf(SkyLayout.Kind.JUPITER, SkyLayout.Kind.SATURN))
            assertTrue(SkyLayout.planetLight(k, 1.0)[2] > kotlin.math.cos(Math.toRadians(12.0)))
    }
}

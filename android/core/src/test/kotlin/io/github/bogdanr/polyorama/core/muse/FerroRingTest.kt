package io.github.bogdanr.polyorama.core.muse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FerroRingTest {
    private fun run(f: FerroRing, from: Double, s: Double, breath: Double = 0.5, tension: Double = 0.0, sync: Double = 0.0,
                    closed: Boolean = false, deep: Double = 0.0, relaxedS: Double = 0.0): Double {
        var t = from
        while (t < from + s - 1e-9) { t += 1.0 / 30; f.update(t, breath, tension, sync, closed, deep, relaxedS) }
        return t
    }

    private fun spread(f: FerroRing) = f.outer.maxOrNull()!! - f.outer.filter { it > f.inner.min() }.minOrNull()!!

    @Test
    fun aRelaxedFaceIsASmoothRingAndAClenchSpikesAtOnce() {
        val f = FerroRing()
        var t = run(f, 0.0, 8.0, sync = 1.0)
        val calm = f.outer.max() - f.outer.min()
        assertEquals(0.0, f.spikes)
        assertTrue(calm < 60.0, "a calm ring is uneven (and open) but has no spikes: $calm")
        t = run(f, t, 0.3, sync = 1.0, tension = 1.5)
        assertTrue(f.spikes > 0.8, "spikes ${f.spikes} after 0.3 s")
        assertTrue(f.outer.max() - f.outer.min() > calm + 50, "spike height ${f.outer.max() - f.outer.min()}")
        run(f, t, 12.0, sync = 1.0)
        assertEquals(0.0, f.spikes, "melted back (slowly: it is viscous)")
    }

    @Test
    fun theEntitysOwnVoiceRaisesLobesOutwardAndTheHeardOneDrawsThemInward() {
        val f = FerroRing(3, FerroRing.Look.CHROME, marking = false)
        var t = run(f, 0.0, 4.0, sync = 1.0)
        val out0 = f.outer.max(); val in0 = f.inner.filter { it > 1f }.min()
        // it speaks: syllables at ~5 a second, each its own lobes
        var tallest = 0f; var step = 0f
        repeat(60) { k ->
            f.voices(if (k % 6 < 3) 1.0 else 0.15, 0.0); if (k % 6 == 0) f.syllable(true)
            val before = f.outer.copyOf()
            t = run(f, t, 1.0 / 30, sync = 1.0)
            tallest = maxOf(tallest, f.outer.max())
            step = maxOf(step, (0 until FerroRing.N).maxOf { kotlin.math.abs(f.outer[it] - before[it]) })
        }
        assertTrue(tallest > out0 + 55, "lobes out ${tallest - out0} px")
        assertTrue(f.inner.filter { it > 1f }.min() > in0 - 30, "speaking draws nothing inward")
        assertTrue(step < 60, "a liquid that snaps up with a syllable in two frames, not a flicker: $step px in a frame")
        f.voices(0.0, 0.0); t = run(f, t, 2.0, sync = 1.0)
        assertTrue(f.outer.max() < out0 + 12, "sunk back ${f.outer.max() - out0}")
        // it listens: lobes drawn toward its centre, the outer edge stays (or comes in)
        f.voices(0.0, 1.0); f.syllable(false); t = run(f, t, 0.6, sync = 1.0)
        assertTrue(f.inner.filter { it > 1f }.min() < in0 - 40, "lobes in ${in0 - f.inner.filter { it > 1f }.min()} px")
        assertTrue(f.outer.max() <= out0 + 4, "listening swells nothing outward")
        f.voices(0.0, 0.0); run(f, t, 2.0, sync = 1.0)
        assertEquals(0.0, f.heard)
    }

    @Test
    fun theOpeningNarrowsAsHeartAndBreathLockButNeverShuts() {
        val f = FerroRing()
        fun open() = (0 until FerroRing.N).count { f.outer[it] - f.inner[it] < 0.5f }
        var t = run(f, 0.0, 8.0, sync = 0.0)
        val wide = open()
        run(f, t, 10.0, sync = 1.0)
        assertTrue(open() in 1 until wide / 3, "open ${open()} of ${FerroRing.N}, was $wide")
    }

    @Test
    fun inkSplattersFromItsSplashPointsAndDriesBack() {
        val f = FerroRing(look = FerroRing.Look.INK)
        val buf = FloatArray(6 * FerroRing.MAX_TENDRILS)
        var t = run(f, 0.0, 3.0, sync = 1.0)
        assertEquals(0, f.tendrilData(buf))
        t = run(f, t, 0.6, sync = 1.0, tension = 1.2)
        assertTrue(f.tendrilData(buf) >= 10, "tendrils ${f.tendrilData(buf)}")
        run(f, t, 15.0, sync = 1.0)
        assertEquals(0, f.tendrilData(buf))
    }

    @Test
    fun aHeartbeatRunsRoundFromTheTop() {
        val f = FerroRing()
        var t = run(f, 0.0, 8.0, sync = 1.0)
        val base = f.outer[FerroRing.N / 4]
        f.beat(t)
        t = run(f, t, 0.37, sync = 1.0)  // half a turn takes 0.75 s: at 3 o'clock half-way
        assertTrue(f.outer[FerroRing.N / 4] > base + 5, "bulge at 3 o'clock: ${f.outer[FerroRing.N / 4] - base}")
        run(f, t, 1.0, sync = 1.0)
        assertEquals(base, f.outer[FerroRing.N / 4], 0.5f)
    }

    @Test
    fun closedEyesAndRelaxedTimeWriteMarksThatStay() {
        val f = FerroRing()
        var t = run(f, 0.0, 2.0, sync = 1.0)
        t = run(f, t, 60.0, sync = 1.0, closed = true, deep = 0.8)
        assertTrue(f.marks.size >= 3, "marks ${f.marks.size}")
        val n = f.marks.size
        run(f, t, 20.0, sync = 1.0, relaxedS = 65.0)
        assertTrue(f.marks.size >= n + 2, "marks ${f.marks.size} from $n")  // + droplets still landing
        val saved = f.marksList()
        val g = FerroRing(); g.restore(saved); g.settle()
        assertEquals(saved, g.marksList())
        assertTrue(spread(g) > 5)
    }
}

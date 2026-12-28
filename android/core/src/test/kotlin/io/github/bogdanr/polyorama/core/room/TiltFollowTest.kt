package io.github.bogdanr.polyorama.core.room

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TiltFollowTest {
    /** Drives a [TiltFollow] at the pace it asks for; [tilt] = the pitch at a time (ms). */
    private class Run(val f: TiltFollow, var now: Long = 0) {
        val changes = mutableListOf<Pair<Long, Double>>()
        var reads = 0
        fun go(ms: Long, roll: Double = 0.0, tilt: (Long) -> Double) {
            val end = now + ms
            while (now < end) {
                reads++
                if (f.feed(tilt(now), roll, now)) changes += now to f.angles!!.first
                now += if (f.fast) TiltFollow.FAST_MS else TiltFollow.REST_MS
            }
        }
    }
    private fun at(p: Double) = Run(TiltFollow(p to 0.0))

    @Test fun noiseNeverMovesThePicture() {
        val rnd = Random(1)
        val r = at(-10.0)
        // An hour of 0.7° noise with a wild reading now and then.
        r.go(3_600_000) { -10.0 + (rnd.nextDouble() - 0.5) * 1.4 + if (rnd.nextInt(50) == 0) 6.0 else 0.0 }
        assertEquals(0, r.changes.size, "${r.changes}")
        assertTrue(r.reads < 5_000, "reads ${r.reads}")
    }

    @Test fun aNudgeBelowTwoDegreesIsLeftAndSeveralAddUp() {
        val r = at(0.0)
        r.go(20_000) { 1.2 }; assertEquals(0, r.changes.size)
        r.go(20_000) { 2.4 }
        assertEquals(2.4, r.f.angles!!.first, 0.05)
        assertFalse(r.f.fast)
    }

    @Test fun thePictureFollowsAMoveAndEndsExact() {
        val r = at(0.0)
        r.go(5_000) { 0.0 }
        val t0 = r.now
        r.go(3_000) { (it - t0) / 3000.0 * 12 }
        assertTrue(r.changes.size >= 5, "live steps: ${r.changes}")
        assertTrue(r.changes.first().first - t0 < 2_200, "started ${r.changes.first().first - t0} ms after the move")
        r.go(2_500) { 12.0 }
        assertFalse(r.f.fast, "still going 2.5 s after it stopped")
        assertEquals(12.0, r.f.angles!!.first, 0.15)
        val n = r.changes.size
        r.go(600_000) { 12.0 + sin(it / 700.0) * 0.5 }
        assertEquals(n, r.changes.size)
    }

    @Test fun everyWobbleEndsAndTheShakyTableIsLeftAlone() {
        for (amp in listOf(0.5, 1.0, 2.0, 3.0, 5.0)) for (hz in listOf(0.2, 0.7, 1.5, 4.0)) {
            val r = at(0.0)
            val rnd = Random(3)
            // Moved to 8° on a table that swings for half an hour: quiet after the first minutes.
            r.go(1_800_000) { 8 + amp * sin(2 * PI * hz * it / 1000.0) + (rnd.nextDouble() - 0.5) * 0.6 }
            val late = r.changes.filter { it.first > 400_000 }
            assertTrue(late.isEmpty(), "$amp° at $hz Hz still moves the picture: $late")
            assertTrue(abs(r.f.angles!!.first - 8) <= maxOf(1.0, amp * 1.01), "$amp° at $hz Hz: ${r.f.angles}")
        }
    }

    @Test fun aimingInSeveralGoesIsNotAShakyTable() {
        val r = at(0.0)
        for (k in 1..8) { r.go(6_000) { k * 3.0 }; assertFalse(r.f.unstable, "go $k") }
        assertEquals(24.0, r.f.angles!!.first, 0.1)
    }

    @Test fun shakyIsReleasedByFitNowAndByCalm() {
        fun shaken(): Run { val r = at(0.0); var i = 0; while (!r.f.unstable && i++ < 40) r.go(5_000) { 6 * sin(it / 700.0) }; assertTrue(r.f.unstable); return r }
        val a = shaken()
        a.go(5_000) { 4.0 }; val held = a.f.angles
        a.f.refit(a.now)
        assertFalse(a.f.unstable); assertEquals(4.0, a.f.angles!!.first, 0.01); assertTrue(held != a.f.angles)
        val b = shaken()
        b.go(TiltFollow.CALM_MS + 5_000) { b.f.angles!!.first }
        assertFalse(b.f.unstable)
    }

    @Test fun aKnockThatComesBackKeepsTheSamePicture() {
        val r = at(5.0)
        r.go(3_000) { 5.1 }; r.go(1_500) { 9.0 }; r.go(5_000) { 5.1 }
        assertEquals(5.0, r.f.angles!!.first)
    }

    @Test fun theFirstReadingsSettleBeforeTheyAreUsed() {
        val r = Run(TiltFollow())
        r.go(1_000) { 7.0 }
        assertEquals(null, r.f.angles)
        r.go(2_000) { 7.0 }
        assertEquals(7.0, r.f.angles!!.first, 1e-9)
    }
}

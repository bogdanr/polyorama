package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FocusSearchTest {
    /**
     * A lens with its sharpest point at [peak] (steps from the start): sharpness falls off like a blur
     * (broad tails, [width] steps to half), ±[noise] per reading, [play] steps lost on a reversal like the
     * HY450's gears, and optional ends of travel.
     */
    class Sim(val peak: Int, val noise: Double = 0.03, val play: Int = 7, val flat: Boolean = false, val width: Double = 60.0,
              val lo: Int = -3000, val hi: Int = 3000, seed: Int = 1) : FocusSearch.Lens {
        var at = 0
        var moves = 0
        private var lastUp: Boolean? = null
        private var slack = 0
        private val rnd = Random(seed)
        fun truth(p: Int): Double = if (flat) 0.15 else 0.05 + 0.5 / (1 + ((p - peak) / width).let { it * it })
        override fun move(up: Boolean, n: Int): Int {
            moves += n
            if (lastUp != null && lastUp != up) slack = play
            lastUp = up
            val lost = minOf(slack, n); slack -= lost
            val room = if (up) hi - at else at - lo
            val k = minOf(n - lost, room)
            at += if (up) k else -k
            return lost + k
        }
        override fun sharpness() = truth(at) * (1 + (rnd.nextDouble() * 2 - 1) * noise)
    }

    private fun near(sim: Sim, tol: Int = 8) = abs(sim.at - sim.peak) <= tol

    private fun check(peak: Int, seeds: IntRange = 1..20, mk: (Int) -> Sim = { Sim(peak = peak, seed = it) }) {
        for (seed in seeds) {
            val sim = mk(seed)
            val r = FocusSearch(sim).run()
            assertTrue(r.ok && near(sim), "peak $peak seed $seed ended at ${sim.at} (${r.error}): ${r.trace.takeLast(30)}")
        }
    }

    @Test fun nearbyEitherWay() { check(70); check(-90) }

    @Test fun alreadyInFocusStaysThere() {
        for (seed in 1..20) {
            val sim = Sim(peak = 2, seed = seed)
            val r = FocusSearch(sim).run()
            assertTrue(r.ok && near(sim), "seed $seed ended at ${sim.at}: ${r.trace}")
            assertTrue(sim.moves < 450, "an in-focus lens is not sent far: ${sim.moves} steps")
        }
    }

    /** p3 2026-12-04: about a thousand steps off; the old search looked ±180 and gave up. */
    @Test fun farOutOfFocusBothWays() { check(-1000); check(900) }

    @Test fun peakNearAnEndOfTravel() {
        check(-395) { Sim(peak = -395, lo = -400, seed = it) }
    }

    @Test fun anEndOnTheWrongSideIsNotTheAnswer() {
        check(300) { Sim(peak = 300, lo = -5, seed = it) }
    }

    @Test fun noChangeIsNotSuccess() {
        val sim = Sim(peak = 0, flat = true)
        val r = FocusSearch(sim).run()
        assertFalse(r.ok)
        assertTrue(abs(sim.at) <= 8, "back near the start, at ${sim.at}")
    }

    @Test fun stopsWhenCancelled() {
        val sim = Sim(peak = -1000)
        var reads = 0
        val lens = object : FocusSearch.Lens by sim {
            override fun sharpness(): Double { reads++; return sim.sharpness() }
            override fun cancelled() = reads >= 6
        }
        val r = FocusSearch(lens).run()
        assertFalse(r.ok)
        assertEquals(FocusSearch.CANCELLED, r.error)
    }

    @Test fun reportsProgress() {
        val seen = mutableListOf<FocusSearch.Progress>()
        val sim = Sim(peak = 200)
        FocusSearch(sim, onProgress = { seen += it }).run()
        assertTrue(seen.size > 5)
        assertTrue(seen.last().best > seen.first().start)
    }
}

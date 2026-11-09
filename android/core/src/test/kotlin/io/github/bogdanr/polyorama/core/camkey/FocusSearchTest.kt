package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FocusSearchTest {
    /**
     * A lens with its sharpest point at [peak] (in steps from the start), a soft shoulder far away (the
     * flat part where single steps change nothing), ±[noise] per reading and [play] steps lost on a
     * reversal, like the HY450's gears.
     */
    class Sim(val peak: Int, val noise: Double = 0.03, val play: Int = 7, val flat: Boolean = false, seed: Int = 1) : FocusSearch.Lens {
        var at = 0
        private var lastUp: Boolean? = null
        private var slack = 0
        private val rnd = Random(seed)
        fun truth(p: Int): Double = if (flat) 0.15 else 0.12 + 0.30 * exp(-((p - peak) / 18.0).let { it * it }) + 0.03 * exp(-abs(p - peak) / 80.0)
        override fun move(up: Boolean, n: Int): Boolean {
            var k = n
            if (lastUp != null && lastUp != up) slack = play
            lastUp = up
            val lost = minOf(slack, k); slack -= lost; k -= lost
            at += if (up) k else -k
            return true
        }
        override fun sharpness() = truth(at) * (1 + (rnd.nextDouble() * 2 - 1) * noise)
    }

    private fun near(sim: Sim) = abs(sim.at - sim.peak) <= 6

    @Test fun farOutOfFocusUpwards() {
        for (seed in 1..20) {
            val sim = Sim(peak = 70, seed = seed)
            val r = FocusSearch(sim).run()
            assertTrue(r.ok && near(sim), "seed $seed ended at ${sim.at}: ${r.trace}")
        }
    }

    @Test fun farOutOfFocusDownwards() {
        for (seed in 1..20) {
            val sim = Sim(peak = -90, seed = seed)
            val r = FocusSearch(sim).run()
            assertTrue(r.ok && near(sim), "seed $seed ended at ${sim.at}: ${r.trace}")
        }
    }

    @Test fun alreadyInFocusStaysThere() {
        for (seed in 1..20) {
            val sim = Sim(peak = 2, seed = seed)
            val r = FocusSearch(sim).run()
            assertTrue(r.ok && near(sim), "seed $seed ended at ${sim.at}: ${r.trace}")
        }
    }

    @Test fun noChangeIsNotSuccess() {
        val sim = Sim(peak = 0, flat = true)
        val r = FocusSearch(sim).run()
        assertFalse(r.ok)
        assertTrue(abs(sim.at) <= 8, "back near the start, at ${sim.at}")
    }
}

package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FocusScanTest {
    /**
     * A lens and camera like p3's (2026-12-08 sweeps): the sharpest point at [peak] (steps from the start), the
     * small squares' reading falling ~5 % 25 steps away and ~15 % at 50, the tiles' far more slowly; 0.2 % noise a
     * frame; a frame every 40 ms showing where the lens was [lag] frames before; the motor 2 steps a frame in
     * writes of up to 18, [play] steps lost on a reversal, a share [lossDown] of the steps down lost, ends at
     * [lo] / [hi] where the lens stops and the count runs on (the driver refuses after 200 more).
     */
    class Sim(val peak: Double, val lo: Double = -5000.0, val hi: Double = 5000.0, val play: Int = 8, val lossDown: Double = 0.0,
              val lag: Int = 2, val noise: Double = 0.002, val flat: Boolean = false, seed: Int = 1,
              val cancelAfterMs: Long = Long.MAX_VALUE, val width: Double = 110.0) : FocusScan.Rig {
        var x = 0.0; var t = 0L; var steps = 0
        private var left = 0; private var chunkLeft = 0; private var chunk = 18; private var up = true
        private var lastUp: Boolean? = null; private var slack = 0; private var grind = 0; private var refused = false
        private val hist = ArrayDeque<Double>()
        private val rnd = Random(seed)
        fun fine(p: Double) = if (flat) 0.1 else 0.02 + 0.5 / (1 + ((p - peak) / width).let { it * it })
        fun coarse(p: Double) = if (flat) 0.3 else 0.05 + 0.4 / (1 + ((p - peak) / 600).let { it * it })

        private fun step() {
            steps++
            if (lastUp != null && lastUp != up) { slack = play; grind = 0 }
            lastUp = up
            if (slack > 0) { slack--; return }
            val dx = if (up) 1.0 else -(1 - lossDown)
            val nx = x + dx
            if (nx > hi || nx < lo) { x = nx.coerceIn(lo, hi); if (++grind > 200) { refused = true; left = 0; chunkLeft = 0 } } else x = nx
        }
        private fun tick(n: Int) { repeat(n) { if (chunkLeft == 0 && left > 0) { chunkLeft = minOf(chunk, left) }; if (chunkLeft > 0) { step(); chunkLeft--; left-- } } }

        override fun move(up: Boolean, steps: Int, chunk: Int) {
            halt()
            if (refused && up != lastUp) refused = false
            if (refused) return
            this.up = up; this.chunk = chunk; left = steps; chunkLeft = 0
        }
        // The agent's rig flushes the camera's queue after a stop: the next frames are new.
        override fun halt() { left = chunkLeft; while (chunkLeft > 0) { tick(1); t += 20 }; left = 0; hist.clear() }
        override fun finish() { while (left > 0 || chunkLeft > 0) { tick(1); t += 20 }; hist.clear() }
        override fun moving() = left > 0 || chunkLeft > 0
        override fun refused() = refused
        override fun read(): FocusScan.Reading {
            tick(2); t += 40
            hist.addLast(x); while (hist.size > lag + 1) hist.removeFirst()
            val p = hist.first()
            fun n() = 1 + rnd.nextDouble(-1.0, 1.0) * noise * 1.7
            return FocusScan.Reading(fine(p) * n(), coarse(p) * n())
        }
        override fun nowMs() = t
        override fun cancelled() = t > cancelAfterMs
    }

    private fun run(sim: Sim, firstUp: Boolean = true, known: Double? = null) = FocusScan(sim, firstUp, known).run()

    /** The trace without its per-frame lines. */
    private fun events(r: FocusScan.Result) = r.trace.filterNot { Regex("^[a-z] \\d").containsMatchIn(it) }

    /** [tol]: steps from the peak; a 1 % drop on the default lens is ~11 steps, the noise's limit. */
    private fun check(mk: (Int) -> Sim, maxMs: Long, tol: Double = 15.0, seeds: IntRange = 1..12, firstUp: Boolean = true) {
        val times = mutableListOf<Long>(); val offs = mutableListOf<Double>()
        for (seed in seeds) {
            val s = mk(seed); val r = run(s, firstUp); times += r.ms; offs += abs(s.x - s.peak.coerceIn(s.lo, s.hi))
        }
        println("peak ${mk(1).peak}${if (firstUp) "" else " (down first)"}: ms ${times.min()}..${times.max()} (mean ${times.average().toLong()}), off ≤ %.1f steps".format(offs.max()))
        for (seed in seeds) {
            val sim = mk(seed)
            val r = run(sim, firstUp)
            val target = sim.peak.coerceIn(sim.lo, sim.hi)
            assertTrue(r.ok && abs(sim.x - target) <= tol, "seed $seed: at %.1f, peak %.1f, %s; %s".format(sim.x, target, r.error, events(r)))
            assertTrue(r.ms <= maxMs, "seed $seed: ${r.ms} ms (max $maxMs)")
            assertTrue(r.end >= r.best * 0.975, "seed $seed: end ${r.end} vs best ${r.best}")
        }
    }

    @Test fun alreadySharpStaysAndIsQuick() = check({ Sim(peak = 0.0, seed = it) }, maxMs = 6500)

    @Test fun aLittleOffEitherWay() {
        check({ Sim(peak = 60.0, seed = it) }, maxMs = 6000)
        check({ Sim(peak = -70.0, seed = it) }, maxMs = 7500)
    }

    /** The owner's case: far out (p3 2026-12-04 was ~1000 steps off), the first sweep the wrong way. */
    @Test fun farOutBothWays() {
        check({ Sim(peak = -450.0, seed = it) }, maxMs = 20000)
        check({ Sim(peak = 400.0, seed = it) }, maxMs = 16000)
    }

    /** p1's lens (2026-12-08): 43 % softer 60 steps away. The last steps land within a few of the peak. */
    @Test fun aSteepLensEndsOnThePeak() {
        check({ Sim(peak = 60.0, width = 52.0, seed = it) }, maxMs = 5500, tol = 7.0)
        check({ Sim(peak = -80.0, width = 52.0, seed = it) }, maxMs = 6500, tol = 7.0)
        check({ Sim(peak = 0.0, width = 52.0, seed = it) }, maxMs = 6500, tol = 7.0)
    }

    /** The way back known (the lens moved since the last good focus): no search the wrong way. */
    @Test fun farOutWithTheWayBack() = check({ Sim(peak = -450.0, seed = it) }, maxMs = 14000, firstUp = false)

    /** Not moved since a good run and as sharp: done without moving; softer than then: a real run. */
    @Test fun alreadySharpByTheLastRun() {
        val sim = Sim(peak = 0.0)
        val r = run(sim, known = sim.fine(0.0))
        assertTrue(r.ok && r.ms <= 400 && sim.steps == 0, "${r.ms} ms, ${sim.steps} steps")
        assertEquals(sim.fine(0.0), r.best, 1e-9)
        val soft = Sim(peak = 50.0)
        val r2 = run(soft, known = soft.fine(50.0))
        assertTrue(r2.ok && soft.steps > 0 && abs(soft.x - 50) <= 10, "at ${soft.x}: ${events(r2)}")
    }

    /** p3: its sharpest is at (or past) its lower end; the lens goes there and stays. */
    @Test fun peakAtAnEndOfTravel() {
        for (seed in 1..8) {
            val sim = Sim(peak = -160.0, lo = -120.0, seed = seed)
            val r = run(sim)
            assertTrue(r.ok && abs(sim.x - sim.lo) <= 3 && r.atEnd, "seed $seed: at ${sim.x}, ${r.error} ${events(r)}")
            assertTrue(r.ms <= 9000, "${r.ms} ms")
        }
    }

    /** p3's motor: steps lost going down, gear play, the camera two frames late. Placed by the picture all the same. */
    @Test fun lostStepsAndPlay() {
        check({ Sim(peak = -60.0, lossDown = 0.25, play = 12, lag = 3, seed = it) }, maxMs = 8000)
        check({ Sim(peak = 80.0, lossDown = 0.25, play = 12, lag = 3, seed = it) }, maxMs = 8000)
        check({ Sim(peak = 0.0, lossDown = 0.25, play = 12, lag = 3, seed = it) }, maxMs = 7500)
    }

    @Test fun nothingChangesIsAnError() {
        val sim = Sim(peak = 0.0, flat = true, lo = -300.0, hi = 300.0)
        val r = run(sim)
        assertFalse(r.ok)
    }

    @Test fun stopEndsWhereItIs() {
        val sim = Sim(peak = -400.0, cancelAfterMs = 1500)
        val r = run(sim)
        assertFalse(r.ok)
        assertEquals(FocusScan.CANCELLED, r.error)
        assertFalse(sim.moving())
    }
}

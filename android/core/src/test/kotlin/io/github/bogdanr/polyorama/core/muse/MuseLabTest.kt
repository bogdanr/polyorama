package io.github.bogdanr.polyorama.core.muse

import io.github.bogdanr.polyorama.core.dsp.ZeroPhase
import io.github.bogdanr.polyorama.core.mood.MiniJson
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Muse lab plan (ML1-ML2): the parts' plans, the sample clock and the mind reader on the demo band. */
class MuseLabTest {
    @Test
    fun mindRunsFollowTheRules() {
        val runs = MindPlan.runs(42)
        assertEquals(MindPlan.GUIDED + MindPlan.SECRET, runs.size)
        assertEquals(MindPlan.GUIDED, runs.take(MindPlan.GUIDED).map { it.target }.toSet().size, "four different guided symbols")
        assertTrue(runs.drop(MindPlan.GUIDED).all { !it.guided })
        for (r in runs) {
            assertTrue(r.rounds in MindPlan.ROUNDS_MIN..MindPlan.ROUNDS_MAX)
            assertEquals(r.rounds * MindPlan.SYMBOLS, r.flashes.size)
            for (k in 0 until r.rounds) {
                val round = r.flashes.subList(k * MindPlan.SYMBOLS, (k + 1) * MindPlan.SYMBOLS).map { it.symbol }.toSet()
                assertEquals(MindPlan.SYMBOLS, round.size, "each symbol once per round")
            }
            for (i in 1 until r.flashes.size) {
                assertTrue(r.flashes[i].symbol != r.flashes[i - 1].symbol, "never twice in a row")
                val soa = r.flashes[i].atMs - r.flashes[i - 1].atMs
                assertTrue(soa in 650.0..850.0, "onset to onset $soa")
            }
            for (s in 0 until MindPlan.SYMBOLS) assertEquals(r.rounds, r.count(s))
        }
        // the same seed, the same sitting
        assertEquals(runs.map { r -> r.flashes.map { it.atMs } }, MindPlan.runs(42).map { r -> r.flashes.map { it.atMs } })
        val total = runs.sumOf { it.lengthMs } / 60_000
        assertTrue(total in 6.0..10.0, "flashing time $total min")
    }

    @Test
    fun flashesFadeInAndOut() {
        val f = MindPlan.Flash(0, 1000.0)
        assertEquals(0f, MindPlan.alpha(f, 1000.0))
        assertTrue(MindPlan.alpha(f, 1020.0) in 0.2f..0.6f)
        assertEquals(1f, MindPlan.alpha(f, 1125.0))
        assertTrue(MindPlan.alpha(f, 1230.0) in 0.2f..0.6f)
        assertEquals(0f, MindPlan.alpha(f, 1250.0))
        val r = MindPlan.runs(1)[0]
        assertEquals(0, MindPlan.showing(r, r.flashes[0].atMs + 100))
        assertEquals(-1, MindPlan.showing(r, r.flashes[0].atMs + 400))
        assertEquals(1, MindPlan.showing(r, r.flashes[1].atMs + 100, 0))
    }

    @Test
    fun otherPartsAreBalancedAndShort() {
        val eyes = EyesPlan.steps(7)
        val jumps = eyes.filter { it.side != EyesPlan.Side.CENTRE }
        assertEquals(EyesPlan.JUMPS, jumps.size)
        assertEquals(EyesPlan.JUMPS / 2, jumps.count { it.side == EyesPlan.Side.LEFT })
        assertTrue(eyes.sumOf { it.ms } / 60_000 in 1.5..2.5)
        val face = FacePlan.order(7)
        assertEquals(FacePlan.EACH * 4, face.size)
        for (g in FacePlan.Gesture.entries) assertEquals(FacePlan.EACH, face.count { it == g })
        for (i in 2 until face.size) assertTrue(!(face[i] == face[i - 1] && face[i] == face[i - 2]))
        assertTrue(face.size * FacePlan.TRIAL_MS / 60_000 in 2.0..2.8)
        val holds = HoldPlan.steps.filter { it.kind == HoldPlan.Kind.HOLD }.map { it.ms }
        assertEquals(listOf(30_000.0, 60_000.0), holds)
        assertTrue(HoldPlan.steps.sumOf { it.ms } / 60_000 in 7.0..7.5)
        assertEquals(0.0, BreathPlan.lungs(0.0), 1e-9)
        assertEquals(1.0, BreathPlan.lungs(BreathPlan.IN_MS), 1e-9)
        assertEquals(0.0, BreathPlan.lungs(BreathPlan.IN_MS + BreathPlan.OUT_MS), 1e-9)
    }

    @Test
    fun logLinesReadBack() {
        val h = MiniJson.obj(LabLog.header(LabPart.MIND, "p1", 99, mapOf("wall" to 3)))
        assertEquals("mind", h["part"]); assertEquals(3.0, h["wall"])
        val l = MiniJson.obj(LabLog.line(1234.5678, "flash", "sym" to 2, "late" to false))
        assertEquals(1234.57, l["t"]); assertEquals("flash", l["e"]); assertEquals(2.0, l["sym"])
    }

    /** Packets arrive 15-45 ms after their last sample; one is lost; the sequence wraps. */
    @Test
    fun historyKeepsSamplesAndTheirTimes() {
        val h = MuseHistory(seconds = 10)
        val rnd = Random(3)
        val uv = DoubleArray(12)
        val start = 65530 // wraps after 6 packets
        for (p in 0 until 400) {
            val seq = (start + p) and 0xFFFF
            val lastSampleMs = (p * 12 + 11) * 1000.0 / 256
            val arrive = (lastSampleMs + 15 + rnd.nextDouble(0.0, 30.0) + 5000).toLong()
            for (c in 0 until 4) {
                if (p == 200 && c == 2) continue // lost on AF8
                for (k in 0 until 12) uv[k] = (p * 12 + k).toDouble() + c * 0.25
                h.add(c, seq, uv, arrive)
            }
        }
        assertEquals(400L * 12, h.end)
        // sample i was taken at 5000 + i/256 s on the receiver's clock, give or take the least delay
        val t = h.timeMs(1000.0)
        assertTrue(abs(t - (5000 + 1000 * 1000.0 / 256 + 15)) < 3, "time of sample 1000: $t")
        assertEquals(1000.0, h.indexAt(t), 1e-6)
        val out = Array(4) { DoubleArray(24) }
        assertTrue(h.copy(200L * 12 - 6, 24, out))
        // AF8's lost packet is a straight line between its neighbours, and marked
        for (i in 0 until 24) assertEquals(200.0 * 12 - 6 + i + 0.5, out[2][i], 1e-3)
        assertEquals(12, h.filledIn(200L * 12, 12))
        assertEquals(0, h.filledIn(201L * 12, 12))
        assertEquals(400L * 12 - 2560, h.start)
        assertTrue(!h.copy(0, 10, out))
    }

    @Test
    fun zeroPhaseKeepsTheWaveInPlace() {
        val rate = 256
        val x = DoubleArray(rate * 10) { sin(2 * PI * 6 * it / rate) + 20 * sin(2 * PI * 0.05 * it / rate) }
        val y = ZeroPhase.bandpass(x, rate, 0.5, 12.0)
        // the 6 Hz wave passes in place (no lag), the slow drift is gone
        var err = 0.0
        for (i in rate * 2 until rate * 8) err = maxOf(err, abs(y[i] - sin(2 * PI * 6 * i / rate)))
        assertTrue(err < 0.08, "6 Hz error $err")
    }

    /**
     * The whole chain on the demo band: flashes at planned times, a 3 µV bump after each counted one,
     * packets arriving late, onsets mapped through the history's clock, epochs, learning on the
     * guided runs and guessing the secret ones.
     */
    @Test
    fun mindReaderFindsTheCountedSymbolOnTheDemoBand() {
        val right = simulateMindReader(bump = true, seed = 11) + simulateMindReader(bump = true, seed = 12)
        println("mind reader on the demo band: $right of 12 secret runs right")
        assertTrue(right >= 9, "guessed $right of 12")
    }

    /**
     * The same without the bump: nothing to find, so the guesses must be no better than chance (100
     * sittings gave 88 of 600 right, chance 100: nothing leaks from the plan into the guess).
     */
    @Test
    fun mindReaderFindsNothingWithoutAResponse() {
        val right = (11..16).sumOf { simulateMindReader(bump = false, seed = it.toLong()) }
        println("mind reader without a response: $right of 36 right (chance 6)")
        assertTrue(right <= 14, "$right of 36 right without any response")
    }

    private fun simulateMindReader(bump: Boolean, seed: Long): Int {
        val demo = MuseDemo(seed.toInt())
        val muse = Muse()
        val reader = MindReader()
        val runs = MindPlan.runs(seed)
        val picks = intArrayOf(3, 0, 5, 1, 4, 2)
        var t = 2.0 // s on the demo's clock = the receiver's clock
        fun advance(to: Double) {
            while (t < to) {
                t += 0.02
                demo.until(t) { u, p -> muse.feed(u, p, (t * 1000).toLong() + 12) }
            }
        }
        advance(6.0)
        var right = 0
        for (r in runs) {
            val t0 = t
            val counted = if (r.guided) r.target else picks[r.index - MindPlan.GUIDED]
            val onsetsMs = DoubleArray(r.flashes.size)
            for ((i, f) in r.flashes.withIndex()) {
                val at = t0 + f.atMs / 1000
                advance(at)
                onsetsMs[i] = at * 1000
                if (bump && f.symbol == counted) demo.erp(at)
            }
            advance(t0 + r.lengthMs / 1000 + MindReader.MARGIN_S)
            val h = muse.history
            val idx = DoubleArray(onsetsMs.size) { h.indexAt(onsetsMs[it]) }
            val from = (idx.first() - MindReader.MARGIN_S * 256).toLong()
            val n = (idx.last() - from + MindReader.MARGIN_S * 256).toInt()
            val raw = Array(4) { DoubleArray(n) }
            assertTrue(h.copy(from, n, raw), "run ${r.index} still in the history")
            val e = reader.epochs(raw, from, idx, IntArray(r.flashes.size) { r.flashes[it].symbol })
            assertTrue(e.kept > r.flashes.size / 2, "kept ${e.kept} of ${r.flashes.size}")
            if (r.guided) reader.learn(e, r.target)
            else {
                val g = reader.guess(e)
                assertTrue(g != null)
                if (g.symbol == counted) right++
            }
            advance(t + 5)
        }
        return right
    }
}

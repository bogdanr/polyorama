package io.github.bogdanr.polyorama.core.brain

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * UB2: BrainInput (the Universal Brain's input from 256 Hz Muse µV). Synthetic checks always run;
 * [matchesNumpy] compares with android/tools/brain/brain_input.py --ref on a real recording when
 * `BRAIN_INPUT_REF=/mnt/nvme0n1p6/hy300/brain/ref/brain_input` is set (skipped otherwise):
 *   BRAIN_INPUT_REF=... hy300-build -q :core:test --tests '*Brain*'
 */
class BrainInputTest {
    private fun signal(n: Int, f: (Double) -> Double) = Array(4) { c -> FloatArray(n) { f(it / 256.0 + c * 0.01).toFloat() } }

    /** Amplitude of frequency [hz] in [y] at 200 Hz (single-bin DFT). */
    private fun amplitude(y: FloatArray, hz: Double): Double {
        var re = 0.0; var im = 0.0
        for (i in y.indices) { val a = 2 * PI * hz * i / 200.0; re += y[i] * cos(a); im += y[i] * sin(a) }
        return 2 * sqrt(re * re + im * im) / y.size
    }

    @Test
    fun keepsEegRemovesHumAndOffset() {
        val bi = BrainInput()
        // 10 Hz alpha 20 µV + 25 Hz 5 µV + 300 µV offset + a slow drift + 40 µV of 50 Hz and 60 Hz hum
        val raw = signal(bi.segment + 500) { t ->
            20 * sin(2 * PI * 10 * t) + 5 * sin(2 * PI * 25 * t) + 300 + 2 * t + 40 * sin(2 * PI * 50 * t) + 40 * sin(2 * PI * 60 * t)
        }
        val out = Array(4) { FloatArray(bi.samples) }
        bi.filter(raw, out)
        for (c in 0 until 4) {
            assertEquals(20.0, amplitude(out[c], 10.0), 0.2, "10 Hz kept")
            assertEquals(5.0, amplitude(out[c], 25.0), 0.05, "25 Hz kept")
            assertTrue(amplitude(out[c], 50.0) < 0.2, "50 Hz hum removed: ${amplitude(out[c], 50.0)}")
            assertTrue(amplitude(out[c], 60.0) < 0.2, "60 Hz hum removed: ${amplitude(out[c], 60.0)}")
            assertTrue(abs(out[c].average()) < 2.0, "offset and drift removed: ${out[c].average()}")
        }
    }

    @Test
    fun scalesAndClamps() {
        val bi = BrainInput()
        val rnd = Random(3)
        val filtered = Array(4) { c -> FloatArray(bi.samples) { (10 + 5 * c + 8 * rnd.nextGaussian()).toFloat() } }
        filtered[2][100] = 5000f
        val stats = RobustStats()
        stats.add(filtered)
        val x = FloatArray(4 * bi.samples)
        bi.scale(filtered, stats, x)
        assertEquals(20f, x[2 * bi.samples + 100], "clamped")
        for (c in 0 until 4) {
            val row = x.copyOfRange(c * bi.samples, (c + 1) * bi.samples).sorted()
            assertEquals(0.0, row[row.size / 2].toDouble(), 0.02, "median 0")
            assertEquals(1.0, (row[row.size * 3 / 4] - row[row.size / 4]).toDouble(), 0.03, "IQR 1")
        }
    }

    @Test
    fun liveStatsMatchExactAndCountEachSampleOnce() {
        val rnd = Random(5)
        val all = Array(4) { FloatArray(20000) { (rnd.nextGaussian() * 15 + 3).toFloat() } }
        val exact = RobustStats.exact(all)
        val live = RobustStats()
        // windows of 1600 every 800 samples: overlapping halves must be counted once
        var first = 0
        while (first + 1600 <= 20000) {
            live.addWindow(Array(4) { all[it].copyOfRange(first, first + 1600) }, first.toLong())
            first += 800
        }
        assertEquals(20000L, live.count)
        for (c in 0 until 4) {
            assertEquals(exact.median(c), live.median(c), 0.1)
            assertEquals(exact.iqr(c), live.iqr(c), 0.1)
        }
        assertEquals(1.0, RobustStats().iqr(0), "no data: IQR 1")
    }

    @Test
    fun resamplerFilterIsScipys() {
        // firwin(641, 1/32, window=('kaiser', 5.0)) * 25: unit DC gain per phase, symmetric, peak 25/32
        val h = BrainInput.H
        assertEquals(641, h.size)
        assertEquals(25.0, h.sum(), 1e-9)
        for (i in 0 until 320) assertEquals(h[i], h[640 - i], 1e-15)
        assertEquals(25.0 / 32, h[320], 1e-3)
    }

    private fun readF32(f: File, n: Int): FloatArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        require(b.remaining() == 4 * n) { "${f.name}: ${b.remaining()} bytes, expected ${4 * n}" }
        return FloatArray(n) { b.getFloat() }
    }

    @Test
    fun matchesNumpy() {
        val dir = System.getenv("BRAIN_INPUT_REF")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val lines = File(dir, "index.txt").readLines()
        val n = lines[0].split(" ")[3].toInt()
        val start = lines[1].split(" ")[1].toInt()
        val flat = readF32(File(dir, "raw.f32"), 4 * n)
        val raw = Array(4) { c -> flat.copyOfRange(c * n, (c + 1) * n) }
        var i = 2
        while (i < lines.size) {
            val head = lines[i].split(" ")
            val tag = head[1]
            val lowPass = head[2].substringAfter("=").toInt()
            val causal = head[3].substringAfter("=") == "causal"
            fun nums(k: Int) = lines[i + k].trim().split(" ").drop(1).map { it.toDouble() }
            val (liveMed, liveIqr, exactMed, exactIqr) = listOf(nums(1), nums(2), nums(3), nums(4))
            i += 5
            val bi = BrainInput(BrainInput.Options(lowPassHz = lowPass, causalNotch = causal))
            val out = Array(4) { FloatArray(bi.samples) }
            bi.filter(raw, out, end = start + bi.windowRaw + bi.lookAhead)
            val want = readF32(File(dir, "$tag.window.f32"), 4 * bi.samples)
            var maxd = 0.0
            for (c in 0 until 4) for (k in 0 until bi.samples) maxd = maxOf(maxd, abs(out[c][k] - want[c * bi.samples + k]).toDouble())
            println("brain input $tag (low-pass $lowPass, ${if (causal) "causal" else "zero-phase"} notch): window max |d| %.2e µV".format(maxd))
            assertTrue(maxd < 1e-3, "$tag window differs from numpy by $maxd µV")

            val live = RobustStats().also { it.add(out) }
            val exact = RobustStats.exact(bi.filterAll(raw))
            for (c in 0 until 4) {
                assertEquals(liveMed[c], live.median(c), 1e-6, "$tag live median $c")
                assertEquals(liveIqr[c], live.iqr(c), 1e-6, "$tag live IQR $c")
                assertEquals(exactMed[c], exact.median(c), 1e-3, "$tag exact median $c")
                assertEquals(exactIqr[c], exact.iqr(c), 1e-3, "$tag exact IQR $c")
            }
            for ((stats, name) in listOf(live to "live", exact to "exact")) {
                val x = FloatArray(4 * bi.samples)
                bi.scale(out, stats, x)
                val w = readF32(File(dir, "$tag.$name.f32"), 4 * bi.samples)
                val d = x.indices.maxOf { abs(x[it] - w[it]).toDouble() }
                println("  scaled ($name stats) max |d| %.2e".format(d))
                assertTrue(d < 1e-4, "$tag $name scaled differs by $d")
            }
        }
    }
}

package io.github.bogdanr.polyorama.core.camkey

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharpnessTest {
    private val w = 160
    private val h = 120

    /** Bright squares on black, box-blurred [r] px each way, scaled by [gain], plus camera noise. */
    private fun frame(r: Int, gain: Float = 1f, noise: Float = 1f, seed: Int = 1): FloatArray {
        val sharp = FloatArray(w * h) { val x = it % w; val y = it / w; if (x in 20..139 && y in 15..104 && (x / 10 + y / 10) % 2 == 0) 200f else 0f }
        val out = FloatArray(w * h)
        val rnd = Random(seed)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f; var n = 0
            for (dy in -r..r) for (dx in -r..r) { val xx = x + dx; val yy = y + dy; if (xx in 0 until w && yy in 0 until h) { s += sharp[yy * w + xx]; n++ } }
            out[y * w + x] = (s / n * gain + (rnd.nextFloat() * 2 - 1) * noise).coerceAtLeast(0f)
        }
        return out
    }

    @Test fun fallsWithBlurAllTheWay() {
        val v = (0..12).map { Sharpness.gradient(frame(it), w, h)!! }
        for (k in 1 until v.size) assertTrue(v[k] < v[k - 1], "blur $k: ${v[k]} !< ${v[k - 1]} ($v)")
    }

    @Test fun exposureDoesNotMatter() {
        val a = Sharpness.gradient(frame(3, gain = 1f), w, h)!!
        val b = Sharpness.gradient(frame(3, gain = 0.4f), w, h)!!
        assertTrue(kotlin.math.abs(a / b - 1) < 0.1, "$a vs $b")
    }

    @Test fun noPictureNoReading() {
        assertNull(Sharpness.gradient(FloatArray(w * h), w, h))
        assertNotNull(Sharpness.gradient(frame(0), w, h))
    }
}

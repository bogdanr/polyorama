package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.hypot
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fast camera measurement on synthetic frames: the combined pattern blurred like a lens out of
 * focus, seen by a 640 × 480 camera turned 180° with some perspective, room light, gain and noise.
 */
class MeasureTest {
    private val pat = Combined(1920, 1080)
    private val cw = 640
    private val ch = 480

    /** Camera → panel: turned 180°, picture ~600 camera px wide, a little keystone. */
    private val camToPanel = Hom.fit(
        listOf(Pair(610.0, 420.0), Pair(30.0, 440.0), Pair(50.0, 60.0), Pair(600.0, 80.0)),
        listOf(Pair(0.0, 0.0), Pair(1920.0, 0.0), Pair(1920.0, 1080.0), Pair(0.0, 1080.0)))!!

    private fun blur(src: ByteArray, r: Int): FloatArray {
        var a = FloatArray(src.size) { (src[it].toInt() and 255).toFloat() }
        if (r == 0) return a
        val w = pat.w; val h = pat.h
        repeat(2) {
            val b = FloatArray(a.size)
            for (y in 0 until h) { var s = 0f; for (x in -r..r) s += a[y * w + x.coerceIn(0, w - 1)]
                for (x in 0 until w) { b[y * w + x] = s / (2 * r + 1); s += a[y * w + (x + r + 1).coerceAtMost(w - 1)] - a[y * w + (x - r).coerceAtLeast(0)] } }
            val c = FloatArray(a.size)
            for (x in 0 until w) { var s = 0f; for (y in -r..r) s += b[y.coerceIn(0, h - 1) * w + x]
                for (y in 0 until h) { c[y * w + x] = s / (2 * r + 1); s += b[(y + r + 1).coerceAtMost(h - 1) * w + x] - b[(y - r).coerceAtLeast(0) * w + x] } }
            a = c
        }
        return a
    }

    /** The camera's view: 3 × 3 samples per pixel, dark room 20, gain 0.6, noise ±2. */
    private fun shoot(panel: FloatArray?, cut: Double = 0.0): FloatArray {
        val rnd = Random(7)
        return FloatArray(cw * ch) { k ->
            val x = k % cw; val y = k / cw
            var s = 0f
            if (panel != null) for (sy in 0 until 3) for (sx in 0 until 3) {
                val (px, py) = camToPanel.map(x + (sx - 1) / 3.0, y + (sy - 1) / 3.0)
                if (px >= cut && px < pat.w - 0.5 && py >= -0.5 && py < pat.h - 0.5) s += panel[(py + 0.5).toInt() * pat.w + (px + 0.5).toInt()] // pixel x covers x ± 0.5
            }
            20f + 0.6f * s / 9 + (rnd.nextFloat() - 0.5f) * 4
        }
    }

    private val dark by lazy { shoot(null) }

    @Test
    fun findsEveryDotAndTheMapping() {
        val r = Measure(pat).run(shoot(blur(pat.draw(), 1)), dark, cw, ch)
        assertNull(r.error)
        assertEquals(144, r.matched.size)
        // The named dots sit where the true mapping puts them (camera px).
        val p2c = camToPanel.inverse()
        val err = r.matched.map { (g, c) -> val (ex, ey) = p2c.map(pat.dot(g.first, g.second).first, pat.dot(g.first, g.second).second); g to hypot(c.first - ex, c.second - ey) }
        println("dot error camera px: " + err.sortedByDescending { it.second }.take(6).joinToString { "${it.first}=%.2f".format(it.second) })
        for ((g, e) in err) assertTrue(e < 0.3, "$g $e")
        assertTrue(r.residualMedian < 1.0, "residual ${r.residualMedian}")
        assertNotNull(r.sharpness)
    }

    @Test
    fun aCutEdgeDoesNotShiftTheNumbering() {
        val r = Measure(pat).run(shoot(blur(pat.draw(), 1), cut = 100.0), dark, cw, ch) // the left dot column is off
        assertNull(r.error)
        assertEquals(135, r.matched.size)
        assertTrue(r.matched.keys.none { it.first == 0 })
        assertTrue(r.residualMedian < 1.0)
    }

    @Test
    fun sharpnessFallsWithBlur() {
        // Box blur r applied twice: r = 3 already smears 13 px, past what the 12 px stripes can show (noise floor).
        val s = listOf(0, 1, 2, 3).map { Measure(pat).run(shoot(blur(pat.draw(), it)), dark, cw, ch).sharpness!! }
        println("sharpness by blur 0..3: $s")
        for (k in 1 until s.size) assertTrue(s[k] < s[k - 1], "sharpness $s")
        assertTrue(s[0] > 2 * s[3], "sharpness $s")
    }
}

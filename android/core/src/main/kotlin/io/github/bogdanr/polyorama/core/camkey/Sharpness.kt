package io.github.bogdanr.polyorama.core.camkey

/**
 * How sharp the projected picture looks to the projector camera (plan focus-v1 FX2), for the auto focus.
 *
 * Normalised gradient energy of the picture alone (a frame of the pattern minus a frame of black): the
 * squared differences between neighbouring pixels over the squared levels. A blur spreads every edge, so the
 * differences shrink while the levels stay; dividing by the levels takes out the camera's exposure and gain.
 * It needs no dot matching and keeps changing far from focus, where the stripe contrast it replaces was
 * already flat (p3 2026-12-04: 0.02-0.04 over 180 steps, ~1000 steps from focus).
 */
object Sharpness {
    /** [d]: pattern − dark, ≥ 0, [w] × [h]. Only pixels at least [floor] of the brightest share count (the picture, not the room). */
    fun gradient(d: FloatArray, w: Int, h: Int, floor: Float = 0.1f): Double? {
        if (w < 3 || h < 3 || d.size < w * h) return null
        var top = 0f
        for (v in d) if (v > top) top = v
        if (top <= 0f) return null
        val min = top * floor
        var g = 0.0; var e = 0.0; var n = 0
        for (y in 0 until h - 1) {
            val row = y * w
            for (x in 0 until w - 1) {
                val v = d[row + x]
                val r = d[row + x + 1]; val b = d[row + w + x]
                if (v < min && r < min && b < min) continue
                val dx = (r - v).toDouble(); val dy = (b - v).toDouble()
                g += dx * dx + dy * dy
                e += v.toDouble() * v
                n++
            }
        }
        return if (n < 100 || e <= 0.0) null else g / e
    }

    /**
     * Fine detail with little noise (plan focus-v2 FX8): [d] summed over [band] rows (or columns, ![alongX]) so the
     * camera's noise averages out while a stripe or edge across that band stays, then the normalised energy of
     * the differences [lag] px apart across it. Answers to the finest detail the camera resolves.
     */
    fun banded(d: FloatArray, w: Int, h: Int, alongX: Boolean, band: Int = 8, lag: Int = 2, floor: Float = 0.1f): Double? {
        val n = if (alongX) w else h; val m = if (alongX) h else w
        if (n < lag + 3 || m < band) return null
        var top = 0f
        for (v in d) if (v > top) top = v
        if (top <= 0f) return null
        val min = top * floor * band
        val s = FloatArray(n)
        var g = 0.0; var e = 0.0; var cnt = 0
        var b0 = 0
        while (b0 + band <= m) {
            java.util.Arrays.fill(s, 0f)
            for (k in b0 until b0 + band) {
                if (alongX) { val row = k * w; for (x in 0 until w) s[x] += d[row + x] }
                else for (y in 0 until h) s[y] += d[y * w + k]
            }
            for (i in 0 until n - lag) {
                val a = s[i]; val c = s[i + lag]
                if (a < min && c < min) continue
                val df = (c - a).toDouble(); g += df * df; e += a.toDouble() * a; cnt++
            }
            b0 += band
        }
        return if (cnt < 100 || e <= 0.0) null else g / e
    }

    /** [d] averaged over [k] × [k] blocks ([w] / k × [h] / k): a quarter of the camera's noise for k = 2. */
    fun bin(d: FloatArray, w: Int, h: Int, k: Int = 2, into: FloatArray? = null): FloatArray {
        val bw = w / k; val bh = h / k
        val out = into?.takeIf { it.size == bw * bh } ?: FloatArray(bw * bh)
        val s = 1f / (k * k)
        for (y in 0 until bh) for (x in 0 until bw) {
            var a = 0f
            for (j in 0 until k) { val row = (y * k + j) * w + x * k; for (i in 0 until k) a += d[row + i] }
            out[y * bw + x] = a * s
        }
        return out
    }

    /**
     * Normalised energy of the differences [lag] px apart along x and y, inside [x0, x1) × [y0, y1) (plan focus-v2
     * FX8): lag 1 is [gradient]; a longer lag answers to coarser detail (wider capture range, flatter top). [step]:
     * every step-th row and column only, for speed. Lit pixels only, as [gradient].
     */
    fun lagEnergy(d: FloatArray, w: Int, h: Int, lag: Int, x0: Int = 0, y0: Int = 0, x1: Int = w, y1: Int = h,
                  step: Int = 1, floor: Float = 0.1f): Double? {
        val ax = x0.coerceIn(0, w); val ay = y0.coerceIn(0, h)
        val bx = (x1 - lag).coerceIn(0, w); val by = (y1 - lag).coerceIn(0, h)
        if (bx - ax < 3 || by - ay < 3 || d.size < w * h) return null
        var top = 0f
        var y = ay
        while (y < by) { val row = y * w; var x = ax; while (x < bx) { val v = d[row + x]; if (v > top) top = v; x += step }; y += step }
        if (top <= 0f) return null
        val min = top * floor
        var g = 0.0; var e = 0.0; var n = 0
        val down = lag * w
        y = ay
        while (y < by) {
            val row = y * w
            var x = ax
            while (x < bx) {
                val v = d[row + x]
                val r = d[row + x + lag]; val b = d[row + down + x]
                if (v >= min || r >= min || b >= min) {
                    val dx = (r - v).toDouble(); val dy = (b - v).toDouble()
                    g += dx * dx + dy * dy
                    e += v.toDouble() * v
                    n++
                }
                x += step
            }
            y += step
        }
        return if (n < 100 || e <= 0.0) null else g / e
    }
}
